package com.luminaread.service;

import com.luminaread.model.Book;
import com.luminaread.model.ReaderSettings;
import com.luminaread.service.LibraryStorageService.PersistentState;
import com.luminaread.util.ZipDirectory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.NoSuchFileException;
import java.security.DigestInputStream;
import java.util.HexFormat;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.zip.CheckedInputStream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Packages a local library and stages a verified replacement for the next launch. */
public final class LibraryBackup {
    private static final String CATALOG = "luminaread-library-v1.bin";
    private static final String BOOKS = "books/";
    private static final long CATALOG_LIMIT = LibraryStorageService.MAX_STATE_BYTES;
    private static final long BOOK_LIMIT = 1024L * 1024 * 1024;
    private static final long ARCHIVE_LIMIT = 8 * BOOK_LIMIT;
    private static final int ENTRY_LIMIT = 20_001;

    private final LibraryStorageService library;

    public LibraryBackup(LibraryStorageService library) {
        this.library = library;
    }

    private record Source(String id, String path) {}
    private record Snapshot(List<Source> books, int bookmarks, int quotes) {}

    public record Summary(int books, int bookmarks, int quotes, int files) {}

    public record Preview(Summary summary, long catalogCrc, Map<String, Long> files) {
        public Preview {
            files = Map.copyOf(files);
        }
    }

    public record MergeSummary(int addedBooks, int duplicates, int skippedBooks, int missingFiles,
                               int addedBookmarks, int addedQuotes, int addedCollections, int updatedCollections,
                               int skippedNotes, int recoveredFiles) {}

    public static final class MergePreview {
        private final FileVersion version;
        private final Preview archive;
        private final LibraryMerge.Changes changes;

        private MergePreview(FileVersion version, Preview archive, LibraryMerge.Changes changes) {
            this.version = version;
            this.archive = archive;
            this.changes = changes;
        }

        public MergeSummary summary() { return changes.summary(); }
        public List<String> issues() { return changes.issues(); }
    }

    private record FileVersion(Path path, long size, FileTime modified, Object fileKey) {
        static FileVersion read(Path source) throws IOException {
            Path path = source.toRealPath();
            var attributes = Files.readAttributes(path, BasicFileAttributes.class);
            return new FileVersion(path, attributes.size(), attributes.lastModifiedTime(), attributes.fileKey());
        }

        boolean matches(Path source) throws IOException {
            return equals(read(source));
        }
    }

    public MergePreview inspectMerge(Path backup, BooleanSupplier cancelled) throws IOException {
        var version = FileVersion.read(backup);
        try (var zip = open(version.path())) {
            var contents = read(zip, cancelled);
            var checks = checkDuplicates(zip, contents, cancelled);
            var plan = library.planMerge(contents.catalog(), contents.preview().files().keySet(), checks.matches(),
                    cancelled);
            if (!version.matches(backup)) throw changedArchive();
            return new MergePreview(version, contents.preview(), plan.changes());
        }
    }

