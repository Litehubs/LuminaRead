package com.luminaread.ui;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.manga.MangaItem;
import com.luminaread.service.MangaService;
import com.luminaread.service.RanobeService;
import com.luminaread.service.manga.MangaStateRepository;
import com.luminaread.service.ranobe.RanobeStateRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ContinueReadingTest {
    @TempDir Path home;

    @Test void mangaReopensExactTranslationFromTheSavedProfile() throws Exception {
        var repository = new MangaStateRepository(home.resolve("manga.json"));
        var item = new MangaItem("title", "Manga", "Манга", "", "", "MangaDex", "", "");
        var viewed = new MangaItem("viewed", "Viewed only", "", "", "", "MangaDex", "", "");
        var history = new LinkedHashMap<String, MangaItem>();
        history.put(item.id, item);
        history.put(viewed.id, viewed);
        var progress = new LinkedHashMap<String, String>();
        var prefs = new LinkedHashMap<String, String>();
        ChapterProgress.remember(item.id, "release-en", "12", progress, prefs);
        repository.saveState(Map.of(), history, progress, prefs);
        var loaded = new CountDownLatch(1);
        var requested = new AtomicReference<MangaChapter>();
        var service = new MangaService(null, null, null, repository, null) {
            @Override public BufferedImage loadImageCached(String url) { return null; }

            @Override public List<MangaChapter> fetchChapters(MangaItem title) {
                return List.of(new MangaChapter("release-ru", "12", "", "ru", title.source),
                        new MangaChapter("release-en", "12", "", "en", title.source));
            }

            @Override public List<String> fetchPageUrls(MangaChapter chapter) {
                requested.set(chapter);
                loaded.countDown();
                return List.of("page");
            }
        };

        var panel = new MangaPanel(null, service, false);
        try {
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(List.of(new ContinueReadingPanel.Entry(item.id, "Манга", "Гл. 12 · MangaDex")),
                        panel.recentReading());
                panel.resumeReading(item.id);
            });
            assertTrue(loaded.await(5, TimeUnit.SECONDS));
            assertEquals("release-en", requested.get().id);
        } finally {
            SwingUtilities.invokeAndWait(panel::disposeResources);
        }
    }

    @Test void ranobeReopensAUniqueLegacyChapterAndPersistsItsExactId() throws Exception {
        var repository = new RanobeStateRepository(home.resolve("ranobe.json"));
        var item = new RanobeService.RanobeItem("title", "Novel", "", "", "", "", "", "", List.of(), List.of());
        repository.saveState(Map.of(), Map.of(item.id, item), Map.of(item.id, "Гл. 3"), Map.of());
        var requested = new AtomicReference<String>();
        var service = new RanobeService(null, repository) {
            @Override public RanobeItem fetchRanobeDetails(com.luminaread.model.ranobe.RanobeItem title) {
                return null;
            }

            @Override public List<RanobeChapter> fetchChapters(String slug) {
                return List.of(new RanobeChapter("second", "1", "2", "", "", ""),
                        new RanobeChapter("third", "1", "3", "", "", ""));
            }

            @Override public RanobeChapterContent fetchChapterContent(com.luminaread.model.ranobe.RanobeChapter chapter,
                                                                      String slug) {
                requested.set(chapter.id);
                return new RanobeChapterContent(chapter.id, chapter.volume, chapter.number,
                        "<p>Resumed novel</p>", "Resumed novel", List.of());
            }
        };

        var panel = new RanobePanel(null, service, false, url -> null);
        try {
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(List.of(new ContinueReadingPanel.Entry(item.id, "Novel", "Гл. 3")),
                        panel.recentReading());
                panel.resumeReading(item.id);
            });
            MangaDetailsRaceTest.Probe.await(() -> {
                var savedProgress = new LinkedHashMap<String, String>();
                var savedPrefs = new LinkedHashMap<String, String>();
                service.loadRanobeState(new LinkedHashMap<>(), new LinkedHashMap<>(), savedProgress, savedPrefs);
                var restored = ChapterProgress.read(item.id, savedProgress, savedPrefs);
                return restored != null && "third".equals(restored.chapterId());
            }, "Exact chapter ID was not persisted");
            assertEquals("third", requested.get());
        } finally {
            SwingUtilities.invokeAndWait(panel::disposeResources);
        }
    }

    @Test void ambiguousLegacyNumberAndMissingExactReleaseDoNotSelectTheWrongChapter() {
        var chapters = new MangaChapterList();
        chapters.setChapters(List.of(new MangaChapter("one", "8", "", "ru", "MangaDex"),
                new MangaChapter("two", "8", "", "en", "MangaDex")));
        assertEquals(-1, chapters.selectSavedChapter(new ChapterProgress("Гл. 8", "")));
        assertEquals(-1, chapters.selectSavedChapter(new ChapterProgress("Гл. 8", "removed")));
    }
}
