package com.luminaread.service.catalog;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.ranobe.RanobeChapter;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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

    @Test void volumeMetadataFromAnUnrelatedTranslationDoesNotChangeTheSelectedLanguageOrdering() {
        var chapters = List.of(manga("ru10", "10", "ru"), manga("ru11", "11", "ru"),
                new MangaChapter("en11", "2", "11", "", "en", "MangaDex"));
        var expected = new ChapterUpdates.Result(NEW, 1, "гл. 11");
        assertEquals(expected, ChapterUpdates.manga(chapters, "ru", new ChapterUpdates.Progress("ru10", "10")));
        assertEquals(expected, ChapterUpdates.manga(chapters, "ru", new ChapterUpdates.Progress("", "10")));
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

    @Test void mangaCountsAResetInTheNextVolumeEvenIfTheOldReleaseWasRemoved() {
        var chapters = List.of(
                new MangaChapter("one", "2", "1", "", "ru", "MangaLib"),
                new MangaChapter("duplicate", "2.0", "1.0", "", "ru", "MangaLib"),
                new MangaChapter("two", "2", "2", "", "ru", "MangaLib"),
                new MangaChapter("foreign", "2", "3", "", "en", "MangaLib"));
        var expected = new ChapterUpdates.Result(NEW, 2, "т. 2, гл. 2");
        assertEquals(expected, ChapterUpdates.manga(chapters, "ru", new ChapterUpdates.Progress("removed", "1", "12")));
        assertEquals(expected, ChapterUpdates.manga(chapters, "ru", new ChapterUpdates.Progress("slug|1|12|branch", "12")));
        assertEquals(UNKNOWN_POSITION,
                ChapterUpdates.manga(chapters, "ru", new ChapterUpdates.Progress("", "12")).status());
    }

    @Test void theBudgetKeepsPartialResultsAndDoesNotRunTwoChecksAgainstOneSource() throws Exception {
        var slowStarted = new CountDownLatch(1);
        var slowCancelled = new CountDownLatch(1);
        var completed = new ArrayList<String>();
        var skippedStarted = new AtomicBoolean();
        var upToDate = new ChapterUpdates.Result(CAUGHT_UP, 0, "");
        var titles = List.of(
                new ChapterUpdates.Title("Slow", "source-A", () -> {
                    slowStarted.countDown();
                    try {
                        new CountDownLatch(1).await();
                        return upToDate;
                    } finally {
                        slowCancelled.countDown();
                    }
                }),
                new ChapterUpdates.Title("Same source", "source-A", () -> {
                    skippedStarted.set(true);
                    return upToDate;
                }),
                new ChapterUpdates.Title("Fast", "source-B", () -> {
                    assertTrue(slowStarted.await(3, TimeUnit.SECONDS));
                    return upToDate;
                }));
        var results = assertTimeout(Duration.ofSeconds(4),
                () -> ChapterUpdates.check(titles, entry -> completed.add(entry.name()), Duration.ofMillis(900)));
        assertEquals(List.of("Fast"), completed);
        assertEquals(List.of(TIMED_OUT, TIMED_OUT, CAUGHT_UP), results.stream().map(entry -> entry.result().status()).toList());
        assertFalse(skippedStarted.get());
        assertTrue(slowCancelled.await(3, TimeUnit.SECONDS));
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
