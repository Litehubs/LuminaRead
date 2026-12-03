package com.luminaread.ui;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.manga.MangaItem;
import com.luminaread.model.ranobe.RanobeItem;
import com.luminaread.service.MangaService;
import com.luminaread.service.RanobeService;
import com.luminaread.service.manga.MangaStateRepository;
import com.luminaread.service.ranobe.RanobeStateRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalogResumeRaceTest {
    @Test void leavingMangaCancelsResumeAndAllowsASecondAttempt(@TempDir Path home) throws Exception {
        var saved = new MangaItem("saved", "Saved", "", "", "", "MangaDex", "", "");
        var newer = new MangaItem("newer", "Newer", "", "", "", "MangaDex", "", "");
        var repository = new MangaStateRepository(home.resolve("manga.json"));
        repository.saveState(Map.of(), history(saved, newer), Map.of("saved", "Гл. 1", "newer", "Гл. 2"), Map.of());
        var request = new ChapterRequest();
        var service = new MangaService(null, null, null, repository, null) {
            @Override public BufferedImage loadImageCached(String url) { return null; }

            @Override public List<MangaChapter> fetchChapters(MangaItem item) {
                return List.of(new MangaChapter("chapter", "1", "", "ru", item.source));
            }

            @Override public List<String> fetchPageUrls(MangaChapter chapter) {
                request.blockFirstAttempt();
                return List.of("page");
            }
        };
        var panel = onEdt(() -> new MangaPanel(null, service, false));
        verifyCancellation(panel, () -> panel.resumeReading("saved"), panel::cancelViewTransition,
                panel::recentReading, panel::disposeResources, request);
    }

    @Test void leavingRanobeCancelsResumeAndAllowsASecondAttempt(@TempDir Path home) throws Exception {
        var saved = new RanobeItem("saved", "Saved", "", "", "", "", "", "", List.of(), List.of());
        var newer = new RanobeItem("newer", "Newer", "", "", "", "", "", "", List.of(), List.of());
        var repository = new RanobeStateRepository(home.resolve("ranobe.json"));
        repository.saveState(Map.of(), history(saved, newer), Map.of("saved", "Гл. 1", "newer", "Гл. 2"), Map.of());
        var request = new ChapterRequest();
        var service = new RanobeService(null, repository) {
            @Override public List<RanobeChapter> fetchChapters(String id) {
                return List.of(new RanobeChapter("chapter", "1", "1", "", "", ""));
            }

            @Override public RanobeItem fetchRanobeDetails(com.luminaread.model.ranobe.RanobeItem item) { return null; }

            @Override public RanobeChapterContent fetchChapterContent(
                    com.luminaread.model.ranobe.RanobeChapter chapter, String id) {
                request.blockFirstAttempt();
                return new RanobeChapterContent("Chapter", "1", "1", "<p>text</p>", "text", List.of());
            }
        };
        var panel = onEdt(() -> new RanobePanel(null, service, false, url -> null));
        verifyCancellation(panel, () -> panel.resumeReading("saved"), panel::cancelViewTransition,
                panel::recentReading, panel::disposeResources, request);
    }

    private static <T> Map<String, T> history(T saved, T newer) {
        var history = new LinkedHashMap<String, T>();
        history.put("saved", saved);
        history.put("newer", newer);
        return history;
    }

    private static void verifyCancellation(JPanel panel, BooleanSupplier resume, Runnable leave,
                                           Supplier<List<ContinueReadingPanel.Entry>> recent, Runnable dispose,
                                           ChapterRequest request) throws Exception {
        var field = panel.getClass().getDeclaredField("chapterBrowser");
        field.setAccessible(true);
        var details = ((TitleChapterBrowser) field.get(panel)).getParent().getParent();
        try {
            SwingUtilities.invokeAndWait(() -> assertTrue(resume.getAsBoolean()));
            assertTrue(request.started.await(5, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(details.isVisible());
                leave.run();
                assertTrue(details.isVisible());
            });
            assertTrue(request.interrupted.await(5, TimeUnit.SECONDS));
            assertEquals("newer", onEdt(() -> recent.get().get(0).id()));

            SwingUtilities.invokeAndWait(() -> assertTrue(resume.getAsBoolean()));
            MangaDetailsRaceTest.Probe.await(() -> "saved".equals(recent.get().get(0).id()),
                    "The successfully resumed title did not move to the top");
        } finally {
            request.release.countDown();
            SwingUtilities.invokeAndWait(dispose);
        }
    }

    private static <T> T onEdt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }

    private static final class ChapterRequest {
        private final AtomicInteger attempts = new AtomicInteger();
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch interrupted = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        void blockFirstAttempt() {
            if (attempts.getAndIncrement() > 0) return;
            started.countDown();
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS), "The test did not release chapter loading");
            } catch (InterruptedException ex) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
        }
    }
}
