package com.luminaread.service;

import com.luminaread.model.Book;
import com.luminaread.model.BookCollection;
import com.luminaread.model.Bookmark;
import com.luminaread.model.Highlight;
import com.luminaread.service.LibraryBackup.MergeSummary;
import com.luminaread.service.LibraryStorageService.PersistentState;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.regex.Pattern;

final class LibraryMerge {
    private static final int DETAIL_LIMIT = 16;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern DISPLAY_CONTROLS = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

    private LibraryMerge() {}

    // A confirmation binds both the archive and the decisions made against the current catalog.
    record Changes(MergeSummary summary, List<String> issues, Map<String, String> destinations,
                   List<String> bookmarks, List<String> quotes, List<BookCollection> collections,
                   Map<String, String> recoveries) {}

    record FileCheck(String targetId, String localPath, boolean conflict, boolean canRecover) {}

    record Plan(Changes changes, List<Book> books, List<Bookmark> bookmarks, List<Highlight> quotes) {
        void addTo(PersistentState current, Map<String, Path> paths) {
            for (Book incoming : books) {
                Book book = incoming.copyMetadata();
                ProgressStore.Position.from(incoming).apply(book);
                book.setFilePath(paths.get(book.getId()).toString());
                current.books.add(book);
            }
            for (Book book : current.books) {
                if (changes.recoveries().containsKey(book.getId())) {
                    book.setFilePath(paths.get(book.getId()).toString());
                }
            }
            current.bookmarks.addAll(bookmarks);
            current.highlights.addAll(quotes);
            current.collections = new ArrayList<>(changes.collections());
        }
    }

    static Plan plan(PersistentState current, PersistentState incoming, Set<String> files,
                     Map<String, FileCheck> checks, BooleanSupplier cancelled) throws IOException {
        var details = new ArrayList<String>();
        var books = new ArrayList<Book>();
        var destinations = new LinkedHashMap<String, String>();
        var byId = byId(current.books, Book::getId);
        var recoveries = new LinkedHashMap<String, String>();
        var byContent = new HashMap<ContentKey, List<Book>>();
        for (Book book : current.books) {
            ContentKey key = ContentKey.of(book);
            if (key != null) byContent.computeIfAbsent(key, ignored -> new ArrayList<>()).add(book);
        }
        int duplicates = 0;
        int skipped = 0;
        int missing = 0;
        for (Book book : incoming.books) {
            LibraryBackup.checkCancelled(cancelled);
            String id = book.getId();
            Book sameId = byId.get(id);
            ContentKey key = ContentKey.of(book);
            List<Book> matches = key == null ? List.of() : byContent.getOrDefault(key, List.of());
            Book local = sameId != null ? sameId : matches.size() == 1 ? matches.get(0) : null;
            boolean conflict = sameId != null ? !compatible(sameId, book) : matches.size() > 1;
            FileCheck check = checks.get(id);
            if (check != null && (local == null || !local.getId().equals(check.targetId())
                    || !local.getFilePath().equals(check.localPath()))) {
                throw new IOException("Библиотека изменилась. Проверьте предпросмотр повторно.");
            }
            if (conflict || check != null && check.conflict()) {
                skipped++;
                detail(details, "Конфликт книги", book.getTitle());
            } else if (local != null) {
                duplicates++;
                destinations.put(id, local.getId());
                if (check != null && check.canRecover() &&
                        recoveries.putIfAbsent(local.getId(), id) == null) {
                    detail(details, "Файл будет восстановлен", book.getTitle());
                } else {
                    detail(details, "Уже в библиотеке", book.getTitle());
                }
            } else {
                ProgressStore.Position.from(book).validate();
                books.add(book);
                destinations.put(id, id);
                if (!files.contains(id)) {
                    missing++;
                    detail(details, "Нет файла в архиве", book.getTitle());
                }
            }
        }

        var bookmarks = new ArrayList<Bookmark>();
        var quotes = new ArrayList<Highlight>();
        var knownBookmarks = byId(current.bookmarks, Bookmark::getId);
        var knownQuotes = byId(current.highlights, Highlight::getId);
        int skippedNotes = 0;
        for (Bookmark note : incoming.bookmarks) {
            LibraryBackup.checkCancelled(cancelled);
            String target = destinations.get(note.getBookId());
            if (target != null && valid(note)) {
                var mapped = new Bookmark(note, target);
                Bookmark existing = knownBookmarks.putIfAbsent(mapped.getId(), mapped);
                if (existing == null) {
                    bookmarks.add(mapped);
                    continue;
                }
                if (bookmarkData(existing).equals(bookmarkData(mapped))) continue;
            }
            skippedNotes++;
            detail(details, "Закладка пропущена", note.getBookTitle());
        }
        for (Highlight note : incoming.highlights) {
            LibraryBackup.checkCancelled(cancelled);
            String target = destinations.get(note.getBookId());
            if (target != null && valid(note)) {
                var mapped = new Highlight(note, target);
                Highlight existing = knownQuotes.putIfAbsent(mapped.getId(), mapped);
                if (existing == null) {
                    quotes.add(mapped);
                    continue;
                }
                if (quoteData(existing).equals(quoteData(mapped))) continue;
            }
            skippedNotes++;
            detail(details, "Цитата пропущена", note.getBookTitle());
        }

        var collections = mergeCollections(current.collections, incoming.collections, destinations, cancelled);
        var summary = new MergeSummary(books.size(), duplicates, skipped, missing, bookmarks.size(), quotes.size(),
                collections.added(), collections.updated(), skippedNotes, recoveries.size());
        var changes = new Changes(summary, List.copyOf(details), Map.copyOf(destinations),
                bookmarks.stream().map(Bookmark::getId).toList(), quotes.stream().map(Highlight::getId).toList(),
                collections.items(), Map.copyOf(recoveries));
        return new Plan(changes, books, bookmarks, quotes);
    }

