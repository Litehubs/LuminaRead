package com.luminaread.service;

import com.luminaread.model.Bookmark;
import com.luminaread.model.Highlight;

import java.util.List;
import java.util.Locale;
import java.util.Set;

public record LibraryNotes(List<Bookmark> bookmarks, List<Highlight> highlights) {
    public LibraryNotes {
        bookmarks = List.copyOf(bookmarks);
        highlights = List.copyOf(highlights);
    }

    static LibraryNotes select(List<Bookmark> bookmarks, List<Highlight> highlights, Set<String> bookIds, String query) {
        String needle = normalize(query == null ? "" : query.strip());
        return new LibraryNotes(
                bookmarks.stream().filter(b -> bookIds == null || bookIds.contains(b.getBookId()))
                        .filter(b -> matches(needle, b.getBookTitle(), b.getChapterTitle(), b.getLabel(), b.getSnippet()))
                        .toList(),
                highlights.stream().filter(h -> bookIds == null || bookIds.contains(h.getBookId()))
                        .filter(h -> matches(needle, h.getBookTitle(), h.getChapterTitle(), h.getSelectedText(), h.getNote()))
                        .toList());
    }

    private static boolean matches(String needle, String... values) {
        if (needle.isEmpty()) return true;
        for (String value : values) {
            if (normalize(value).contains(needle)) return true;
        }
        return false;
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replace('ё', 'е');
    }
}
