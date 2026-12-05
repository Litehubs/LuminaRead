package com.luminaread.ui;

import com.luminaread.model.ranobe.RanobeChapter;
import com.luminaread.model.ranobe.RanobeChapterContent;
import com.luminaread.model.ranobe.RanobeItem;
import com.luminaread.service.RanobeService;
import com.luminaread.service.offline.ChapterStore;
import com.luminaread.service.ranobe.RanobeStateRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RanobeOfflineTest {
    private static final RanobeItem TITLE = new RanobeItem("title", "Test title", "", "", "", "", "", "", List.of(), List.of());
    private static final RanobeChapter CHAPTER = new RanobeChapter("title|1|7|9", "1", "7", "Глава", "9", "Команда");
    private static final ChapterStore.Key KEY = new ChapterStore.Key(TITLE.id, CHAPTER.id);

    @TempDir Path home;

    @Test void downloadedChapterReopensWithSavedPageAndCanBeRemovedWithoutNetwork() throws Exception {
        var store = new ChapterStore(home.resolve("offline"));
        var offline = new AtomicBoolean(false);
        var unexpectedRequests = new AtomicInteger();
        String html = "<h2>Начало главы</h2><p><b>Жирный</b> и <em>курсив</em>.</p>"
                + "<p><img src='https://invalid.example/illustration.png'></p>"
                + "<p>Строка длинной главы для проверки постраничного чтения.</p>".repeat(180)
                + "<blockquote>Последняя строка главы</blockquote>";
        var service = service(offline, unexpectedRequests, () -> new RanobeChapterContent(CHAPTER.title,
                CHAPTER.volume, CHAPTER.number, html, "Форматированный текст", List.of()));
        RanobePanel initial = edt(() -> panel(service, store, offline, unexpectedRequests, true));
        try {
            await(() -> button(initial, "Открыть ранобэ 📜") != null);
            click(initial, "Открыть ранобэ 📜");
            await(() -> button(initial, "Скачать текст главы") != null && button(initial, "Скачать текст главы").isEnabled());
            click(initial, "Скачать текст главы");
            await(() -> labels(initial).stream().anyMatch(label -> label.getText().startsWith("Текст главы скачан")));
            var entry = store.find(KEY).orElseThrow();
            assertTrue(entry.bytes() > 0);
            String persisted = new String(store.read(KEY, 0), StandardCharsets.UTF_8);
            assertTrue(persisted.contains("<b>") && persisted.contains("<em>") && persisted.contains("<blockquote>"), persisted);
            assertFalse(persisted.contains("illustration.png"), persisted);

            offline.set(true);
            click(initial, "На устройстве");
            await(() -> button(initial, "Читать") != null);
            click(initial, "Читать");
            await(() -> editorText(initial).contains("Последняя строка главы"));
            assertTrue(edt(() -> editorText(initial).contains("Начало главы")));
            click(initial, "📖 Постранично");
            click(initial, "▶");
            await(() -> labels(initial).stream().anyMatch(label -> label.getText().startsWith("Стр. 2 /")));
        } finally {
            dispose(initial);
        }

        var relaunchedService = service(offline, unexpectedRequests, () -> fail("Unexpected download on resume"));
        RanobePanel relaunched = edt(() -> panel(relaunchedService, store, offline, unexpectedRequests, false));
        try {
            assertTrue(edt(() -> relaunched.resumeReading(TITLE.id)));
            await(() -> labels(relaunched).stream().anyMatch(label -> label.getText().startsWith("Стр. 2 /")));
            click(relaunched, "← К главам");
            await(() -> button(relaunched, "Удалить") != null);
            click(relaunched, "Удалить");
            await(() -> labels(relaunched).stream().anyMatch(label -> label.getText().startsWith("Скачанных глав нет")));
            assertTrue(store.find(KEY).isEmpty());
            assertEquals(0, unexpectedRequests.get());
        } finally {
            dispose(relaunched);
        }
    }

    @Test void cancellingDownloadInterruptsSourceAndDoesNotPublishChapter() throws Exception {
        var store = new ChapterStore(home.resolve("offline"));
        var started = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var service = service(new AtomicBoolean(), new AtomicInteger(), () -> {
            started.countDown();
            try {
                released.await();
            } catch (InterruptedException cancelled) {
                interrupted.countDown();
                throw cancelled;
            }
            return new RanobeChapterContent("", "1", "7", "<p>Text</p>", "Text", List.of());
        });
        RanobePanel panel = edt(() -> panel(service, store, new AtomicBoolean(), new AtomicInteger(), true));
        try {
            await(() -> button(panel, "Открыть ранобэ 📜") != null);
            click(panel, "Открыть ранобэ 📜");
            await(() -> button(panel, "Скачать текст главы") != null && button(panel, "Скачать текст главы").isEnabled());
            click(panel, "Скачать текст главы");
            assertTrue(started.await(5, TimeUnit.SECONDS));
            click(panel, "Отменить скачивание");
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertTrue(store.find(KEY).isEmpty());
        } finally {
            released.countDown();
            dispose(panel);
        }
    }

    @Test void restrictedChapterExplainsWhyDownloadIsUnavailable() throws Exception {
        var store = new ChapterStore(home.resolve("offline"));
        var restricted = new RanobeChapter("title|1|8|9", "1", "8", "Закрытая глава", "9", "Команда", false);
        var offline = new AtomicBoolean();
        var unexpectedRequests = new AtomicInteger();
        var service = service(offline, unexpectedRequests, () -> fail("Restricted download reached the source"),
                List.of(restricted));
        RanobePanel panel = edt(() -> panel(service, store, offline, unexpectedRequests, true));
        try {
            await(() -> button(panel, "Открыть ранобэ 📜") != null);
            click(panel, "Открыть ранобэ 📜");
            await(() -> labels(panel).stream().anyMatch(label ->
                    "Источник не разрешает скачивать выбранную главу.".equals(label.getText())));
            assertFalse(edt(() -> button(panel, "Скачать текст главы").isEnabled()));
            assertTrue(store.list().isEmpty());
            assertEquals(0, unexpectedRequests.get());
        } finally {
            dispose(panel);
        }
    }

    private RanobeService service(AtomicBoolean offline, AtomicInteger unexpected,
                                  Callable<RanobeChapterContent> download) {
        return service(offline, unexpected, download, List.of(CHAPTER));
    }

    private RanobeService service(AtomicBoolean offline, AtomicInteger unexpected,
                                  Callable<RanobeChapterContent> download, List<RanobeChapter> chapters) {
        return new RanobeService(null, new RanobeStateRepository(home.resolve("ranobe.json"))) {
            @Override public List<RanobeItem> searchRanobe(String query) {
                guard(offline, unexpected);
                return List.of(new RanobeItem(TITLE));
            }

            @Override public RanobeItem fetchRanobeDetails(com.luminaread.model.ranobe.RanobeItem item) {
                guard(offline, unexpected);
                return new RanobeItem(item);
            }

            @Override public List<RanobeChapter> fetchChapters(String id) {
                guard(offline, unexpected);
                return chapters.stream().map(RanobeChapter::new).toList();
            }

            @Override public RanobeChapterContent fetchChapterContent(com.luminaread.model.ranobe.RanobeChapter chapter,
                                                                     String id) {
                unexpected.incrementAndGet();
                throw new AssertionError("Unexpected online reader request");
            }

            @Override public com.luminaread.model.ranobe.RanobeChapterContent fetchChapterTextForOffline(
                    com.luminaread.model.ranobe.RanobeChapter chapter, String id) throws Exception {
                guard(offline, unexpected);
                assertEquals(CHAPTER.id, chapter.id);
                assertEquals(TITLE.id, id);
                return download.call();
            }
        };
    }

    private static RanobePanel panel(RanobeService service, ChapterStore store, AtomicBoolean offline,
                                    AtomicInteger unexpectedRequests, boolean initialSearch) {
        var panel = new RanobePanel(null, service, initialSearch, url -> {
            guard(offline, unexpectedRequests);
            return null;
        }, store);
        panel.setAnimationsEnabled(false);
        return panel;
    }

    private static void guard(AtomicBoolean offline, AtomicInteger unexpected) {
        if (offline.get()) {
            unexpected.incrementAndGet();
            throw new AssertionError("Unexpected network request while browsing downloaded chapters");
        }
    }

    private static String editorText(Container panel) throws Exception {
        var editor = visible(panel, JEditorPane.class).stream().findFirst().orElse(null);
        if (editor == null) return "";
        var document = editor.getDocument();
        return document.getText(0, document.getLength());
    }

    private static List<JLabel> labels(Container panel) {
        return visible(panel, JLabel.class);
    }

    private static JButton button(Container panel, String text) {
        return visible(panel, JButton.class).stream().filter(button -> text.equals(button.getText())).findFirst().orElse(null);
    }

    private static <T extends Component> List<T> visible(Container root, Class<T> type) {
        List<T> result = new ArrayList<>();
        for (Component component : root.getComponents()) {
            if (!component.isVisible()) continue;
            if (type.isInstance(component)) result.add(type.cast(component));
            if (component instanceof Container children) result.addAll(visible(children, type));
        }
        return result;
    }

    private static void click(RanobePanel panel, String text) throws Exception {
        edt(() -> {
            JButton button = button(panel, text);
            assertNotNull(button, text);
            button.doClick(0);
            return null;
        });
    }

    private static void dispose(RanobePanel panel) throws Exception {
        try {
            edt(panel::flushPreferences).get(5, TimeUnit.SECONDS);
        } finally {
            SwingUtilities.invokeAndWait(panel::disposeResources);
        }
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!edt(condition)) {
            assertTrue(System.nanoTime() < deadline, "Timed out waiting for the offline reader");
            Thread.sleep(25);
        }
    }

    private static <T> T edt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }
}