    public MergeSummary merge(Path backup, MergePreview confirmed, BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(confirmed);
        checkCancelled(cancelled);
        if (!confirmed.version.matches(backup)) throw changedArchive();
        Path root = null;
        try {
            Contents contents;
            DuplicateFiles checks;
            Map<String, Path> paths = Map.of();
            try (var zip = open(confirmed.version.path())) {
                contents = read(zip, cancelled);
                if (!confirmed.archive.equals(contents.preview())) throw changedArchive();
                checks = checkDuplicates(zip, contents, cancelled);
                var plan = library.planMerge(contents.catalog(), contents.preview().files().keySet(), checks.matches(),
                        cancelled);
                LibraryStorageService.verifyMerge(plan, confirmed.changes);
                var recoveries = plan.changes().recoveries();
                if (!plan.books().isEmpty() || !recoveries.isEmpty()) {
                    root = Files.createTempDirectory(library.getBooksDir(), "Imported-");
                    var copies = new ArrayList<>(plan.books());
                    var recoveredIds = Set.copyOf(recoveries.values());
                    for (Book book : contents.catalog().books) {
                        if (recoveredIds.contains(book.getId())) copies.add(book);
                    }
                    paths = restorePaths(zip, copies, root, Map.of(), cancelled);
                    for (var recovery : recoveries.entrySet()) {
                        if (!recovery.getKey().equals(recovery.getValue())) {
                            paths.put(recovery.getKey(), paths.remove(recovery.getValue()));
                        }
                    }
                }
            }
            if (!confirmed.version.matches(backup)) throw changedArchive();
            checks.verifyLocalFiles(cancelled);
            library.applyMerge(contents.catalog(), contents.preview().files().keySet(), confirmed.changes,
                    checks.matches(), paths, cancelled);
            return confirmed.summary();
        } catch (IOException | RuntimeException ex) {
            cleanup(root, ex);
            throw ex;
        }
    }

    private DuplicateFiles checkDuplicates(ZipFile zip, Contents contents, BooleanSupplier cancelled)
            throws IOException {
        var incoming = contents.catalog();
        var candidates = library.planMerge(incoming, contents.preview().files().keySet(), Map.of(), cancelled);
        if (candidates.changes().summary().duplicates() == 0) return new DuplicateFiles(Map.of(), List.of());
        var newIds = new HashSet<String>();
        for (Book book : candidates.books()) newIds.add(book.getId());
        var localBooks = new HashMap<String, Book>();
        for (Book book : library.getAllBooks()) localBooks.put(book.getId(), book);
        var localFiles = new HashMap<String, LocalFile>();
        var checks = new HashMap<String, LibraryMerge.FileCheck>();
        for (Book book : incoming.books) {
            checkCancelled(cancelled);
            String target = candidates.changes().destinations().get(book.getId());
            if (target == null || newIds.contains(book.getId())) continue;
            Book local = localBooks.get(target);
            if (local == null) throw new IOException("Библиотека изменилась. Проверьте предпросмотр повторно.");
            LocalFile file = localFiles.get(target);
            if (file == null) {
                file = readLocalBook(local.getFilePath(), cancelled);
                localFiles.put(target, file);
            }
            String localExpected = LibraryMerge.fingerprint(local);
            String incomingExpected = LibraryMerge.fingerprint(book);
            var entry = zip.getEntry(BOOKS + book.getId());
            String archived = entry == null ? null : hashEntry(zip, entry, cancelled);
            boolean conflict = file.unavailable()
                    || differs(file.hash(), localExpected) || differs(file.hash(), incomingExpected)
                    || differs(archived, localExpected) || differs(archived, incomingExpected)
                    || differs(file.hash(), archived);
            checks.put(book.getId(), new LibraryMerge.FileCheck(target, file.path(), conflict,
                    !conflict && file.missing() && entry != null));
        }
        return new DuplicateFiles(checks, List.copyOf(localFiles.values()));
    }

    private record DuplicateFiles(Map<String, LibraryMerge.FileCheck> matches, List<LocalFile> localFiles) {
        void verifyLocalFiles(BooleanSupplier cancelled) throws IOException {
            for (LocalFile file : localFiles) {
                checkCancelled(cancelled);
                if (file.version() != null && !file.version().matches(Path.of(file.path()))) {
                    throw new IOException("Файл книги изменился. Проверьте предпросмотр повторно.");
                }
            }
        }
    }

    private record LocalFile(String path, FileVersion version, String hash, boolean missing) {
        boolean unavailable() { return hash == null && !missing; }
    }

