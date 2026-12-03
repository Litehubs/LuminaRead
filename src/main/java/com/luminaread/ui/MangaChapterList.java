package com.luminaread.ui;

import com.luminaread.model.manga.MangaChapter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Keeps chapter order and language selection separate from Swing controls. */
final class MangaChapterList {
    private List<MangaChapter> all = List.of();
    private List<MangaChapter> visible = List.of();
    private List<String> languages = List.of();
    private String language = "";
    private boolean ascending = true;

    void clear() {
        all = List.of(); visible = List.of(); languages = List.of(); language = "";
    }

    void setChapters(List<MangaChapter> chapters) {
        all = List.copyOf(chapters);
        var found = new LinkedHashSet<String>();
        for (MangaChapter chapter : all) {
            found.add(chapter.language.toLowerCase(Locale.ROOT));
        }
        List<String> ordered = new ArrayList<>();
        if (found.remove("ru")) ordered.add("ru");
        if (found.remove("en")) ordered.add("en");
        ordered.addAll(found);
        languages = List.copyOf(ordered);
        language = languages.isEmpty() ? "" : languages.get(0);
        refresh();
    }

    void selectLanguage(String selected) {
        if (!languages.contains(selected)) throw new IllegalArgumentException("Unknown chapter language");
        language = selected;
        refresh();
    }

    void toggleOrder() { ascending = !ascending; refresh(); }
    boolean isAscending() { return ascending; }
    List<String> languages() { return languages; }
    String language() { return language; }
    List<MangaChapter> visible() { return visible; }

    int selectSavedChapter(ChapterProgress progress) {
        var chapter = progress.find(all, entry -> entry.id, entry -> entry.number);
        if (chapter == null) return -1;
        String chapterLanguage = chapter.language.toLowerCase(Locale.ROOT);
        if (languages.contains(chapterLanguage)) selectLanguage(chapterLanguage);
        return visible.indexOf(chapter);
    }

    private void refresh() {
        List<MangaChapter> filtered = new ArrayList<>();
        for (MangaChapter chapter : all) {
            if (language.equalsIgnoreCase(chapter.language)) filtered.add(chapter);
        }
        if (!ascending) Collections.reverse(filtered);
        visible = List.copyOf(filtered);
    }
}
