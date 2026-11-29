package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.model.Highlight;
import com.luminaread.model.ReaderSettings;
import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.manga.MangaItem;
import com.luminaread.model.ranobe.RanobeItemFactory;
import com.luminaread.service.LibraryStorageService;
import com.luminaread.service.MangaService;
import com.luminaread.service.OnlineCatalogService;
import com.luminaread.service.RanobeService;
import com.luminaread.service.TtsService;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JEditorPane;
import javax.swing.JFileChooser;
import javax.swing.KeyStroke;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowEvent;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Visible-frame smoke scenario, run separately from the headless unit suite with an isolated profile. */
public final class DesktopSmoke {
    private DesktopSmoke() {}

    public static void main(String[] args) throws Exception {
        if (GraphicsEnvironment.isHeadless()) throw new AssertionError("Desktop display required");
        Path profile = Path.of(System.getProperty("user.home"));
        require(Files.isDirectory(profile) && !Files.exists(profile.resolve(".luminaread")), "Use an empty profile");
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        ModernUiFactory.installGlobalUiFonts();

        var storage = new PausableLibrary();
        storage.getSettings().setReadingMode(ReaderSettings.ReadingMode.PAGED);
        Path first = book(profile, "one.txt");
        Path second = book(profile, "two.txt");
        Path third = book(profile, "three.txt");
        MainWindow[] windows = new MainWindow[1];
        try {
            onEdt(() -> {
                windows[0] = new MainWindow(storage, new OnlineCatalogService(), new TtsService(), text -> "");
                windows[0].setSize(1040, 720);
                windows[0].setVisible(true);
                find(windows[0], LibraryPanel.class).importFiles(new File[]{first.toFile(), second.toFile()});
            });
            await(() -> storage.getAllBooks().size() == 2 && dialog("Импорт книг") == null, "bulk import");
            storage.pause = true;
            onEdt(() -> find(windows[0], LibraryPanel.class).importFiles(new File[]{third.toFile(), first.toFile()}));
            require(storage.entered.await(10, TimeUnit.SECONDS), "first file did not start");
            onEdt(() -> button(dialog("Импорт книг"), "Остановить импорт").doClick());
            storage.complete.countDown();
            await(() -> dialog("Импорт остановлен") != null, "cooperative cancellation");
            onEdt(() -> dialog("Импорт остановлен").dispose());
            require(storage.getAllBooks().size() == 3, "Cancellation lost a completed file");
            require(storage.attempts == 1, "Cancellation started another file");

            Book book = storage.getAllBooks().get(0);
            // Some CI desktops have no window manager. Exercise native focus when the OS grants it.
            boolean[] checkFocus = {java.util.Arrays.asList(args).contains("--check-focus")};
            onEdt(() -> {
                var shelf = find(windows[0], LibraryPanel.class);
                checkFocus[0] |= windows[0].isFocused();
                if (checkFocus[0]) find(shelf, JTextField.class).requestFocusInWindow();
            });
            if (checkFocus[0]) {
                await(() -> find(find(windows[0], LibraryPanel.class), JTextField.class).isFocusOwner(), "focus search");
                onEdt(() -> {
                    var search = find(find(windows[0], LibraryPanel.class), JTextField.class);
                    search.setText(book.getTitle());
                    require(search.isFocusOwner(), "Typing in the shelf lost keyboard focus");
                });
            }
            onEdt(() -> windows[0].openBookInReader(book));
            await(() -> {
                var reader = find(windows[0], ReaderPanel.class);
                return reader.isShowing() && find(reader, JEditorPane.class).getText().contains("Smoke paragraph");
            }, "reader open");
            onEdt(() -> {
                for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                    windows[0].applyGlobalTheme(theme);
                    windows[0].validate();
                    require(find(windows[0], ReaderPanel.class).isShowing(), "Theme hid the reader");
                }
                var reader = find(windows[0], ReaderPanel.class);
                Object key = reader.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                        .get(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0));
                require(key != null && reader.getActionMap().get(key) != null, "Missing keyboard navigation");
                reader.getActionMap().get(key).actionPerformed(new ActionEvent(reader, 0, "desktop smoke"));
            });
            await(() -> book.getCurrentPageInChapter() == 1, "keyboard page turn");
            onEdt(() -> button(find(windows[0], ReaderPanel.class), "< Полка").doClick());
            await(() -> find(windows[0], LibraryPanel.class).isShowing(), "return to library");
            if (checkFocus[0]) {
                await(() -> windows[0].getFocusOwner() instanceof JButton focused
                        && (focused.getText().equals("Читать") || focused.getText().equals("Продолжить чтение"))
                        && SwingUtilities.isDescendingFrom(focused, find(windows[0], LibraryPanel.class)), "focus opened book");
            }
            Path relocated = Files.move(Path.of(book.getFilePath()), profile.resolve("relocated.txt")).toRealPath();
            onEdt(() -> windows[0].openBookInReader(book));
            await(() -> dialog("Укажите файл той же книги") != null, "offer file recovery");
            onEdt(() -> find(dialog("Укажите файл той же книги"), JFileChooser.class).cancelSelection());
            await(() -> dialog("Укажите файл той же книги") == null, "cancel file recovery");
            require(!Path.of(book.getFilePath()).equals(relocated), "Cancel changed the path");
            onEdt(() -> windows[0].openBookInReader(book));
            await(() -> dialog("Укажите файл той же книги") != null, "retry file recovery");
            onEdt(() -> {
                var chooser = find(dialog("Укажите файл той же книги"), JFileChooser.class);
                chooser.setSelectedFile(relocated.toFile());
                chooser.approveSelection();
            });
            await(() -> {
                var reader = find(windows[0], ReaderPanel.class);
                return reader.isShowing() && Path.of(book.getFilePath()).equals(relocated)
                        && find(reader, JEditorPane.class).getText().contains("Smoke paragraph")
                        && book.getCurrentPageInChapter() == 1;
            }, "resume reading from relocated file");
            onEdt(() -> {
                button(find(windows[0], ReaderPanel.class), "< Полка").doClick();
                button(windows[0], "Продолжить чтение").doClick();
            });
            var resumePanel = find(windows[0], ContinueReadingPanel.class);
            await(() -> resumePanel.isShowing() && button(resumePanel, "Продолжить") != null,
                    "show recent reading");
            onEdt(() -> button(resumePanel, "Продолжить").doClick());
            await(() -> {
                var reader = find(windows[0], ReaderPanel.class);
                return reader.isShowing() && find(reader, JEditorPane.class).getText().contains("Smoke paragraph")
                        && book.getCurrentPageInChapter() == 1;
            }, "continue reading at saved page");
            verifyBackupDialog(windows[0], profile);
            verifyCollectionsAndNotes(windows[0], storage, book);
            verifyFavoriteUpdates(windows[0]);
            onEdt(() -> windows[0].dispatchEvent(new WindowEvent(windows[0], WindowEvent.WINDOW_CLOSING)));
            await(() -> !windows[0].isDisplayable(), "window close and progress flush");
            var reopened = new LibraryStorageService();
            require(reopened.getAllBooks().stream().anyMatch(b -> b.getId().equals(book.getId())
                    && b.getCurrentPageInChapter() == 0 && Path.of(b.getFilePath()).equals(relocated)),
                    "Restart lost the quote's page or relocated path");

