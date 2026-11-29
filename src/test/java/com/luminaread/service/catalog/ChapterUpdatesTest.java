package com.luminaread.service.catalog;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.ranobe.RanobeChapter;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;

import static com.luminaread.service.catalog.ChapterUpdates.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class ChapterUpdatesTest {
    @Test void countsUniqueDecimalChaptersInTheSelectedLanguage() {
        var chapters = List.of(manga("en10", "10", "en"), manga("ru2", "9,75", "RU"),
                manga("ru1", "9.750", "ru"), manga("saved", "9.5", "en"), manga("ru3", "9", "ru"));
        var progress = new ChapterUpdates.Progress("saved", "9.5");
        assertEquals(new ChapterUpdates.Result(NEW, 1, "гл. 9.75"), ChapterUpdates.manga(chapters, "ru", progress));
        assertEquals(new ChapterUpdates.Result(NEW, 1, "гл. 10"), ChapterUpdates.manga(chapters, "en", progress));
    }

    @Test void legacyMangaProgressWorksWithoutAnExactRelease() {
        var chapters = List.of(manga("chapter", "12", "ru"), manga("en", "13", "en"));
        assertEquals(CAUGHT_UP, ChapterUpdates.manga(chapters, "ru", new ChapterUpdates.Progress("", "12")).status());
        assertEquals(NO_CHAPTERS, ChapterUpdates.manga(chapters, "uk", null).status());
        assertEquals(new ChapterUpdates.Result(NOT_STARTED, 0, "гл. 12"),
                ChapterUpdates.manga(chapters, "ru", null));
    }

    @Test void anUnnumberedChapterDoesNotLeadToACaughtUpReport() {
        var chapters = List.of(manga("special", "Эпилог", "ru"));
        assertEquals(UNKNOWN_POSITION, ChapterUpdates.manga(chapters, "ru", new ChapterUpdates.Progress("", "7")).status());
    }

    @Test void ranobeHandlesChapterNumbersThatResetBetweenVolumes() {
        var chapters = List.of(ranobe("second", "2", "1"), ranobe("saved", "1", "12"), ranobe("first", "1", "1"));
        assertEquals(new ChapterUpdates.Result(NEW, 1, "т. 2, гл. 1"),
                ChapterUpdates.ranobe(chapters, new ChapterUpdates.Progress("saved", "12")));
        assertEquals(UNKNOWN_POSITION, ChapterUpdates.ranobe(chapters, new ChapterUpdates.Progress("", "1")).status());
        assertEquals(UNKNOWN_POSITION, ChapterUpdates.ranobe(chapters, new ChapterUpdates.Progress("removed", "1")).status());
    }

    @Test void aSourceFailureDoesNotHideOtherResults() {
        var entries = ChapterUpdates.check(List.of(
                new ChapterUpdates.Title("Offline", () -> { throw new IOException("Unavailable"); }),
                new ChapterUpdates.Title("Online", () -> ChapterUpdates.manga(List.of(manga("a", "2", "ru")), "ru", null))));
        assertEquals(List.of(UNAVAILABLE, NOT_STARTED), entries.stream().map(entry -> entry.result().status()).toList());
    }

    @Test void interruptStopsBeforeCheckingNextTitle() {
        try {
            assertThrows(CancellationException.class, () -> ChapterUpdates.check(List.of(
                    new ChapterUpdates.Title("Stopped", () -> { throw new InterruptedException(); }),
                    new ChapterUpdates.Title("Next", () -> fail("Checked after cancellation")))));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private static MangaChapter manga(String id, String number, String language) {
        return new MangaChapter(id, number, "", language, "MangaDex");
    }

    private static RanobeChapter ranobe(String id, String volume, String number) {
        return new RanobeChapter(id, volume, number, "", "", "");
    }
}