    private static boolean compatible(Book local, Book incoming) {
        if (!local.getFormat().equalsIgnoreCase(incoming.getFormat())) return false;
        ContentKey localKey = ContentKey.of(local);
        ContentKey incomingKey = ContentKey.of(incoming);
        if (localKey != null && incomingKey != null) return localKey.equals(incomingKey);
        // Older backups may lack a fingerprint. Require the same ID and matching metadata.
        return local.getTitle().equalsIgnoreCase(incoming.getTitle())
                && local.getAuthor().equalsIgnoreCase(incoming.getAuthor());
    }

    static String fingerprint(Book book) {
        String hash = book.getContentFingerprint();
        return hash != null && SHA256.matcher(hash).matches() ? hash : null;
    }

    private record ContentKey(String format, String hash) {
        static ContentKey of(Book book) {
            String hash = fingerprint(book);
            return hash == null ? null : new ContentKey(book.getFormat().toUpperCase(Locale.ROOT), hash);
        }
    }

    private record Collections(List<BookCollection> items, int added, int updated) {}

    private static Collections mergeCollections(List<BookCollection> current, List<BookCollection> incoming,
                                                  Map<String, String> destinations, BooleanSupplier cancelled)
            throws IOException {
        if (incoming == null || incoming.isEmpty()) return new Collections(List.copyOf(current), 0, 0);
        var result = new LinkedHashMap<String, BookCollection>();
        var names = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        for (BookCollection collection : current) {
            result.put(collection.id(), collection);
            names.put(collection.name(), collection.id());
        }
        var usedIds = new HashSet<>(result.keySet());
        int added = 0;
        int updated = 0;
        for (BookCollection collection : incoming) {
            LibraryBackup.checkCancelled(cancelled);
            String sameName = names.get(collection.name());
            BookCollection local = result.get(sameName);
            var members = new LinkedHashSet<String>();
            if (local != null) members.addAll(local.bookIds());
            for (String id : collection.bookIds()) {
                String mapped = destinations.get(id);
                if (mapped != null) members.add(mapped);
            }
            if (local == null) {
                String id = freeCollectionId(collection.id(), usedIds);
                result.put(id, new BookCollection(id, collection.name(), List.copyOf(members)));
                added++;
            } else if (members.size() != local.bookIds().size()) {
                result.put(local.id(), new BookCollection(local.id(), local.name(), List.copyOf(members)));
                updated++;
            }
        }
        return new Collections(List.copyOf(result.values()), added, updated);
    }

    private static String freeCollectionId(String id, Set<String> used) {
        String candidate = id;
        for (int attempt = 0; !used.add(candidate); attempt++) {
            candidate = UUID.nameUUIDFromBytes((id + ":" + attempt).getBytes(StandardCharsets.UTF_8)).toString();
        }
        return candidate;
    }

    private static <T> Map<String, T> byId(List<T> items, Function<T, String> key) {
        var index = new HashMap<String, T>();
        for (T item : items) index.putIfAbsent(key.apply(item), item);
        return index;
    }

    private static boolean valid(Bookmark note) {
        return note.getBookTitle() != null && note.getChapterTitle() != null && note.getLabel() != null
                && note.getSnippet() != null && note.getChapterIndex() >= 0 && note.getPageIndex() >= 0
                && note.getScrollOffset() >= 0 && note.getTextOffset() >= -1
                && note.getTextOffset() != Integer.MAX_VALUE;
    }

    private static boolean valid(Highlight note) {
        int start = note.getTextStart();
        int end = note.getTextEnd();
        boolean validRange = start == -1 && end == -1 || start >= 0 && end > start && end < Integer.MAX_VALUE;
        return note.getBookTitle() != null && note.getChapterTitle() != null && note.getSelectedText() != null
                && note.getNote() != null && note.getChapterIndex() >= 0 && validRange;
    }

    private static List<?> bookmarkData(Bookmark note) {
        return Arrays.asList(note.getBookId(), note.getChapterIndex(), note.getPageIndex(), note.getScrollOffset(),
                note.getPdfPage(), note.getTextOffset(), note.getLabel(), note.getSnippet(), note.getChapterTitle());
    }

    private static List<?> quoteData(Highlight note) {
        return Arrays.asList(note.getBookId(), note.getChapterIndex(), note.getTextStart(), note.getTextEnd(),
                note.getPdfAnchor(), note.getSelectedText(), note.getNote(), note.getColorHex(), note.getChapterTitle());
    }

    private static void detail(List<String> details, String action, String title) {
        if (details.size() >= DETAIL_LIMIT) return;
        String display = title == null ? "" : title;
        if (display.length() > 120) {
            int end = Character.isHighSurrogate(display.charAt(119)) ? 119 : 120;
            display = display.substring(0, end) + "…";
        }
        details.add(action + " — " + DISPLAY_CONTROLS.matcher(display).replaceAll(" "));
    }
}