            System.out.println("Desktop smoke passed: " + System.getProperty("os.name") + " / " + UIManager.getLookAndFeel().getName());
        } finally {
            storage.complete.countDown();
            onEdt(() -> {
                for (Window window : Window.getWindows()) window.dispose();
            });
        }
    }

    private static void verifyCollectionsAndNotes(MainWindow window, LibraryStorageService storage, Book book)
            throws Exception {
        var collection = storage.createCollectionForBook("Проверка коллекции", book.getId());
        var quote = new Highlight(book.getId(), book.getTitle(), 0, "Chapter",
                "Smoke paragraph", "Особая заметка", null);
        quote.setTextRange(0, "Smoke paragraph".length());
        storage.addHighlight(quote);

        onEdt(() -> button(window, "Моя библиотека").doClick());
        onEdt(() -> {
            var library = find(window, LibraryPanel.class);
            var picker = find(library, CollectionPicker.class);
            require(picker.isShowing(), "Collection filter is hidden");
            picker.setSelectedIndex(1);
            require(collection.id().equals(picker.selectedId()), "Collection cannot be selected");
            button(window, "Цитаты и Статистика").doClick();
        });
        var notes = find(window, StatsAndNotesPanel.class);
        onEdt(() -> {
            find(notes, CollectionPicker.class).setSelectedIndex(1);
            var search = find(notes, JTextField.class);
            search.setText("несуществующий запрос");
            search.postActionEvent();
            require(button(notes, "Открыть") == null, "An unrelated quote matched the search");
            search.setText("ОСОБАЯ");
            search.postActionEvent();
            button(notes, "Открыть").doClick();
        });
        await(() -> find(window, ReaderPanel.class).isShowing(), "open a quote from search results");
        var reader = find(window, ReaderPanel.class);
        await(() -> book.getCurrentPageInChapter() == 0
                && find(reader, JEditorPane.class).getDocument().getLength() > 1000,
                "load the book from a quote");
    }

    private static void verifyFavoriteUpdates(MainWindow owner) throws Exception {
        JDialog[] catalog = new JDialog[1];
        MangaPanel[] manga = new MangaPanel[1];
        RanobePanel[] ranobe = new RanobePanel[1];
        try {
            onEdt(() -> {
                var mangaSource = new MangaService() {
                    @Override public void loadMangaState(Map<String, MangaItem> favorites, Map<String, MangaItem> history,
                                                         Map<String, String> progress, Map<String, String> prefs) {
                        favorites.put("manga", new MangaItem("manga", "Manga smoke", "", "", "", "MangaDex", "", ""));
                        ChapterProgress.remember("manga", "first", "1", progress, prefs);
                    }

                    @Override public List<MangaChapter> fetchChapters(MangaItem item) {
                        require(!SwingUtilities.isEventDispatchThread(), "Manga request on the UI thread");
                        return List.of(new MangaChapter("first", "1", "", "ru", "MangaDex"),
                                new MangaChapter("second", "2", "", "en", "MangaDex"),
                                new MangaChapter("third", "3", "", "ru", "MangaDex"));
                    }
                };
                var ranobeSource = new RanobeService() {
                    @Override public <T extends com.luminaread.model.ranobe.RanobeItem> void loadRanobeState(
                            Map<String, T> favorites, Map<String, T> history, Map<String, String> progress,
                            Map<String, String> prefs, RanobeItemFactory<T> factory) {
                        favorites.put("ranobe", factory.create("ranobe", "Ranobe smoke", "", "", "",
                                "", "", "", List.of(), List.of()));
                    }

                    @Override public List<RanobeChapter> fetchChapters(String id) {
                        require(!SwingUtilities.isEventDispatchThread(), "Ranobe request on the UI thread");
                        return List.of(new RanobeChapter("first", "1", "1", "", "", ""));
                    }
                };
                manga[0] = new MangaPanel(null, mangaSource, false);
                ranobe[0] = new RanobePanel(null, ranobeSource, false, url -> null);

                catalog[0] = new JDialog(owner);
                catalog[0].setContentPane(manga[0]);
                catalog[0].setSize(950, 580);
                catalog[0].setLocationRelativeTo(owner);
                catalog[0].setVisible(true);
                verifyAndSelectFavorites(manga[0]);
                find(find(manga[0], FavoriteUpdates.class), JComboBox.class).setSelectedIndex(1);
                button(manga[0], "Проверить обновления").doClick();
            });
            verifyUpdateReport("Обновления в избранном · Английский", "Manga smoke", "Новых глав: 1 · гл. 2");

            onEdt(() -> {
                catalog[0].setContentPane(ranobe[0]);
                catalog[0].validate();
                verifyAndSelectFavorites(ranobe[0]);
                button(ranobe[0], "Проверить обновления").doClick();
            });
            verifyUpdateReport("Обновления в избранном", "Ranobe smoke", "Чтение ещё не начато · т. 1, гл. 1");
        } finally {
            onEdt(() -> {
                if (manga[0] != null) manga[0].disposeResources();
                if (ranobe[0] != null) ranobe[0].disposeResources();
                if (catalog[0] != null) catalog[0].dispose();
            });
        }
    }

    private static void verifyAndSelectFavorites(Container panel) {
        JButton check = button(panel, "Проверить обновления");
        require(!check.isShowing(), "Update check is visible outside favorites");
        find(panel, JComboBox.class).setSelectedIndex(1);
        require(check.isShowing() && check.isEnabled() && check.isFocusable(), "Update check is unavailable in favorites");
    }

    private static void verifyUpdateReport(String title, String name, String result) throws Exception {
        await(() -> dialog(title) != null, "show favorite updates");
        onEdt(() -> {
            JDialog report = dialog(title);
            String text = find(report, JTextArea.class).getText();
            require(text.contains(name) && text.contains(result), "Incorrect update result: " + text);
            report.dispose();
        });
    }

    private static void verifyBackupDialog(MainWindow window, Path profile) throws Exception {
        onEdt(() -> {
            button(find(window, ReaderPanel.class), "< Полка").doClick();
            button(window, "Настройки и Загрузки").doClick();
        });
        var section = find(window, BackupSection.class);
        Path archive = profile.resolve("desktop-check.zip");
        SwingUtilities.invokeLater(() -> button(section, "Создать копию").doClick());
        await(() -> dialog("Куда сохранить резервную копию") != null, "choose a backup destination");
        onEdt(() -> approveFile("Куда сохранить резервную копию", archive));
        await(() -> Files.isRegularFile(archive) && button(section, "Восстановить из архива").isEnabled(),
                "save a backup");
        SwingUtilities.invokeLater(() -> button(section, "Восстановить из архива").doClick());
        await(() -> dialog("Выберите резервную копию LuminaRead") != null, "choose a backup to restore");
        onEdt(() -> approveFile("Выберите резервную копию LuminaRead", archive));
        await(() -> dialog("Восстановление библиотеки") != null, "preview restoration");
        onEdt(() -> button(dialog("Восстановление библиотеки"), "Отмена").doClick());
        await(() -> dialog("Восстановление библиотеки") == null, "cancel restoration");
        require(!Files.exists(profile.resolve(".luminaread/library-restore.bin")), "Cancel staged a restore");
    }

    private static void approveFile(String title, Path file) {
        var chooser = find(dialog(title), JFileChooser.class);
        chooser.setSelectedFile(file.toFile());
        chooser.approveSelection();
    }

    private static Path book(Path dir, String name) throws Exception {
        return Files.writeString(dir.resolve(name), "Название: " + "Длинное название книги ".repeat(30) + "\n\n"
                + "Smoke paragraph with words and punctuation. ".repeat(500));
    }

    private static void await(BooleanSupplier condition, String step) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            boolean[] complete = new boolean[1];
            onEdt(() -> complete[0] = condition.getAsBoolean());
            if (complete[0]) return;
            Thread.sleep(40);
        }
        throw new IllegalStateException("Timed out: " + step);
    }

    private static void onEdt(Runnable action) throws Exception { SwingUtilities.invokeAndWait(action); }

    private static JDialog dialog(String title) {
        for (Window window : Window.getWindows()) {
            if (window instanceof JDialog dialog && dialog.isShowing() && dialog.getTitle().equals(title)) return dialog;
        }
        return null;
    }

    private static JButton button(Container root, String text) {
        for (Component c : root.getComponents()) {
            if (c instanceof JButton b && text.equals(b.getText())) return b;
            if (c instanceof Container child) {
                JButton nested = button(child, text);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static <T> T find(Container root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        for (Component c : root.getComponents()) {
            if (c instanceof Container child) {
                T nested = find(child, type);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class PausableLibrary extends LibraryStorageService {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch complete = new CountDownLatch(1);
        volatile boolean pause;
        volatile int attempts;

        @Override public Book importBookFile(File file, boolean copy) throws Exception {
            if (pause) {
                attempts++;
                entered.countDown();
                require(complete.await(10, TimeUnit.SECONDS), "Import gate timed out");
            }
            return super.importBookFile(file, copy);
        }
    }
}
