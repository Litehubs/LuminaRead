package com.luminaread.ui;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.manga.MangaItem;
import com.luminaread.model.manga.MangaSearchResult;
import com.luminaread.service.MangaService;
import com.luminaread.service.manga.MangaPageData;
import com.luminaread.service.manga.MangaStateRepository;
import com.luminaread.service.offline.ChapterStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class MangaOfflineTest {
    private static final MangaItem TITLE = new MangaItem("title", "Test manga", "", "", "fake-cover", "MangaDex", "", "");
    private static final MangaChapter CHAPTER = new MangaChapter("selected", "2", "12", "Test chapter", "en", TITLE.source);
    private static final ChapterStore.Key KEY = new ChapterStore.Key(TITLE.id, CHAPTER.id);

    @Test void downloadsSelectedChapterThenReadsResumesAndRemovesItWithoutNetwork(@TempDir Path home) throws Exception {
        Path state = home.resolve("manga.json");
        Path files = home.resolve("files");
        var repository = new MangaStateRepository(state);
        repository.saveState(Map.of(), Map.of(), Map.of(), Map.of("readingMode", "1"));
        var service = new Source(repository);
        var store = new ChapterStore(files);
        var panel = onEdt(() -> newPanel(service, store));
        try {
            SwingUtilities.invokeAndWait(panel::openCatalog);
            await(() -> button(panel, "Открыть тайтл 📖") != null);
            SwingUtilities.invokeAndWait(() -> click(panel, "Открыть тайтл 📖"));
            await(() -> enabled(panel, "Скачать выбранную главу") && label(panel, "Обложка недоступна") != null);
            SwingUtilities.invokeAndWait(() -> click(panel, "Скачать выбранную главу"));
            await(() -> labelContaining(panel, "Глава скачана") != null);
            assertEquals(3, store.find(KEY).orElseThrow().parts());
            assertEquals(List.of(), onEdt(panel::recentReading));
            assertEquals(3, service.downloaded.get());
            service.online.set(false);

            SwingUtilities.invokeAndWait(() -> click(panel, "На устройстве"));
            await(() -> labelContaining(panel, "Глав на устройстве: 1 ·") != null && button(panel, "Читать") != null);
            SwingUtilities.invokeAndWait(() -> click(panel, "Читать"));
            await(() -> loadedPage(panel, 1));
            SwingUtilities.invokeAndWait(() -> accessibleButton(panel, "Следующая страница").doClick(0));
            await(() -> loadedPage(panel, 2));
        } finally {
            dispose(panel);
        }

        var offlineService = new Source(new MangaStateRepository(state));
        offlineService.online.set(false);
        var reopenedStore = new ChapterStore(files);
        var reopened = onEdt(() -> newPanel(offlineService, reopenedStore));
        try {
            SwingUtilities.invokeAndWait(() -> assertTrue(reopened.resumeReading(TITLE.id)));
            await(() -> loadedPage(reopened, 2));
            SwingUtilities.invokeAndWait(() -> accessibleButton(reopened, "Следующая страница").doClick(0));
            await(() -> loadedPage(reopened, 3));
            SwingUtilities.invokeAndWait(() -> click(reopened, "← К главам"));
            await(() -> button(reopened, "Удалить") != null);
            SwingUtilities.invokeAndWait(() -> click(reopened, "Удалить"));
            await(() -> label(reopened, "На устройстве пока нет скачанных глав.") != null);
            assertTrue(reopenedStore.list().isEmpty());
            assertEquals("Гл. 12 · MangaDex", onEdt(reopened::recentReading).get(0).detail());
            assertEquals(0, service.denied.get());
            assertEquals(0, offlineService.denied.get());
        } finally {
            dispose(reopened);
        }
    }

    @Test void anImageFailureOrCancellationLeavesNoChapter(@TempDir Path home) throws Exception {
        var store = new ChapterStore(home.resolve("files"));
        var allowed = new AtomicBoolean(true);
        var source = new Source(new MangaStateRepository(home.resolve("state"))) {
            @Override public byte[] fetchDownloadPage(MangaChapter chapter, String url) throws IOException {
                if (url.equals("two")) {
                    allowed.set(false);
                    return null;
                }
                return super.fetchDownloadPage(chapter, url);
            }
        };
        assertThrows(IOException.class, () -> MangaOfflineChapter.download(store, source, TITLE, CHAPTER, () -> true));
        assertTrue(store.list().isEmpty());
        allowed.set(true);
        assertThrows(IOException.class, () -> MangaOfflineChapter.download(store, source, TITLE, CHAPTER, allowed::get));
        assertTrue(store.list().isEmpty());
    }

    @Test void sourceFilterWorksIndependentlyInEachSection(@TempDir Path home) throws Exception {
        var mangaDex = new MangaItem("dex", "From MangaDex", "", "", "", "MangaDex", "", "");
        var mangaLib = new MangaItem("lib", "From MangaLib", "", "", "", "MangaLib (RU)", "", "");
        var titles = Map.of(mangaDex.id, mangaDex, mangaLib.id, mangaLib);
        var state = new MangaStateRepository(home.resolve("manga.json"));
        state.saveState(titles, titles, Map.of(), Map.of());

        var store = new ChapterStore(home.resolve("files"));
        byte[] image = MangaPageData.encode(new BufferedImage(10, 20, BufferedImage.TYPE_INT_RGB));
        store.save(new ChapterStore.Key(mangaDex.id, "chapter"), mangaDex.title, "Гл. 1",
                Map.of("source", mangaDex.source), output -> output.add(image));
        store.save(new ChapterStore.Key(mangaLib.id, "chapter"), mangaLib.title, "Гл. 2",
                Map.of("chapterSource", mangaLib.source), output -> output.add(image));
        store.save(new ChapterStore.Key("legacy", "chapter"), "Unknown source", "Гл. 3", Map.of(),
                output -> output.add(image));

        var searchFilter = new AtomicReference<String>();
        var source = new Source(state) {
            @Override public MangaSearchResult searchMangaDetailed(String query, String filter) {
                searchFilter.set(filter);
                return new MangaSearchResult(List.of(), List.of());
            }
        };
        var panel = onEdt(() -> newPanel(source, store));
        try {
            SwingUtilities.invokeAndWait(() -> select(panel, "Источник:", "MangaDex (EN/RU)"));
            await(() -> "MangaDex (EN/RU)".equals(searchFilter.get()));

            SwingUtilities.invokeAndWait(() -> {
                combo(panel, "Раздел:").setSelectedIndex(1);
                assertEquals("Все источники", combo(panel, "Источник:").getSelectedItem().toString());
                select(panel, "Источник:", "MangaLib (RU)");
                assertNotNull(label(panel, mangaLib.title));
                assertNull(label(panel, mangaDex.title));

                combo(panel, "Раздел:").setSelectedIndex(2);
                assertEquals("Все источники", combo(panel, "Источник:").getSelectedItem().toString());
                select(panel, "Источник:", "MangaDex (EN/RU)");
                assertNotNull(label(panel, mangaDex.title));
                assertNull(label(panel, mangaLib.title));

                select(panel, "Раздел:", "На устройстве");
                assertEquals("Все источники", combo(panel, "Источник:").getSelectedItem().toString());
                assertTrue(combo(panel, "Источник:").isEnabled());
            });
            await(() -> labelContaining(panel, "Глав на устройстве: 3 ·") != null && label(panel, "Unknown source") != null);
            SwingUtilities.invokeAndWait(() -> select(panel, "Источник:", "MangaLib (RU)"));
            await(() -> labelContaining(panel, "Глав на устройстве: 1 ·") != null);
            assertNotNull(onEdt(() -> label(panel, mangaLib.title)));
            assertNull(onEdt(() -> label(panel, mangaDex.title)));
            SwingUtilities.invokeAndWait(() -> select(panel, "Источник:", "Remanga (RU)"));
            await(() -> label(panel, "Для выбранного источника нет скачанных глав.") != null);
            assertEquals(3, store.list().size());

            SwingUtilities.invokeAndWait(() -> {
                combo(panel, "Раздел:").setSelectedIndex(1);
                assertEquals("MangaLib (RU)", combo(panel, "Источник:").getSelectedItem().toString());
                combo(panel, "Раздел:").setSelectedIndex(0);
                assertEquals("MangaDex (EN/RU)", combo(panel, "Источник:").getSelectedItem().toString());
            });
        } finally {
            dispose(panel);
        }
    }

    @Test void scrollModeLoadsNearbyPagesAndRestoresThePositionWithinAPage(@TempDir Path home) throws Exception {
        Path state = home.resolve("manga.json");
        var files = new ChapterStore(home.resolve("files"));
        byte[] image = MangaPageData.encode(new BufferedImage(10, 20, BufferedImage.TYPE_INT_RGB));
        files.save(KEY, TITLE.title, CHAPTER.toString(), Map.of("number", CHAPTER.number, "source", TITLE.source),
                output -> {
                    for (int i = 0; i < 24; i++) output.add(image);
                });
        var source = new Source(new MangaStateRepository(state));
        source.online.set(false);
        var panel = onEdt(() -> newPanel(source, files));
        try {
            SwingUtilities.invokeAndWait(() -> select(panel, "Раздел:", "На устройстве"));
            await(() -> button(panel, "Читать") != null);
            SwingUtilities.invokeAndWait(() -> {
                click(panel, "Читать");
                layoutReader(panel, 900);
            });
            await(() -> scrollPage(panel, 1).hasImage());
            SwingUtilities.invokeAndWait(() -> {
                assertTrue(scrollPage(panel, 0).hasImage());
                assertFalse(scrollPage(panel, 20).hasImage());
                MangaPageView target = scrollPage(panel, 9);
                mangaScroll(panel).getViewport().setViewPosition(new Point(0, target.getY() + target.getHeight() / 3));
            });
            await(() -> scrollPage(panel, 9).hasImage() && !scrollPage(panel, 0).hasImage());
            assertEquals(1.0 / 3, onEdt(() -> pageOffset(panel, 9)), 0.005);
        } finally {
            dispose(panel);
        }

        var restartedSource = new Source(new MangaStateRepository(state));
        restartedSource.online.set(false);
        var restarted = onEdt(() -> newPanel(restartedSource, new ChapterStore(home.resolve("files"))));
        try {
            SwingUtilities.invokeAndWait(() -> assertTrue(restarted.resumeReading(TITLE.id)));
            await(() -> {
                layoutReader(restarted, 700);
                return mangaScroll(restarted) != null && scrollPage(restarted, 9).hasImage();
            });
            assertEquals(1.0 / 3, onEdt(() -> pageOffset(restarted, 9)), 0.005);
            assertFalse(onEdt(() -> scrollPage(restarted, 0).hasImage()));
            SwingUtilities.invokeAndWait(() -> click(restarted, "📖 Постранично"));
            await(() -> label(restarted, "Стр. 10 / 24") != null && scrollPage(restarted, 0).hasImage());
            assertEquals(0, source.denied.get());
            assertEquals(0, restartedSource.denied.get());
        } finally {
            dispose(restarted);
        }
    }

    private static double pageOffset(MangaPanel panel, int index) {
        MangaPageView page = scrollPage(panel, index);
        int top = mangaScroll(panel).getViewport().getViewPosition().y;
        return (double) (top - page.getY()) / page.getHeight();
    }

    private static JScrollPane mangaScroll(MangaPanel panel) {
        return find(panel, JScrollPane.class, pane -> pane.getViewport().getView() instanceof MangaReaderCanvas);
    }

    private static MangaPageView scrollPage(MangaPanel panel, int index) {
        return (MangaPageView) ((MangaReaderCanvas) mangaScroll(panel).getViewport().getView()).getComponent(index);
    }

    private static void layoutReader(MangaPanel panel, int width) {
        panel.setSize(width, 650);
        layoutTree(panel);
    }

    private static void layoutTree(Container parent) {
        parent.doLayout();
        for (Component child : parent.getComponents()) {
            if (child.isVisible() && child instanceof Container container) layoutTree(container);
        }
    }

    private static MangaPanel newPanel(Source service, ChapterStore store) {
        var panel = new MangaPanel(null, service, false, store);
        panel.setAnimationsEnabled(false);
        return panel;
    }

    private static class Source extends MangaService {
        final AtomicBoolean online = new AtomicBoolean(true);
        final AtomicInteger denied = new AtomicInteger();
        final AtomicInteger downloaded = new AtomicInteger();

        Source(MangaStateRepository state) { super(null, null, null, state, null); }

        @Override public MangaSearchResult searchMangaDetailed(String query, String filter) {
            requireNetwork();
            return new MangaSearchResult(List.of(TITLE), List.of());
        }
        @Override public List<MangaChapter> fetchChapters(MangaItem item) {
            requireNetwork();
            return List.of(CHAPTER);
        }
        @Override public String fetchDescription(MangaItem item) {
            requireNetwork();
            return "";
        }
        @Override public List<String> fetchPageUrls(MangaChapter chapter) {
            requireNetwork();
            throw new AssertionError("Reading used the network instead of the saved pages");
        }
        @Override public List<String> fetchDownloadPageUrls(MangaChapter chapter) {
            requireNetwork();
            assertEquals(CHAPTER.id, chapter.id);
            return List.of("one", "two", "three");
        }
        @Override public BufferedImage loadImageCached(String url) {
            requireNetwork();
            return null;
        }
        @Override public BufferedImage loadMangaPageCached(String url) {
            requireNetwork();
            return null;
        }
        @Override public byte[] fetchDownloadPage(MangaChapter chapter, String url) throws IOException {
            requireNetwork();
            downloaded.incrementAndGet();
            return MangaPageData.encode(new BufferedImage(10, url.length() + 10, BufferedImage.TYPE_INT_RGB));
        }
        private void requireNetwork() {
            if (!online.get()) {
                denied.incrementAndGet();
                throw new AssertionError("A network method ran during offline reading");
            }
        }
    }

    private static boolean loadedPage(MangaPanel panel, int index) {
        var page = find(panel, MangaPageView.class, ignored -> true);
        return label(panel, "Стр. " + index + " / 3") != null && page != null && !page.getComponent(0).isVisible();
    }

    private static void click(Container panel, String text) {
        JButton button = button(panel, text);
        assertNotNull(button);
        button.doClick(0);
    }
    private static boolean enabled(Container panel, String text) {
        JButton button = button(panel, text);
        return button != null && button.isEnabled();
    }
    private static JButton button(Container panel, String text) {
        return find(panel, JButton.class, candidate -> text.equals(candidate.getText()));
    }
    private static JButton accessibleButton(Container panel, String name) {
        JButton button = find(panel, JButton.class, candidate -> name.equals(candidate.getAccessibleContext().getAccessibleName()));
        assertNotNull(button);
        return button;
    }
    private static JLabel label(Container panel, String text) {
        return find(panel, JLabel.class, candidate -> text.equals(candidate.getText()));
    }
    private static JLabel labelContaining(Container panel, String text) {
        return find(panel, JLabel.class, candidate -> candidate.getText() != null && candidate.getText().contains(text));
    }
    private static JComboBox<?> combo(Container panel, String name) {
        JComboBox<?> combo = find(panel, JComboBox.class, candidate -> name.equals(candidate.getAccessibleContext().getAccessibleName()));
        assertNotNull(combo, name);
        return combo;
    }
    private static void select(Container panel, String name, String item) {
        JComboBox<?> combo = combo(panel, name);
        for (int i = 0; i < combo.getItemCount(); i++) {
            if (item.equals(combo.getItemAt(i).toString())) {
                combo.setSelectedIndex(i);
                return;
            }
        }
        fail("Missing option " + item);
    }
    private static <T extends Component> T find(Component root, Class<T> type, java.util.function.Predicate<T> test) {
        if (!root.isVisible()) return null;
        if (type.isInstance(root) && test.test(type.cast(root))) return type.cast(root);
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                T found = find(child, type, test);
                if (found != null) return found;
            }
        }
        return null;
    }
    private static void dispose(MangaPanel panel) throws Exception {
        try {
            onEdt(panel::flushPreferences).get(5, TimeUnit.SECONDS);
        } finally {
            SwingUtilities.invokeAndWait(panel::disposeResources);
        }
    }

    private static <T> T onEdt(Supplier<T> action) throws Exception {
        var result = new AtomicReference<T>();
        SwingUtilities.invokeAndWait(() -> result.set(action.get()));
        return result.get();
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (onEdt(condition::getAsBoolean)) return;
            Thread.sleep(20);
        }
        fail("The expected manga view did not appear");
    }
}