    private static LocalFile readLocalBook(String location, BooleanSupplier cancelled) throws IOException {
        Path path = Path.of(location);
        try {
            var version = FileVersion.read(path);
            if (!Files.isRegularFile(version.path()) || version.size() == 0 || version.size() > BOOK_LIMIT) {
                return new LocalFile(location, null, null, false);
            }
            var digest = BookFingerprint.sha256();
            try (var input = new DigestInputStream(Files.newInputStream(version.path()), digest)) {
                if (transfer(input, OutputStream.nullOutputStream(), version.size(), cancelled) != version.size()) {
                    throw new IOException("Размер файла книги изменился.");
                }
            }
            if (!version.matches(path)) throw new IOException("Файл книги изменился.");
            return new LocalFile(location, version, HexFormat.of().formatHex(digest.digest()), false);
        } catch (InterruptedIOException ex) {
            throw ex;
        } catch (NoSuchFileException ex) {
            return new LocalFile(location, null, null, true);
        } catch (IOException | SecurityException ex) {
            return new LocalFile(location, null, null, false);
        }
    }

    private static String hashEntry(ZipFile zip, ZipEntry entry, BooleanSupplier cancelled) throws IOException {
        var digest = BookFingerprint.sha256();
        try (var checked = new CheckedInputStream(zip.getInputStream(entry), new CRC32());
             var input = new DigestInputStream(checked, digest)) {
            long size = transfer(input, OutputStream.nullOutputStream(), entry.getSize(), cancelled);
            if (size != entry.getSize() || checked.getChecksum().getValue() != entry.getCrc()) {
                throw new IOException("Запись архива повреждена.");
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static boolean differs(String first, String second) {
        return first != null && second != null && !first.equals(second);
    }

    private static IOException changedArchive() {
        return new IOException("Архив изменился. Откройте его снова для проверки.");
    }

    private static void cleanup(Path root, Exception failure) {
        if (root == null) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (IOException | RuntimeException cleanup) {
            failure.addSuppressed(cleanup);
        }
    }

    public Summary exportTo(Path destination, boolean includeBooks) throws IOException {
        return exportTo(destination, includeBooks, () -> false, ignored -> {});
    }

    public Summary exportTo(Path destination, boolean includeBooks, BooleanSupplier cancelled, IntConsumer progress)
            throws IOException {
        return exportTo(destination, includeBooks, library.getSettings(), cancelled, progress);
    }

    public Summary exportTo(Path destination, boolean includeBooks, ReaderSettings settings, BooleanSupplier cancelled,
                            IntConsumer progress) throws IOException {
        checkCancelled(cancelled);
        Path target = destination.toAbsolutePath().normalize();
        if (Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Выберите новое имя архива.");
        }
        Path catalogFile = Files.createTempFile(library.profileDirectory(), ".backup-", ".bin");
        try {
            Snapshot snapshot = writeSnapshot(catalogFile, settings, cancelled);
            Path temporary = Files.createTempFile(target.getParent(), ".luminaread-backup-", ".tmp");
            int included = 0;
            try {
                try (var zip = new ZipOutputStream(Files.newOutputStream(temporary))) {
                    long total = add(zip, catalogFile, CATALOG, CATALOG_LIMIT, cancelled);
                    if (includeBooks) {
                        int checked = 0;
                        for (Source book : snapshot.books()) {
                            checkCancelled(cancelled);
                            Path source = Path.of(book.path());
                            if (Files.isRegularFile(source) && Files.size(source) > 0) {
                                total += add(zip, source, BOOKS + book.id(), Math.min(BOOK_LIMIT, ARCHIVE_LIMIT - total), cancelled);
                                included++;
                            }
                            progress.accept(++checked * 100 / snapshot.books().size());
                        }
                    }
                }
                checkCancelled(cancelled);
                Files.move(temporary, target);
            } finally {
                Files.deleteIfExists(temporary);
            }
            return new Summary(snapshot.books().size(), snapshot.bookmarks(), snapshot.quotes(), included);
        } finally {
            Files.deleteIfExists(catalogFile);
        }
    }

    private Snapshot writeSnapshot(Path catalogFile, ReaderSettings settings, BooleanSupplier cancelled) throws IOException {
        PersistentState catalog = library.backupSnapshot(new ReaderSettings(settings));
        validate(catalog);
        library.writeCatalog(catalogFile, catalog, cancelled);
        var books = catalog.books.stream().map(book -> new Source(book.getId(), book.getFilePath())).toList();
        return new Snapshot(books, catalog.bookmarks.size(), catalog.highlights.size());
    }

    public Preview inspect(Path backup) throws IOException {
        return inspect(backup, () -> false);
    }

    public Preview inspect(Path backup, BooleanSupplier cancelled) throws IOException {
        checkCancelled(cancelled);
        try (var zip = open(backup)) {
            return read(zip, cancelled).preview();
        }
    }

    public void stageRestore(Path backup, Preview confirmed) throws IOException {
        stageRestore(backup, confirmed, () -> false);
    }

    public void stageRestore(Path backup, Preview confirmed, BooleanSupplier cancelled) throws IOException {
        stageRestore(backup, confirmed, false, cancelled);
    }

    public void replaceRestore(Path backup, Preview confirmed, BooleanSupplier cancelled) throws IOException {
        stageRestore(backup, confirmed, true, cancelled);
    }

    private void stageRestore(Path backup, Preview confirmed, boolean replace, BooleanSupplier cancelled)
            throws IOException {
        checkCancelled(cancelled);
        var expected = library.restoreStatus();
        Path root = null;
        try {
            PersistentState catalog;
            try (var zip = open(backup)) {
                Contents contents = read(zip, cancelled);
                if (!contents.preview().equals(confirmed)) {
                    throw changedArchive();
                }
                catalog = contents.catalog();
                root = Files.createTempDirectory(library.getBooksDir(), "Recovered-");
                restoreFiles(zip, catalog, root, cancelled);
            }
            library.stageRestore(catalog, replace, expected, cancelled);
        } catch (IOException | RuntimeException ex) {
            cleanup(root, ex);
            throw ex;
        }
    }

    private static ZipFile open(Path backup) throws IOException {
        if (!Files.isRegularFile(backup) || Files.size(backup) > ARCHIVE_LIMIT + CATALOG_LIMIT) {
            throw new IOException("Архив недоступен или превышает допустимый размер.");
        }
        ZipDirectory.check(backup, ENTRY_LIMIT);
        return new ZipFile(backup.toFile());
    }

    private Contents read(ZipFile zip, BooleanSupplier cancelled) throws IOException {
        if (zip.size() > ENTRY_LIMIT) throw new IOException("Слишком много записей в архиве.");
        ZipEntry catalogEntry = null;
        Map<String, Long> files = new HashMap<>();
        var entries = zip.entries();
        long total = 0;
        while (entries.hasMoreElements()) {
            checkCancelled(cancelled);
            var entry = entries.nextElement();
            String name = entry.getName();
            long size = entry.getSize();
            long limit = CATALOG.equals(name) ? CATALOG_LIMIT : BOOK_LIMIT;
            if (size <= 0 || size > limit || size > ARCHIVE_LIMIT - total || entry.getCrc() < 0) {
                throw new IOException("Некорректный размер записи в архиве.");
            }
            total += size;
            if (CATALOG.equals(name) && catalogEntry == null) {
                catalogEntry = entry;
            } else if (name.startsWith(BOOKS) && ProgressStore.validId(name.substring(BOOKS.length()))
                    && files.putIfAbsent(name.substring(BOOKS.length()), entry.getCrc()) == null) {
                // File slots are UUIDs. Archive names are never used as filesystem paths.
            } else {
                throw new IOException("Неизвестная или повторяющаяся запись в архиве.");
            }
        }
        if (catalogEntry == null) throw new IOException("Архив библиотеки LuminaRead не распознан.");
        Path catalogPath = Files.createTempFile(library.profileDirectory(), ".backup-", ".bin");
        try {
            extract(zip, catalogEntry, catalogPath, CATALOG_LIMIT, cancelled);
            var catalog = LibraryStorageService.readBackupState(catalogPath, cancelled);
            if (!validate(catalog).containsAll(files.keySet())) {
                throw new IOException("В архиве есть файлы без записей в каталоге.");
            }
            normalizeDisplay(catalog.settings);
            return new Contents(catalog, new Preview(summary(catalog, files.size()), catalogEntry.getCrc(), files));
        } finally {
            Files.deleteIfExists(catalogPath);
        }
    }

    private void restoreFiles(ZipFile zip, PersistentState catalog, Path root, BooleanSupplier cancelled)
            throws IOException {
        Map<String, String> currentPaths = new HashMap<>();
        for (Book book : library.getAllBooks()) currentPaths.put(book.getId(), book.getFilePath());
        var paths = restorePaths(zip, catalog.books, root, currentPaths, cancelled);
        for (Book book : catalog.books) book.setFilePath(paths.get(book.getId()).toString());
    }

    private static Map<String, Path> restorePaths(ZipFile zip, List<Book> books, Path root,
                                                  Map<String, String> currentPaths, BooleanSupplier cancelled)
            throws IOException {
        var paths = new HashMap<String, Path>();
        long remaining = ARCHIVE_LIMIT - zip.getEntry(CATALOG).getSize();
        for (Book book : books) {
            checkCancelled(cancelled);
            var entry = zip.getEntry(BOOKS + book.getId());
            Path target = root.resolve(book.getId()).resolve(portableName(book.getFilePath()));
            String current = currentPaths.get(book.getId());
            if (entry != null) {
                Files.createDirectory(target.getParent());
                Files.createFile(target);
                remaining -= extract(zip, entry, target, Math.min(BOOK_LIMIT, remaining), cancelled);
            } else if (current != null && Files.isRegularFile(Path.of(current))) {
                target = Path.of(current);
            }
            paths.put(book.getId(), target);
        }
        return paths;
    }

    private static String portableName(String source) {
        String normalized = source.replace('\\', '/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1)
                .replaceAll("[^\\p{L}\\p{M}\\p{N} ._()+-]", "_").strip().replaceAll("[. ]+$", "");
        if (name.isBlank()) return "book";
        if (name.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])([ .].*)?")) return "book-" + name;
        if (name.codePointCount(0, name.length()) <= 60) return name;
        int dot = name.lastIndexOf('.');
        return name.substring(0, name.offsetByCodePoints(0, 48))
                + (dot >= name.length() - 12 ? name.substring(dot) : "");
    }

    static Set<String> validate(PersistentState catalog) throws IOException {
        var ids = new HashSet<String>();
        try {
            if (catalog.settings == null || catalog.books.size() >= ENTRY_LIMIT) {
                throw new IOException("Некорректный каталог в архиве.");
            }
            var settings = catalog.settings;
            if (settings.getDisplayConfig() == null || settings.getOpdsConfig() == null
                    || !Double.isFinite(settings.getLineHeight()) || !Double.isFinite(settings.getDimmerOpacity())) {
                throw new IOException("Некорректные настройки в архиве.");
            }
            for (String url : settings.getCustomOpdsCatalogs()) {
                if (url == null) throw new IOException("Некорректный каталог OPDS в архиве.");
            }
            for (Book book : catalog.books) {
                if (!ProgressStore.validId(book.getId()) || !ids.add(book.getId()) || book.getFilePath() == null
                        || book.getTitle() == null || book.getAuthor() == null || book.getFormat() == null
                        || book.getSeries() == null || book.getDescription() == null || book.getTags() == null
                        || !Double.isFinite(book.getProgressPercent()) || book.getProgressPercent() < 0
                        || book.getProgressPercent() > 100 || book.getTextOffset() < -1 || book.getPdfPage() < -1
                        || book.isPdfPageView() && book.getPdfPage() < 0) {
                    throw new IOException("Некорректная книга в архиве.");
                }
            }
            LibraryStorageService.verifyCollections(catalog, ids);
            for (var bookmark : catalog.bookmarks) {
                if (!ProgressStore.validId(bookmark.getId()) || !ProgressStore.validId(bookmark.getBookId())
                        || bookmark.getPdfPage() < -1) {
                    throw new IOException("Некорректная закладка в архиве.");
                }
            }
            for (var quote : catalog.highlights) {
                if (!ProgressStore.validId(quote.getId()) || !ProgressStore.validId(quote.getBookId())) {
                    throw new IOException("Некорректная цитата в архиве.");
                }
                if (quote.getPdfAnchor() != null && !ids.contains(quote.getBookId())) {
                    throw new IOException("В архиве есть заметка PDF без книги в каталоге.");
                }
            }
        } catch (ClassCastException | NullPointerException ex) {
            throw new IOException("Некорректные данные библиотеки в архиве.", ex);
        }
        return ids;
    }

    private static void normalizeDisplay(ReaderSettings settings) {
        settings.setFontFamily(settings.getFontFamily().replaceAll("['\\\\\r\n]", ""));
        settings.setFontSize(settings.getFontSize());
        settings.setLineHeight(settings.getLineHeight());
        settings.setDimmerOpacity(settings.getDimmerOpacity());
        settings.setParagraphSpacingPx(settings.getParagraphSpacingPx());
        settings.setHorizontalMarginPx(settings.getHorizontalMarginPx());
        settings.setVerticalMarginPx(settings.getVerticalMarginPx());
        settings.setCharsPerPage(settings.getCharsPerPage());
        settings.setAutoScrollSpeed(settings.getAutoScrollSpeed());
        settings.setTtsRateWpm(settings.getTtsRateWpm());
    }

    private static Summary summary(PersistentState catalog, int files) {
        return new Summary(catalog.books.size(), catalog.bookmarks.size(), catalog.highlights.size(), files);
    }

    private static long add(ZipOutputStream zip, Path source, String name, long limit, BooleanSupplier cancelled)
            throws IOException {
        var before = Files.readAttributes(source, BasicFileAttributes.class);
        if (before.size() > limit) throw new IOException("Книги превышают допустимый размер архива.");
        zip.putNextEntry(new ZipEntry(name));
        try (InputStream in = Files.newInputStream(source)) {
            long size = transfer(in, zip, limit, cancelled);
            var after = Files.readAttributes(source, BasicFileAttributes.class);
            if (size == 0 || size != before.size() || size != after.size()
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !java.util.Objects.equals(before.fileKey(), after.fileKey())) {
                throw new IOException("Файл изменился при создании копии.");
            }
            zip.closeEntry();
            return size;
        }
    }

    private static long extract(ZipFile zip, ZipEntry entry, Path target, long limit, BooleanSupplier cancelled)
            throws IOException {
        try (var in = new CheckedInputStream(zip.getInputStream(entry), new CRC32());
             var out = Files.newOutputStream(target, StandardOpenOption.WRITE)) {
            long size = transfer(in, out, Math.min(limit, entry.getSize()), cancelled);
            if (size != entry.getSize() || in.getChecksum().getValue() != entry.getCrc()) {
                throw new IOException("Запись архива повреждена.");
            }
            return size;
        }
    }

    private static long transfer(InputStream in, OutputStream out, long limit, BooleanSupplier cancelled) throws IOException {
        byte[] buffer = new byte[32 * 1024];
        long total = 0;
        for (int count; (count = in.read(buffer)) != -1; ) {
            checkCancelled(cancelled);
            if (count > limit - total) throw new IOException("Превышен допустимый размер архива.");
            out.write(buffer, 0, count);
            total += count;
        }
        return total;
    }

    static void checkCancelled(BooleanSupplier cancelled) throws InterruptedIOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Операция отменена.");
        }
    }

    private record Contents(PersistentState catalog, Preview preview) {}
}
