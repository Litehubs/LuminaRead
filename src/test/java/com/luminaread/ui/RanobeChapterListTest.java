package com.luminaread.ui;

import com.luminaread.model.ranobe.RanobeChapter;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RanobeChapterListTest {
    private static RanobeChapter chapter(String number, String title) {
        return new RanobeChapter(number, "1", number, title, "", "");
    }

    @Test void filtersSortsAndFindsSavedProgress() {
        RanobeChapter first = chapter("1", "Начало"), second = chapter("2", "Продолжение"), third = chapter("3", "Финал");
        RanobeChapterList chapters = new RanobeChapterList();
        chapters.setChapters(List.of(first, second, third));
        assertEquals(1, chapters.savedChapterIndex(new ChapterProgress("Гл. 2", "")));
        chapters.toggleOrder();
        assertEquals(List.of(third, second, first), chapters.visible());
        chapters.filter("ПРОДОЛЖ");
        assertEquals(List.of(second), chapters.visible());
        assertEquals(0, chapters.savedChapterIndex(new ChapterProgress("Гл. 2", "")));
        chapters.filter("");
        assertEquals(List.of(third, second, first), chapters.visible());
        chapters.clear();
        assertTrue(chapters.visible().isEmpty());
        chapters.setChapters(List.of(first, third));
        assertEquals(List.of(third, first), chapters.visible());
    }

    @Test void exactSavedReleaseDoesNotFallBackToAnotherTranslation() {
        RanobeChapter first = new RanobeChapter("first", "1", "3", "Начало", "", "");
        RanobeChapter saved = new RanobeChapter("saved", "2", "3", "Продолжение", "", "");
        RanobeChapterList chapters = new RanobeChapterList();
        chapters.setChapters(List.of(first, saved));

        assertEquals(-1, chapters.savedChapterIndex(new ChapterProgress("Гл. 3", "")));
        assertEquals(1, chapters.savedChapterIndex(new ChapterProgress("Гл. 3", saved.id)));
        chapters.filter("Начало");
        assertEquals(-1, chapters.savedChapterIndex(new ChapterProgress("Гл. 3", saved.id)));
    }
}
