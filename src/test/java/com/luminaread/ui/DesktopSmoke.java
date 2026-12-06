package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.model.Highlight;
import com.luminaread.model.ReaderSettings;
import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.manga.MangaItem;
import com.luminaread.model.ranobe.RanobeItemFactory;
import com.luminaread.service.ITtsService;
import com.luminaread.service.LibraryBackup;
import com.luminaread.service.LibraryStorageService;
import com.luminaread.service.MangaService;
import com.luminaread.service.OnlineCatalogService;
import com.luminaread.service.RanobeService;
import com.luminaread.service.TtsService;
import com.luminaread.service.offline.ChapterStore;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;

import javax.imageio.ImageIO;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JEditorPane;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPopupMenu;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.table.JTableHeader;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeListener;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Visible-frame smoke scenario, run separately from the headless unit suite with an isolated profile. */
public final class DesktopSmoke {
    private static final Color PDF_MATCH_TINT = new Color(255, 219, 159);
    private static final Color PDF_SELECTION_TINT = new Color(168, 203, 255);
    private static final Color PDF_NOTE_TINT = new Color(202, 248, 219);
    private static final Color PDF_MATCH_ON_NOTE_TINT = new Color(225, 215, 139);
    private static final String PDF_QUOTE = "A note near the bottom";
    private static final String PDF_NOTE = "Отметка на второй странице";
    private static final String OCR_NOTE = "Заметка с распознанного скана";
    private static final String PDF_NOTE_COLOR = "#86EFAC";
    private static final String FIRST_OCR_MARKER = "FROSTED HORIZON";
    private static final String SECOND_OCR_MARKER = "SILVER MEADOW";

    private DesktopSmoke() {}

    public static void main(String[] args) throws Exception {
        if (GraphicsEnvironment.isHeadless()) throw new AssertionError("Desktop display required");
        Path profile = Path.of(System.getProperty("user.home"));
        var flags = List.of(args);
        boolean saveOffline = flags.contains("--offline-save");
        boolean resumeOffline = flags.contains("--offline-resume");
        require(Files.isDirectory(profile) && (resumeOffline || !Files.exists(profile.resolve(".luminaread"))),
                "Use an empty profile");
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        ModernUiFactory.installGlobalUiFonts();

        if (saveOffline || resumeOffline) {
            boolean scrollOffline = flags.contains("--offline-scroll");
            verifyOfflineChapters(null, profile, resumeOffline ? OfflineRun.RESUME : OfflineRun.SAVE, scrollOffline);
            System.out.println(resumeOffline ? "Offline restart smoke passed" : "Offline positions saved");
            return;
        }

        var storage = new PausableLibrary();
        storage.getSettings().setReadingMode(ReaderSettings.ReadingMode.PAGED);
        Path first = book(profile, "one.txt");
        Path second = book(profile, "two.txt");
        Path third = book(profile, "three.txt");
        MainWindow[] windows = new MainWindow[1];
        var voice = new SpeechProbe();
        try {
            onEdt(() -> {
                windows[0] = new MainWindow(storage, new OnlineCatalogService(), voice, text -> "");
                windows[0].setSize(1040, 720);
                windows[0].setVisible(true);
                verifyShelfThemes(windows[0]);
                verifySettingsThemes(windows[0]);
                verifyWorkspaceThemes(windows[0]);
                verifyEmptyCatalogSearch(windows[0]);
            });
            verifyMotionSetting(windows[0]);
            verifyNeonCoastSelection(windows[0]);
            if (java.util.Arrays.asList(args).contains("--check-focus")) {
                onEdt(() -> {
                    windows[0].toFront();
                    windows[0].requestFocus();
                });
                await(windows[0]::isFocused, "focus the main window");
                verifySidebarFocus(windows[0]);
            }
            onEdt(() -> find(windows[0], LibraryPanel.class).importFiles(new File[]{first.toFile(), second.toFile()}));
            await(() -> storage.getAllBooks().size() == 2 && dialog("Импорт книг") == null, "bulk import");
            storage.pause = true;
            onEdt(() -> find(windows[0], LibraryPanel.class).importFiles(new File[]{third.toFile(), first.toFile()}));
            require(storage.entered.await(10, TimeUnit.SECONDS), "first file did not start");
            onEdt(() -> {
                var sheet = dialog("Импорт книг");
                var stop = button(sheet, "Остановить импорт");
                var dark = ThemePalette.byId("AMOLED_DARK");
                windows[0].applyGlobalTheme(dark);
                require(sheet.getContentPane().getBackground().equals(dark.getSurface()),
                        "Open import dialog kept the old palette");
                require(button(sheet, "Остановить импорт") == stop, "Changing theme replaced the import control");
                windows[0].applyGlobalTheme(ThemePalette.byId(null));
                stop.doClick();
            });
            storage.complete.countDown();
            await(() -> dialog("Импорт остановлен") != null, "cooperative cancellation");
            onEdt(() -> dialog("Импорт остановлен").dispose());
            require(storage.getAllBooks().size() == 3, "Cancellation lost a completed file");
            require(storage.attempts == 1, "Cancellation started another file");
            storage.pause = false;

            Book book = storage.getAllBooks().get(0);
            // Some CI desktops have no window manager. Exercise native focus when the OS grants it.
            boolean[] checkFocus = {false};
            onEdt(() -> {
                checkFocus[0] = windows[0].isFocused();
                if (checkFocus[0]) find(find(windows[0], LibraryPanel.class), JTextField.class).requestFocusInWindow();
            });
            if (checkFocus[0]) {
                await(() -> find(find(windows[0], LibraryPanel.class), JTextField.class).isFocusOwner(), "focus search");
            }
            onEdt(() -> {
                var shelf = find(windows[0], LibraryPanel.class);
                var search = find(shelf, JTextField.class);
                search.setText(book.getTitle());
                if (checkFocus[0]) require(search.isFocusOwner(), "Typing in the shelf lost keyboard focus");
                windows[0].validate();
                button(shelf, "Читать").doClick(0);
            });
            await(() -> {
                var reader = find(windows[0], ReaderPanel.class);
                return reader.isShowing() && find(reader, JEditorPane.class).getText().contains("Smoke paragraph");
            }, "reader open");
            verifySpeech(find(windows[0], ReaderPanel.class), voice, "Smoke paragraph");
            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                verifyTypographyPopup(windows[0], theme);
            }
            onEdt(() -> {
                for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                    windows[0].applyGlobalTheme(theme);
                    windows[0].validate();
                    var reader = find(windows[0], ReaderPanel.class);
                    require(reader.isShowing(), "Theme hid the reader");
                    verifyReadableText(reader, theme.getBackground(), theme);
                }
                pressReaderKey(find(windows[0], ReaderPanel.class), KeyEvent.VK_RIGHT);
            });
            await(() -> book.getCurrentPageInChapter() == 1, "keyboard page turn");
            onEdt(() -> button(find(windows[0], ReaderPanel.class), "< Полка").doClick());
            await(() -> find(windows[0], LibraryPanel.class).isShowing(), "return to library");
            onEdt(() -> checkFocus[0] &= windows[0].isFocused());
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
            Path archive = profile.resolve("desktop-check.zip");
            verifyBackupDialog(windows[0], storage, archive);
            String mergedBookId = verifyMergeDialog(windows[0], storage, profile);
            verifyCollectionsAndNotes(windows[0], storage, book);
            verifyFavoriteUpdates(windows[0]);
            verifyOfflineChapters(windows[0], profile, OfflineRun.OPEN, false);
            String textPdfId = verifyTextPdf(windows[0], storage, profile, List.of(args).contains("--check-clipboard"),
                    voice);
            String ocrId = List.of(args).contains("--check-ocr") ? verifyOcrPdf(windows[0], storage, profile) : null;
            String pdfId = verifyPdfViewer(windows[0], storage, profile);
            onEdt(() -> windows[0].dispatchEvent(new WindowEvent(windows[0], WindowEvent.WINDOW_CLOSING)));
            await(() -> !windows[0].isDisplayable(), "window close and progress flush");
            var reopened = new LibraryStorageService();
            require(reopened.getAllBooks().stream().anyMatch(b -> b.getId().equals(book.getId())
                    && b.getCurrentPageInChapter() == 0 && Path.of(b.getFilePath()).equals(relocated)),
                    "Restart lost the quote's page or relocated path");
            Book mergedBook = reopened.findBook(mergedBookId);
            require(mergedBook != null && Files.isRegularFile(Path.of(mergedBook.getFilePath())),
                    "Restart lost the merged book or its file");
            verifyRestoredPdfNote(reopened, textPdfId);
            verifyRestoredPdf(reopened, pdfId);
            if (ocrId != null) verifyRestoredOcr(reopened, ocrId);
            verifyFailedBackupRecovery(reopened, profile, archive, pdfId);

            System.out.println("Desktop smoke passed: " + System.getProperty("os.name") + " / " + UIManager.getLookAndFeel().getName());
        } finally {
            storage.complete.countDown();
            onEdt(() -> {
                for (Window window : Window.getWindows()) window.dispose();
            });
        }
    }

    private static String verifyTextPdf(MainWindow window, LibraryStorageService storage, Path profile,
                                        boolean checkClipboard, SpeechProbe voice) throws Exception {
        Path pdf = profile.resolve("Selectable text.pdf");
        String marker = "Selectable PDF text";
        try (var document = new PDDocument()) {
            for (int index = 0; index < 2; index++) {
                var page = new PDPage(new PDRectangle(360, 540));
                document.addPage(page);
                try (var stream = new PDPageContentStream(document, page)) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 16);
                    stream.newLineAtOffset(30, 490);
                    stream.showText(marker);
                    if (index == 1) {
                        stream.newLineAtOffset(0, -390);
                        stream.showText(PDF_QUOTE);
                    }
                    stream.endText();
                }
            }
            document.save(pdf.toFile());
        }
        var reader = find(window, ReaderPanel.class);
        var editor = find(reader, JEditorPane.class);
        onEdt(() -> {
            window.switchView("LIBRARY");
            window.importBookFromSystem(pdf.toFile());
        });
        await(() -> editor.isShowing() && editor.getText().contains(marker), "open a selectable PDF as text");
        onEdt(() -> button(reader, "Страницы PDF").doClick());
        await(() -> pdfPageShows(reader, "1 / 2", Color.WHITE), "show original PDF layout");
        onEdt(() -> pressReaderKey(reader, KeyEvent.VK_RIGHT));
        await(() -> pdfPageShows(reader, "2 / 2", Color.WHITE), "read the second physical PDF page");
        onEdt(() -> button(reader, "Текст PDF").doClick());
        await(editor::isShowing, "return to PDF text");
        onEdt(() -> button(reader, "Страницы PDF").doClick());
        await(() -> pdfPageShows(reader, "2 / 2", Color.WHITE), "keep the physical page after switching modes");
        verifyPdfZen(reader);
        verifySpeech(reader, voice, PDF_QUOTE);
        verifyPhysicalPdfText(reader, marker, checkClipboard);

        Book book = storage.getAllBooks().stream().filter(entry -> entry.getTitle().equals("Selectable text"))
                .findFirst().orElseThrow();
        var viewer = find(reader, PdfViewer.class);
        var sheet = find(viewer, JLabel.class, "Страница PDF");
        onEdt(() -> dragPdfText(sheet, .81, .06, .7));
        await(() -> pdfTextTint(sheet, PDF_SELECTION_TINT, .06, .78, .72, .84),
                "select the quote on physical PDF page two");
        savePdfNote(reader, PDF_NOTE);
        await(() -> hasSavedPdfNote(storage, book.getId(), PDF_QUOTE, PDF_NOTE), "save the physical PDF note");
        onEdt(() -> submitPdfPage(viewer, "1"));
        await(() -> pdfPageShows(reader, "1 / 2", Color.WHITE)
                        && !pdfTextTint(sheet, PDF_NOTE_TINT, .06, .78, .72, .84),
                "leave the PDF note on its original page before restart");
        onEdt(() -> {
            storage.getSettings().setReadingMode(ReaderSettings.ReadingMode.SCROLL);
            button(reader, "Текст PDF").doClick(0);
            button(reader, "< Полка").doClick(0);
            storage.getSettings().setReadingMode(ReaderSettings.ReadingMode.PAGED);
        });
        storage.flushProgress();
        require(!new LibraryStorageService().findBook(book.getId()).isPdfPageView(),
                "Leaving the reader before the text viewport was ready lost the selected PDF mode");
        return book.getId();
    }

    private static void savePdfNote(ReaderPanel reader, String comment) throws Exception {
        String title = "Сохранение цитаты и заметки";
        onEdt(() -> require(availableButton(reader, "+ Цитата"), "The PDF quote action is unavailable after selection"));
        SwingUtilities.invokeLater(() -> button(reader, "+ Цитата").doClick(0));
        await(() -> dialog(title) != null, "open the quote and note dialog from the selected PDF text");
        onEdt(() -> {
            var noteDialog = dialog(title);
            selectItem(find(noteDialog, JComboBox.class), "Мятно-зеленый (" + PDF_NOTE_COLOR + ")");
            find(noteDialog, JTextField.class).setText(comment);
            noteDialog.getRootPane().getDefaultButton().doClick(0);
        });
        await(() -> dialog(title) == null, "confirm the PDF quote and note dialog");
    }

    private static boolean hasSavedPdfNote(LibraryStorageService storage, String bookId, String quote, String comment) {
        return storage.getHighlights(bookId).stream().anyMatch(note -> quote.equals(note.getSelectedText())
                && comment.equals(note.getNote()) && PDF_NOTE_COLOR.equals(note.getColorHex()));
    }

    private static void verifyRestoredPdfNote(LibraryStorageService storage, String bookId) throws Exception {
        var book = storage.findBook(bookId);
        require(book != null && !book.isPdfPageView() && book.getPdfPage() == 0,
                "Restart did not retain the PDF in text mode at the first page");
        require(hasSavedPdfNote(storage, bookId, PDF_QUOTE, PDF_NOTE), "Restart lost the PDF quote, comment or color");
        MainWindow[] windows = new MainWindow[1];
        onEdt(() -> {
            windows[0] = new MainWindow(storage, new OnlineCatalogService(), new TtsService(), text -> "");
            windows[0].setSize(1040, 720);
            windows[0].setVisible(true);
            windows[0].openBookInReader(book);
        });
        var reader = find(windows[0], ReaderPanel.class);
        var viewer = find(reader, PdfViewer.class);
        var sheet = find(viewer, JLabel.class, "Страница PDF");
        var zoom = find(viewer, JComboBox.class, "Масштаб PDF");
        await(() -> availableButton(reader, "Страницы PDF"), "reopen the PDF in the saved text mode");
        onEdt(() -> button(reader, "Страницы PDF").doClick(0));
        await(() -> pdfPageShows(reader, "1 / 2", Color.WHITE), "show the first physical page before opening the note");
        int[] fittedWidth = new int[1];
        onEdt(() -> {
            fittedWidth[0] = sheet.getIcon().getIconWidth();
            selectItem(zoom, "200%");
        });
        await(() -> pdfPageShows(reader, "1 / 2", Color.WHITE) && sheet.getIcon().getIconWidth() > fittedWidth[0],
                "set PDF magnification before jumping to the note");
        onEdt(() -> {
            button(reader, "< Полка").doClick(0);
            button(windows[0], "Цитаты и статистика").doClick(0);
        });
        var notes = find(windows[0], StatsAndNotesPanel.class);
        onEdt(() -> {
            var search = find(notes, JTextField.class);
            search.setText(PDF_NOTE.toUpperCase(Locale.ROOT));
            search.postActionEvent();
            var open = find(notes, JButton.class, "Открыть заметку из книги «" + book.getTitle() + "» (Страница PDF 2)");
            require(open != null && open.isShowing(), "Searching for the comment did not find the PDF quote");
            open.doClick(0);
        });
        await(() -> pdfPageShows(reader, "2 / 2", Color.WHITE) && "200%".equals(String.valueOf(zoom.getSelectedItem()))
                        && sheet.getIcon().getIconWidth() > fittedWidth[0]
                        && pdfTextTint(sheet, PDF_NOTE_TINT, .06, .78, .72, .84),
                "reveal the saved quote color within the viewport at 200% on PDF page two");
        onEdt(() -> windows[0].dispatchEvent(new WindowEvent(windows[0], WindowEvent.WINDOW_CLOSING)));
        await(() -> !windows[0].isDisplayable(), "close the reopened PDF notes window");
    }

    private static void verifyPhysicalPdfText(ReaderPanel reader, String marker, boolean checkClipboard)
            throws Exception {
        var viewer = find(reader, PdfViewer.class);
        var sheet = find(viewer, JLabel.class, "Страница PDF");
        var field = openPdfSearch(viewer, marker.toUpperCase(Locale.ROOT));
        await(() -> pdfFindStatus(viewer, "2 / 2") && pdfTextTint(sheet, PDF_MATCH_TINT, .06, .06, .65, .12),
                "find and highlight the matching phrase on physical PDF page two");
        var next = find(viewer, JButton.class, "Следующее совпадение в PDF");
        onEdt(() -> next.doClick(0));
        await(() -> pdfFindStatus(viewer, "1 / 2") && pdfPageShows(reader, "1 / 2", Color.WHITE)
                        && pdfTextTint(sheet, PDF_MATCH_TINT, .06, .06, .65, .12),
                "wrap to the first match and highlight its location on physical PDF page one");
        onEdt(() -> field.setText("   "));
        await(() -> pdfFindStatus(viewer, "") && !pdfTextTint(sheet, PDF_MATCH_TINT, .06, .06, .65, .12),
                "clear the PDF search status and highlight when the input is blank");
        var close = find(viewer, JButton.class, "Закрыть поиск по тексту PDF");
        onEdt(() -> {
            close.doClick(0);
            dragPdfText(sheet, .087);
        });
        await(() -> pdfTextTint(sheet, PDF_SELECTION_TINT, .06, .06, .65, .12),
                "highlight text selected by dragging on a physical PDF page");
        verifyPdfCopyShortcut(sheet, marker, checkClipboard);

        var continuous = find(viewer, JCheckBox.class, "Вертикальная прокрутка");
        onEdt(() -> continuous.doClick(0));
        openPdfSearch(viewer, marker);
        await(() -> continuous.isSelected() && pdfFindStatus(viewer, "1 / 2"), "find text in the PDF page strip");
        onEdt(() -> next.doClick(0));
        await(() -> pdfFindStatus(viewer, "2 / 2") && pdfPageNumberShows(viewer, "2 / 2"),
                "reveal the next match in the PDF page strip");
        onEdt(() -> {
            close.doClick(0);
            continuous.doClick(0);
        });
        await(() -> pdfPageShows(reader, "2 / 2", Color.WHITE), "keep the PDF match page when leaving the strip");
    }

    private static String verifyOcrPdf(MainWindow window, LibraryStorageService storage, Path profile)
            throws Exception {
        Path pdf = profile.resolve("Offline recognition.pdf");
        try (var document = new PDDocument()) {
            for (String marker : List.of(FIRST_OCR_MARKER, SECOND_OCR_MARKER)) {
                var pixels = new BufferedImage(1200, 500, BufferedImage.TYPE_INT_RGB);
                var graphics = pixels.createGraphics();
                try {
                    graphics.setColor(Color.WHITE);
                    graphics.fillRect(0, 0, pixels.getWidth(), pixels.getHeight());
                    graphics.setColor(Color.BLACK);
                    graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 94));
                    graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    graphics.drawString(marker, 70, 260);
                } finally {
                    graphics.dispose();
                }
                var page = new PDPage(new PDRectangle(360, 150));
                document.addPage(page);
                try (var stream = new PDPageContentStream(document, page)) {
                    stream.drawImage(LosslessFactory.createFromImage(document, pixels), 0, 0, 360, 150);
                }
            }
            document.save(pdf.toFile());
        }

        var reader = find(window, ReaderPanel.class);
        var viewer = find(reader, PdfViewer.class);
        var sheet = find(viewer, JLabel.class, "Страница PDF");
        onEdt(() -> window.importBookFromSystem(pdf.toFile()));
        await(() -> sheet.isShowing() && sheet.getIcon() != null && pdfPageNumberShows(viewer, "1 / 2"),
                "display the PDF with raster text");
        openPdfSearch(viewer, FIRST_OCR_MARKER);
        await(() -> pdfFindStatus(viewer, "Совпадений нет") && availableButton(viewer, "Распознать скан"),
                "confirm that the scanned PDF has no embedded match");
        onEdt(() -> {
            dragPdfText(sheet, .46);
            require(pdfFindStatus(viewer, "Распознаю страницу 1 / 2…"), "Selecting text did not start OCR on page one");
        });
        await(() -> ocrMatch(viewer, sheet, "1 / 2", PDF_MATCH_TINT),
                "recognize the first scanned page when selecting its text");
        onEdt(() -> {
            find(viewer, JButton.class, "Закрыть поиск по тексту PDF").doClick(0);
            dragPdfText(sheet, .46, .04, .96);
        });
        await(() -> pdfTextTint(sheet, PDF_SELECTION_TINT, .04, .3, .92, .58), "select the recognized text on scanned PDF page one");
        var book = storage.getAllBooks().stream().filter(entry -> "Offline recognition".equals(entry.getTitle()))
                .findFirst().orElseThrow();
        savePdfNote(reader, OCR_NOTE);
        await(() -> hasSavedPdfNote(storage, book.getId(), FIRST_OCR_MARKER, OCR_NOTE), "save the scanned PDF note");
        onEdt(() -> button(reader, "< Полка").doClick(0));
        await(() -> find(window, LibraryPanel.class).isShowing(), "return to the library after OCR");
        return book.getId();
    }

    private static void verifyRestoredOcr(LibraryStorageService storage, String bookId) throws Exception {
        var book = storage.findBook(bookId);
        require(book != null, "Restart lost the scanned PDF");
        require(hasSavedPdfNote(storage, bookId, FIRST_OCR_MARKER, OCR_NOTE), "Restart lost the scanned PDF note");
        MainWindow[] windows = new MainWindow[1];
        try {
            onEdt(() -> {
                windows[0] = new MainWindow(storage, new OnlineCatalogService(), new TtsService(), text -> "");
                windows[0].setSize(1040, 720);
                windows[0].setVisible(true);
                windows[0].openBookInReader(book);
            });
            var viewer = find(windows[0], PdfViewer.class);
            var sheet = find(viewer, JLabel.class, "Страница PDF");
            await(() -> sheet.isShowing() && sheet.getIcon() != null && pdfPageNumberShows(viewer, "1 / 2"),
                    "reopen the scanned PDF from the saved library");
            var status = find(viewer, JLabel.class, "Состояние поиска в PDF");
            boolean[] startedOcr = {false};
            PropertyChangeListener watchOcr = event -> {
                if (event.getNewValue() instanceof String text && text.startsWith("Распознаю страницу")) {
                    startedOcr[0] = true;
                }
            };
            onEdt(() -> status.addPropertyChangeListener("text", watchOcr));
            var query = openPdfSearch(viewer, FIRST_OCR_MARKER);
            await(() -> ocrMatch(viewer, sheet, "1 / 2", PDF_MATCH_ON_NOTE_TINT),
                    "highlight the saved OCR match over its note after restart");
            onEdt(() -> {
                status.removePropertyChangeListener("text", watchOcr);
                require(!startedOcr[0], "Searching after restart started OCR again");
                query.setText(SECOND_OCR_MARKER);
                query.postActionEvent();
            });
            await(() -> pdfFindStatus(viewer, "Совпадений нет") && availableButton(viewer, "Продолжить распознавание"),
                    "leave the unrecognized second page out of search results");
            onEdt(() -> {
                button(viewer, "Продолжить распознавание").doClick(0);
                require(pdfFindStatus(viewer, "Распознаю страницу 2 / 2…"), "OCR did not resume on page two");
            });
            await(() -> ocrMatch(viewer, sheet, "2 / 2", PDF_MATCH_TINT),
                    "recognize and highlight the remaining scanned page");
            var reader = find(windows[0], ReaderPanel.class);
            onEdt(() -> button(reader, "< Полка").doClick(0));
            await(() -> find(windows[0], LibraryPanel.class).isShowing(), "leave the scanned PDF before clearing OCR");
            onEdt(() -> button(windows[0], "Настройки и загрузки").doClick(0));
            var settings = find(windows[0], SettingsPanel.class);
            var clearCache = find(settings, JButton.class, "Очистить кэш OCR");
            require(clearCache != null, "Missing accessible OCR cache action");
            await(() -> clearCache.isShowing() && clearCache.isEnabled(), "offer OCR cache clearing in settings");
            onEdt(() -> clearCache.doClick(0));
            await(() -> find(settings, JLabel.class, "Кэш OCR очищен.") != null,
                    "confirm that the OCR cache was cleared");
            onEdt(() -> windows[0].openBookInReader(book));
            await(() -> sheet.isShowing() && sheet.getIcon() != null, "reopen the PDF after clearing OCR");
            openPdfSearch(viewer, FIRST_OCR_MARKER);
            await(() -> pdfFindStatus(viewer, "Совпадений нет") && availableButton(viewer, "Распознать скан"),
                    "remove the cached OCR search result and allow recognition again");
            onEdt(() -> submitPdfPage(viewer, "1"));
            await(() -> pdfPageNumberShows(viewer, "1 / 2")
                            && pdfTextTint(sheet, PDF_NOTE_TINT, .04, .3, .92, .58),
                    "keep the scanned PDF note visible after clearing OCR cache");
            onEdt(() -> windows[0].dispatchEvent(new WindowEvent(windows[0], WindowEvent.WINDOW_CLOSING)));
            await(() -> !windows[0].isDisplayable(), "close the reopened OCR window");
        } finally {
            onEdt(() -> {
                if (windows[0] != null) windows[0].dispose();
            });
        }
    }

    private static boolean ocrMatch(PdfViewer viewer, JLabel sheet, String page, Color tint) {
        return pdfFindStatus(viewer, "1 / 1") && pdfPageNumberShows(viewer, page)
                && pdfTextTint(sheet, tint, .04, .3, .92, .58);
    }

    private static JTextField openPdfSearch(PdfViewer viewer, String query) throws Exception {
        onEdt(() -> {
            require(availableButton(viewer, "Найти в PDF"), "Missing physical PDF search action");
            button(viewer, "Найти в PDF").doClick(0);
        });
        var field = find(viewer, JTextField.class, "Поиск по тексту PDF");
        require(field != null, "Missing accessible PDF search input");
        await(field::isShowing, "show the PDF search input");
        onEdt(() -> {
            field.setText(query);
            field.postActionEvent();
        });
        return field;
    }

    private static boolean pdfFindStatus(PdfViewer viewer, String status) {
        var label = find(viewer, JLabel.class, "Состояние поиска в PDF");
        return label != null && label.isShowing() && status.equals(label.getText());
    }

    private static boolean pdfTextTint(JLabel sheet, Color tint, double left, double top, double right, double bottom) {
        var icon = sheet.getIcon();
        if (!sheet.isShowing() || icon == null) return false;
        int width = icon.getIconWidth();
        int height = icon.getIconHeight();
        var bounds = new Rectangle((sheet.getWidth() - width) / 2 + (int) (left * width),
                (sheet.getHeight() - height) / 2 + (int) (top * height),
                (int) ((right - left) * width), (int) ((bottom - top) * height));
        bounds = bounds.intersection(sheet.getVisibleRect());
        if (bounds.isEmpty()) return false;
        var sample = new BufferedImage(bounds.width, bounds.height, BufferedImage.TYPE_INT_RGB);
        var graphics = sample.createGraphics();
        try {
            graphics.translate(-bounds.x, -bounds.y);
            sheet.printAll(graphics);
        } finally {
            graphics.dispose();
        }
        for (int row = 0; row < bounds.height; row++) {
            for (int column = 0; column < bounds.width; column++) {
                var actual = new Color(sample.getRGB(column, row));
                if (Math.abs(actual.getRed() - tint.getRed()) < 4
                        && Math.abs(actual.getGreen() - tint.getGreen()) < 4
                        && Math.abs(actual.getBlue() - tint.getBlue()) < 4) return true;
            }
        }
        return false;
    }

    private static void dragPdfText(JLabel sheet, double heightFraction) {
        dragPdfText(sheet, heightFraction, .07, .5);
    }

    private static void dragPdfText(JLabel sheet, double heightFraction, double left, double right) {
        var icon = sheet.getIcon();
        int width = icon.getIconWidth();
        int height = icon.getIconHeight();
        int x = (sheet.getWidth() - width) / 2;
        int y = (sheet.getHeight() - height) / 2 + (int) (heightFraction * height);
        int start = x + (int) (left * width);
        int end = x + (int) (right * width);
        long now = System.currentTimeMillis();
        sheet.dispatchEvent(new MouseEvent(sheet, MouseEvent.MOUSE_PRESSED, now, InputEvent.BUTTON1_DOWN_MASK,
                start, y, 1, false, MouseEvent.BUTTON1));
        sheet.dispatchEvent(new MouseEvent(sheet, MouseEvent.MOUSE_DRAGGED, now, InputEvent.BUTTON1_DOWN_MASK,
                end, y, 0, false, MouseEvent.NOBUTTON));
        sheet.dispatchEvent(new MouseEvent(sheet, MouseEvent.MOUSE_RELEASED, now, 0,
                end, y, 1, false, MouseEvent.BUTTON1));
    }

    private static void verifyPdfCopyShortcut(JLabel sheet, String expected, boolean checkClipboard) throws Exception {
        var toolkit = Toolkit.getDefaultToolkit();
        var shortcut = KeyStroke.getKeyStroke(KeyEvent.VK_C, toolkit.getMenuShortcutKeyMaskEx());
        onEdt(() -> {
            Object key = sheet.getInputMap().get(shortcut);
            require(key != null && sheet.getActionMap().get(key) != null, "Missing PDF copy shortcut");
        });
        if (!checkClipboard) return;
        var clipboard = toolkit.getSystemClipboard();
        var previous = clipboard.getContents(null);
        try {
            onEdt(() -> {
                Object key = sheet.getInputMap().get(shortcut);
                sheet.getActionMap().get(key).actionPerformed(new ActionEvent(sheet, 0, "desktop smoke"));
            });
            require(expected.equals(clipboard.getData(DataFlavor.stringFlavor)), "The copied PDF text differs");
        } finally {
            clipboard.setContents(previous == null ? new StringSelection("") : previous, null);
        }
    }

    private static String verifyPdfViewer(MainWindow window, LibraryStorageService storage, Path profile)
            throws Exception {
        Path pdf = profile.resolve("Скан с пробелами.pdf");
        try (var document = new PDDocument()) {
            for (Color color : List.of(Color.RED, Color.BLUE)) {
                var page = new PDPage(new PDRectangle(360, 540));
                if (Color.BLUE.equals(color)) page.setRotation(90);
                document.addPage(page);
                var pixels = new BufferedImage(24, 36, BufferedImage.TYPE_INT_RGB);
                var graphics = pixels.createGraphics();
                try {
                    graphics.setColor(color);
                    graphics.fillRect(0, 0, pixels.getWidth(), pixels.getHeight());
                } finally {
                    graphics.dispose();
                }
                try (var stream = new PDPageContentStream(document, page)) {
                    stream.drawImage(LosslessFactory.createFromImage(document, pixels), 0, 0, 360, 540);
                }
            }
            document.save(pdf.toFile());
        }
        var reader = find(window, ReaderPanel.class);
        onEdt(() -> window.importBookFromSystem(pdf.toFile()));
        await(() -> pdfPageShows(reader, "1 / 2", Color.RED), "import and render a PDF without text");
        var viewer = find(reader, PdfViewer.class);
        var page = find(viewer, JLabel.class, "Страница PDF");
        int[] fittedWidth = new int[1];
        onEdt(() -> {
            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                window.applyGlobalTheme(theme);
                verifyReadableText(viewer, theme.getBackground(), theme);
            }
            fittedWidth[0] = page.getIcon().getIconWidth();
            selectItem(find(viewer, JComboBox.class, "Масштаб PDF"), "200%");
        });
        await(() -> pdfPageShows(reader, "1 / 2", Color.RED) && page.getIcon().getIconWidth() > fittedWidth[0],
                "zoom the PDF page");
        onEdt(() -> {
            window.applyGlobalTheme(ThemePalette.byId("AMOLED_DARK"));
            pressFocusedKey(page, KeyEvent.VK_RIGHT);
        });
        await(() -> pdfPageShows(reader, "2 / 2", Color.BLUE)
                        && page.getIcon().getIconWidth() > page.getIcon().getIconHeight(),
                "keyboard turn to a rotated page");
        onEdt(() -> {
            window.applyGlobalTheme(ThemePalette.byId("DAY_PAPER"));
            submitPdfPage(viewer, "3");
            require(iconShows(page, Color.BLUE), "An invalid page number replaced the current PDF page");
            submitPdfPage(viewer, "1");
            button(reader, "Миниатюры").doClick();
        });
        await(() -> pdfPageShows(reader, "1 / 2", Color.RED), "jump to the typed PDF page");
        JList<?> thumbnails = find(viewer, JList.class, "Миниатюры PDF");
        await(() -> thumbnails.isShowing() && thumbnailShows(thumbnails, 1, Color.BLUE),
                "render the second page thumbnail");
        onEdt(() -> thumbnails.setSelectedIndex(1));
        await(() -> pdfPageShows(reader, "2 / 2", Color.BLUE), "jump from the thumbnail to page two");

        var scan = storage.getAllBooks().stream().filter(b -> "Скан с пробелами".equals(b.getTitle())).findFirst().orElseThrow();
        verifyContinuousPdf(reader, scan, thumbnails);

        SwingUtilities.invokeLater(() -> button(reader, "+ Закладка").doClick());
        await(() -> inputDialog() != null, "open the PDF bookmark dialog");
        onEdt(() -> {
            var dialog = inputDialog();
            find(dialog, JTextField.class).setText("Проверка PDF");
            dialog.getRootPane().getDefaultButton().doClick();
        });
        await(() -> dialog("Закладка") != null, "save the PDF bookmark");
        onEdt(() -> dialog("Закладка").dispose());
        require(scan.getPdfPage() == 1, "The reader did not record the physical page");
        return scan.getId();
    }

    private static void verifyContinuousPdf(ReaderPanel reader, Book scan, JList<?> thumbnails) throws Exception {
        var viewer = find(reader, PdfViewer.class);
        var continuous = find(viewer, JCheckBox.class, "Вертикальная прокрутка");
        var scale = find(viewer, JComboBox.class, "Масштаб PDF");
        var zoomOut = find(viewer, JButton.class, "Уменьшить масштаб PDF");
        var zoomIn = find(viewer, JButton.class, "Увеличить масштаб PDF");
        require(continuous != null && scale != null && zoomOut != null && zoomIn != null,
                "Missing continuous PDF or zoom controls");

        onEdt(() -> continuous.doClick(0));
        var scroll = find(viewer, JScrollPane.class, "Область непрерывного просмотра PDF");
        require(scroll != null, "Missing continuous PDF viewport");
        var viewport = scroll.getViewport();
        var vertical = scroll.getVerticalScrollBar();
        await(() -> continuous.isSelected() && zoomOut.isShowing() && zoomIn.isShowing()
                && pdfPageNumberShows(viewer, "2 / 2")
                && viewportShows(viewport, 0.5, Color.BLUE), "enable continuous PDF at the current page");

        int[] documentHeight = new int[1];
        onEdt(() -> {
            documentHeight[0] = vertical.getMaximum();
            zoomOut.doClick(0);
        });
        await(() -> !"200%".equals(String.valueOf(scale.getSelectedItem()))
                && vertical.getMaximum() < documentHeight[0] && pdfPageNumberShows(viewer, "2 / 2")
                && viewportShows(viewport, 0.5, Color.BLUE), "zoom out without leaving the current PDF page");
        onEdt(() -> zoomIn.doClick(0));
        await(() -> "200%".equals(String.valueOf(scale.getSelectedItem()))
                && vertical.getMaximum() == documentHeight[0] && pdfPageNumberShows(viewer, "2 / 2")
                && viewportShows(viewport, 0.5, Color.BLUE), "zoom in without leaving the current PDF page");

        onEdt(() -> vertical.setValue(vertical.getMinimum()));
        await(() -> pdfPageNumberShows(viewer, "1 / 2") && viewportShows(viewport, 0.5, Color.RED)
                && thumbnails.getSelectedIndex() == 0 && scan.getPdfPage() == 0, "scroll back to the first PDF page");
        onEdt(() -> submitPdfPage(viewer, "2"));
        await(() -> pdfPageNumberShows(viewer, "2 / 2") && viewportShows(viewport, 0.5, Color.BLUE),
                "jump by page number in continuous PDF");
        onEdt(() -> vertical.setValue(vertical.getValue() - 5 * vertical.getVisibleAmount() / 8));
        await(() -> pdfPageNumberShows(viewer, "1 / 2") && viewportShows(viewport, 0.25, Color.RED)
                && viewportShows(viewport, 0.75, Color.BLUE), "display both PDF pages across the scroll boundary");
        onEdt(() -> scroll.dispatchEvent(new MouseWheelEvent(scroll, MouseWheelEvent.MOUSE_WHEEL,
                System.currentTimeMillis(), 0, scroll.getWidth() / 2, scroll.getHeight() / 2,
                0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 6)));
        await(() -> pdfPageNumberShows(viewer, "2 / 2") && viewportShows(viewport, 0.5, Color.BLUE)
                && thumbnails.getSelectedIndex() == 1 && scan.getPdfPage() == 1, "wheel scroll into the second PDF page");
        onEdt(() -> vertical.setValue(vertical.getMaximum() - vertical.getVisibleAmount()));
        await(() -> vertical.getValue() == vertical.getMaximum() - vertical.getVisibleAmount()
                && pdfPageNumberShows(viewer, "2 / 2") && viewportShows(viewport, 0.5, Color.BLUE),
                "reach the end of continuous PDF");

        onEdt(() -> continuous.doClick(0));
        await(() -> !continuous.isSelected() && pdfPageShows(reader, "2 / 2", Color.BLUE),
                "return to single-page PDF at the scrolled position");
    }

    private static void verifyRestoredPdf(LibraryStorageService storage, String pdfId) throws Exception {
        var scan = storage.getAllBooks().stream().filter(b -> pdfId.equals(b.getId())).findFirst().orElseThrow();
        require(scan.getPdfPage() == 1, "Restart lost the PDF page");
        require(storage.getBookmarks(pdfId).stream().anyMatch(b -> b.getPdfPage() == 1
                && "Проверка PDF".equals(b.getLabel())), "Restart lost the physical-page bookmark");

        MainWindow[] windows = new MainWindow[1];
        try {
            onEdt(() -> {
                windows[0] = new MainWindow(storage, new OnlineCatalogService(), new TtsService(), text -> "");
                windows[0].setSize(1040, 720);
                windows[0].setVisible(true);
                button(find(windows[0], SidebarPanel.class), "Продолжить чтение").doClick(0);
            });
            var recent = find(windows[0], ContinueReadingPanel.class);
            String resume = "Продолжить чтение: " + scan.getTitle();
            onEdt(() -> find(recent, JButton.class, resume).doClick(0));
            var reader = find(windows[0], ReaderPanel.class);
            await(() -> pdfPageShows(reader, "2 / 2", Color.BLUE), "resume the saved PDF page from Continue Reading");
            onEdt(() -> pressReaderKey(reader, KeyEvent.VK_LEFT));
            await(() -> pdfPageShows(reader, "1 / 2", Color.RED), "leave the saved PDF page");
            onEdt(() -> button(reader, "< Продолжить чтение").doClick(0));
            await(recent::isShowing, "return to Continue Reading from the PDF");
            boolean[] focused = new boolean[1];
            onEdt(() -> focused[0] = windows[0].isFocused());
            if (focused[0]) {
                await(() -> find(recent, JButton.class, resume).isFocusOwner(), "restore focus to the PDF card");
            }
            onEdt(() -> {
                button(windows[0], "Цитаты и статистика").doClick();
            });
            var notes = find(windows[0], StatsAndNotesPanel.class);
            await(() -> notes.isShowing() && button(notes, "Перейти") != null, "show the saved bookmark");
            onEdt(() -> button(notes, "Перейти").doClick());
            await(() -> pdfPageShows(reader, "2 / 2", Color.BLUE), "reopen the page from its bookmark");
            onEdt(() -> button(reader, "< Цитаты и статистика").doClick(0));
            await(notes::isShowing, "return to the PDF bookmark list");
            onEdt(() -> windows[0].dispatchEvent(new WindowEvent(windows[0], WindowEvent.WINDOW_CLOSING)));
            await(() -> !windows[0].isDisplayable(), "close the reopened window");
        } finally {
            onEdt(() -> {
                if (windows[0] != null) windows[0].dispose();
            });
        }
    }

    private static boolean pdfPageShows(ReaderPanel reader, String number, Color color) {
        var viewer = find(reader, PdfViewer.class);
        if (viewer == null || !viewer.isShowing()) return false;
        var page = find(viewer, JLabel.class, "Страница PDF");
        return page != null && pdfPageNumberShows(viewer, number) && iconShows(page, color);
    }

    private static boolean pdfPageNumberShows(PdfViewer viewer, String number) {
        var current = find(viewer, JTextField.class, "Номер страницы PDF");
        var total = find(viewer, JLabel.class, "Всего страниц PDF");
        return current != null && total != null && number.equals(current.getText().strip() + " " + total.getText());
    }

    private static boolean viewportShows(JViewport viewport, double heightFraction, Color color) {
        if (!viewport.isShowing() || viewport.getWidth() == 0 || viewport.getHeight() == 0) return false;
        var pixel = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        var graphics = pixel.createGraphics();
        try {
            graphics.setClip(0, 0, 1, 1);
            graphics.translate(-viewport.getWidth() / 2, -(int) (viewport.getHeight() * heightFraction));
            viewport.printAll(graphics);
        } finally {
            graphics.dispose();
        }
        return pixelShows(pixel, color);
    }

    private static void submitPdfPage(PdfViewer viewer, String page) {
        var field = find(viewer, JTextField.class, "Номер страницы PDF");
        require(field != null, "Missing PDF page input");
        field.setText(page);
        field.postActionEvent();
    }

    private static <T> boolean thumbnailShows(JList<T> list, int index, Color color) {
        if (index >= list.getModel().getSize()) return false;
        var renderer = list.getCellRenderer().getListCellRendererComponent(list,
                list.getModel().getElementAt(index), index, false, false);
        return renderer instanceof JLabel label && iconShows(label, color);
    }

    private static boolean iconShows(JLabel label, Color color) {
        Icon icon = label.getIcon();
        if (icon == null || icon.getIconWidth() <= 0 || icon.getIconHeight() <= 0) return false;
        var pixel = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        var graphics = pixel.createGraphics();
        try {
            graphics.translate(-icon.getIconWidth() / 2, -icon.getIconHeight() / 2);
            icon.paintIcon(label, graphics, 0, 0);
        } finally {
            graphics.dispose();
        }
        return pixelShows(pixel, color);
    }

    private static boolean pixelShows(BufferedImage pixel, Color color) {
        var actual = new Color(pixel.getRGB(0, 0));
        return Math.abs(actual.getRed() - color.getRed()) < 12
                && Math.abs(actual.getGreen() - color.getGreen()) < 12
                && Math.abs(actual.getBlue() - color.getBlue()) < 12;
    }

    private static void pressReaderKey(ReaderPanel reader, int keyCode) {
        Object key = reader.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(KeyStroke.getKeyStroke(keyCode, 0));
        require(key != null && reader.getActionMap().get(key) != null, "Missing keyboard navigation");
        reader.getActionMap().get(key).actionPerformed(new ActionEvent(reader, 0, "desktop smoke"));
    }

    private static void pressFocusedKey(JComponent component, int keyCode) {
        Object key = component.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(keyCode, 0));
        require(key != null && component.getActionMap().get(key) != null, "Missing focused keyboard navigation");
        component.getActionMap().get(key).actionPerformed(new ActionEvent(component, 0, "desktop smoke"));
    }

    private static void verifyShelfThemes(MainWindow window) {
        var shelf = find(window, LibraryPanel.class);
        var label = find(shelf, JLabel.class, "Поиск:");
        require(label != null && label.getLabelFor() instanceof JTextField, "Shelf search label is missing");
        var field = (JTextField) label.getLabelFor();
        ThemePalette original = ThemePalette.byId("DAY_PAPER");
        for (ThemePalette theme : ThemePalette.PRESETS.values()) {
            window.applyGlobalTheme(theme);
            window.validate();
            require(label.getForeground().equals(theme.getTextPrimary()), "Unstyled shelf label in " + theme);
            require(label.getParent() instanceof JComponent surface && surface.isOpaque()
                            && UiColors.contrast(label.getForeground(), surface.getBackground()) >= 4.5,
                    "Shelf label is hard to read in " + theme);
            require(UiColors.contrast(field.getForeground(), field.getBackground()) >= 4.5,
                    "Shelf search is hard to read in " + theme);
            for (String name : List.of("Сортировка книг", "Фильтр по коллекции")) {
                var combo = find(shelf, JComboBox.class, name);
                require(combo != null && combo.getWidth() > 0, "Missing " + name);
                require(UiColors.contrast(combo.getForeground(), combo.getBackground()) >= 4.5,
                        name + " is hard to read in " + theme);
                combo.showPopup();
                try {
                    verifyVisiblePopupContrast(combo, theme);
                } finally {
                    combo.hidePopup();
                }
            }
        }
        window.applyGlobalTheme(original);
    }

    private static void verifySettingsThemes(MainWindow window) {
        var settings = find(window, SettingsPanel.class);
        var label = find(settings, JLabel.class, "Режим перелистывания:");
        require(label != null && label.getLabelFor() instanceof JComboBox<?>, "Reading mode needs a label");
        var mode = (JComboBox<?>) label.getLabelFor();
        var url = find(settings, JLabel.class, "Ссылка:");
        require(url != null && url.getLabelFor() instanceof JTextField, "Download URL needs a label");
        var address = (JTextField) url.getLabelFor();
        String initialUrl = address.getText();
        for (ThemePalette theme : ThemePalette.PRESETS.values()) {
            window.applyGlobalTheme(theme);
            for (String key : List.of("Button.foreground", "Table.foreground", "Table.background",
                    "OptionPane.background", "OptionPane.messageForeground")) {
                require(java.util.Objects.equals(UIManager.getColor(key), UIManager.getLookAndFeelDefaults().getColor(key)),
                        "The application theme changed the platform dialog color for " + key);
            }
            require(SwingUtilities.isDescendingFrom(mode, settings),
                    "Changing theme replaced the reading mode control");
            require(SwingUtilities.isDescendingFrom(address, settings) && address.getText().equals(initialUrl),
                    "Changing theme replaced the download form");
            require(UiColors.contrast(label.getForeground(), theme.getCardBackground()) >= 4.5,
                    "Reading mode label is hard to read in " + theme);
            require(UiColors.contrast(mode.getForeground(), mode.getBackground()) >= 4.5,
                    "Reading mode is hard to read in " + theme);
        }
        window.applyGlobalTheme(ThemePalette.byId(null));
    }

    private static void verifyWorkspaceThemes(MainWindow window) {
        var sections = Map.of("CONTINUE", ContinueReadingPanel.class, "CATALOG", OnlineCatalogPanel.class,
                "STATS", StatsAndNotesPanel.class, "SETTINGS", SettingsPanel.class, "LIBRARY", LibraryPanel.class);
        for (var section : sections.entrySet()) {
            window.switchView(section.getKey());
            var panel = find(window, section.getValue());
            require(panel.isShowing(), "Workspace section did not open: " + section.getKey());
            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                window.applyGlobalTheme(theme);
                window.validate();
                verifyReadableText(panel, theme.getStrongestBackdrop(), theme);
            }
        }
        window.switchView("LIBRARY");
        window.applyGlobalTheme(ThemePalette.byId(null));
    }

    private static void verifyEmptyCatalogSearch(MainWindow window) {
        window.switchView("CATALOG");
        var catalog = find(window, OnlineCatalogPanel.class);
        var label = find(catalog, JLabel.class, "Книга или автор:");
        require(label != null && label.getLabelFor() instanceof JTextField, "Catalog search needs a label");
        var query = (JTextField) label.getLabelFor();
        var progress = find(catalog, JProgressBar.class, "Ход поиска книг");
        require(progress != null && query.getText().isEmpty(), "Catalog search must start empty");
        button(catalog, "Найти книги").doClick(0);
        require(!progress.isVisible(), "Empty catalog search started a request");
        query.setText("   ");
        query.postActionEvent();
        require(!progress.isVisible() && find(catalog, JLabel.class, "Введите название книги или имя автора.") != null,
                "Whitespace-only catalog search should show the prompt");
        query.setText("");
        window.switchView("LIBRARY");
    }

    private static void verifyNeonCoastSelection(MainWindow window) throws Exception {
        onEdt(() -> {
            window.switchView("SETTINGS");
            var settings = find(window, SettingsPanel.class);
            var choice = find(settings, JButton.class, ThemePalette.byId(NeonCoast.THEME_ID).getDisplayName());
            require(choice != null, "Missing Neon Coast theme choice");
            choice.doClick(0);
        });
        await(() -> NeonCoast.THEME_ID.equals(new LibraryStorageService().getSettings().getThemeId()),
                "save Neon Coast theme selection");
        onEdt(() -> {
            find(find(window, SettingsPanel.class), JButton.class, ThemePalette.byId(null).getDisplayName()).doClick(0);
            window.switchView("LIBRARY");
        });
    }

    private static void verifyReadableText(Container root, Color background, ThemePalette theme) {
        if (!root.isVisible()) return;
        if (root instanceof JComponent component && (component.isOpaque() || component instanceof BookCard)) {
            background = component.getBackground();
        }
        if (root instanceof JLabel label && label.isEnabled() && label.getText() != null
                && !label.getText().isBlank()) {
            require(UiColors.contrast(label.getForeground(), background) >= 4.5,
                    "Hard to read in " + theme + ": " + label.getText());
        } else if (root instanceof JTextField field && field.isEnabled()) {
            require(UiColors.contrast(field.getForeground(), background) >= 4.5,
                    "Hard to read input in " + theme + ": " + field.getAccessibleContext().getAccessibleName());
        }
        for (Component child : root.getComponents()) {
            if (child instanceof Container container) verifyReadableText(container, background, theme);
        }
    }

    private static void verifyMotionSetting(MainWindow window) throws Exception {
        onEdt(() -> {
            window.switchView("SETTINGS");
            window.validate();
            var settings = find(window, SettingsPanel.class);
            var toggle = find(settings, JCheckBox.class, "Отключить анимации");
            var scroll = find(settings, JScrollPane.class);
            require(toggle != null && !toggle.isSelected(), "Missing default motion setting");
            toggle.doClick(0);
            require(!MotionSurface.animationsEnabled(scroll), "Settings did not disable workspace effects");
            require(!MotionSurface.animationsEnabled(find(find(window, ReaderPanel.class), MotionSurface.class)),
                    "Reader effects stayed enabled");
            require(!MotionSurface.animationsEnabled(find(window, MangaPanel.class).getComponent(0)),
                    "Manga effects stayed enabled");
            require(!MotionSurface.animationsEnabled(find(window, RanobePanel.class).getComponent(0)),
                    "Ranobe effects stayed enabled");
            verifyDialogMotion(window, false);
            SmoothScrollUtil.resetScroll(scroll, 0);
            SmoothScrollUtil.smoothScrollBy(scroll, 60);
            require(scroll.getVerticalScrollBar().getValue() == 60, "Reduced motion queued an animated scroll");
        });
        await(() -> new LibraryStorageService().getSettings().isReduceMotion(), "save reduced motion");
        onEdt(() -> {
            var settings = find(window, SettingsPanel.class);
            find(settings, JCheckBox.class, "Отключить анимации").doClick(0);
            require(MotionSurface.animationsEnabled(settings) != Boolean.getBoolean("luminaread.reduceMotion"),
                    "Workspace motion did not follow the preference");
            verifyDialogMotion(window, MotionSurface.animationsEnabled(settings));
            window.switchView("LIBRARY");
        });
    }

    private static void verifyDialogMotion(MainWindow window, boolean enabled) {
        var dialog = new JDialog(window);
        try {
            var button = new JButton();
            dialog.add(button);
            require(MotionSurface.animationsEnabled(button) == enabled, "Dialog ignored motion preference");
        } finally {
            dialog.dispose();
        }
    }

    private static void verifyTypographyPopup(MainWindow window, ThemePalette theme) throws Exception {
        onEdt(() -> window.applyGlobalTheme(theme));
        String title = "Настройки чтения и оформления";
        SwingUtilities.invokeLater(() -> button(find(window, ReaderPanel.class), "Настройки чтения").doClick(0));
        await(() -> dialog(title) != null, "open reader typography");
        onEdt(() -> {
            var settings = dialog(title);
            var label = find(settings, JLabel.class, "Режим чтения");
            require(label != null && label.getLabelFor() instanceof JComboBox<?>, "Reading mode label is missing");
            var combo = (JComboBox<?>) label.getLabelFor();
            combo.showPopup();
            require(combo.isPopupVisible(), "Reading mode popup did not open");
            require("Вертикальная прокрутка".equals(combo.getItemAt(1)), "Missing the scrolling reading mode");
            verifyVisiblePopupContrast(combo, theme);
            combo.hidePopup();
            settings.dispose();
        });
        await(() -> dialog(title) == null, "close reader typography");
    }

    private static void verifyPdfZen(ReaderPanel reader) throws Exception {
        onEdt(() -> {
            var zen = button(reader, "Дзен (F11)");
            var exit = button(reader, "Выйти из дзена");
            var find = button(reader, "Найти в PDF");
            var settings = button(reader, "Настройки чтения");
            require(zen.isShowing() && find.isShowing() && settings.isShowing(), "PDF controls are hidden");
            zen.doClick(0);
            require(exit.isShowing() && !find.isShowing(), "PDF Zen lost its exit or kept toolbars");
            exit.doClick(0);
            require(!exit.isShowing() && zen.isShowing() && find.isShowing(), "Click did not leave PDF Zen");
            zen.doClick(0);
            pressReaderKey(reader, KeyEvent.VK_ESCAPE);
            require(!exit.isShowing() && find.isShowing(), "Escape did not leave PDF Zen");
        });
    }

    private static void verifySpeech(ReaderPanel reader, SpeechProbe voice, String expected) throws Exception {
        SwingUtilities.invokeLater(() -> button(reader, "Озвучить текст").doClick(0));
        await(() -> dialog("Озвучивание") != null, "open the speech timer");
        onEdt(() -> button(dialog("Озвучивание"), "Без таймера сна").doClick(0));
        await(voice::isSpeaking, "start speech");
        onEdt(() -> {
            require(voice.text.contains(expected), "Speech did not use the visible document");
            button(reader, "Остановить озвучку").doClick(0);
            require(!voice.isSpeaking(), "Speech kept playing after Stop");
        });
    }

    private static <T> void verifyVisiblePopupContrast(JComboBox<T> combo, ThemePalette theme) {
        require(combo.isPopupVisible(), "Combo popup did not open in " + theme);
        var popup = (JPopupMenu) combo.getAccessibleContext().getAccessibleChild(0);
        var scroll = (JScrollPane) popup.getComponent(0);
        @SuppressWarnings("unchecked")
        var list = (JList<T>) scroll.getViewport().getView();
        require(list.isShowing(), "Popup list is hidden in " + theme);
        require(theme.getCardBackground().equals(scroll.getViewport().getBackground()),
                "Popup viewport kept the platform color in " + theme);
        for (int index = 0; index < combo.getItemCount(); index++) {
            T item = combo.getItemAt(index);
            for (boolean selected : new boolean[]{false, true}) {
                var row = list.getCellRenderer().getListCellRendererComponent(list, item, index, selected, true);
                require(UiColors.contrast(row.getForeground(), row.getBackground()) >= 4.5,
                        item + " is hard to read in the popup for " + theme);
            }
        }
    }

    private static void verifySidebarFocus(MainWindow window) throws Exception {
        var nav = new JButton[2];
        onEdt(() -> {
            var sidebar = find(window, SidebarPanel.class);
            nav[0] = button(sidebar, "Продолжить чтение");
            nav[1] = button(sidebar, "Моя библиотека");
            FocusCue.setKeyboard(window.getRootPane(), true);
            nav[0].requestFocusInWindow();
        });
        await(nav[0]::isFocusOwner, "focus sidebar navigation");
        onEdt(() -> nav[0].doClick(0));
        await(() -> find(window, ContinueReadingPanel.class).isShowing() && FocusCue.visible(nav[0]),
                "keep sidebar focus when opening continue reading");
        onEdt(nav[0]::transferFocus);
        await(nav[1]::isFocusOwner, "Tab to library sidebar button");
        onEdt(() -> nav[1].doClick(0));
        await(() -> find(window, LibraryPanel.class).isShowing() && FocusCue.visible(nav[1]),
                "keep sidebar focus when opening library");

        onEdt(() -> window.switchView("SETTINGS"));
        var settings = new JButton[2];
        onEdt(() -> {
            var panel = find(window, SettingsPanel.class);
            settings[0] = button(panel, "Глубокая ночь");
            settings[1] = button(panel, "• Чистый свет");
            require(settings[0] != null && settings[1] != null, "Missing theme choices");
            settings[0].requestFocusInWindow();
        });
        await(settings[0]::isFocusOwner, "focus a theme choice");
        onEdt(() -> settings[0].doClick(0));
        await(() -> settings[0].getText().startsWith("•") && FocusCue.visible(settings[0]),
                "keep theme choice focused after changing theme");
        onEdt(() -> {
            settings[1].doClick(0);
            window.switchView("LIBRARY");
        });
        await(() -> find(window, LibraryPanel.class).isShowing(), "return from settings");
    }

    private static void selectItem(JComboBox<?> combo, String name) {
        for (int index = 0; index < combo.getItemCount(); index++) {
            if (name.equals(combo.getItemAt(index).toString())) {
                combo.setSelectedIndex(index);
                return;
            }
        }
        throw new AssertionError("Missing option: " + name);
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
            button(window, "Цитаты и статистика").doClick();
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
                for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                    manga[0].applyTheme(theme);
                    verifyReadableText(find(manga[0], CatalogExploreView.class), theme.getBackdrop(), theme);
                }
                verifyAndSelectFavorites(manga[0]);
                find(find(manga[0], FavoriteUpdates.class), JComboBox.class).setSelectedIndex(1);
                button(manga[0], "Проверить обновления").doClick();
            });
            verifyUpdateReport("Обновления в избранном · Английский", "Manga smoke", "Новых глав: 1 · гл. 2");

            onEdt(() -> {
                catalog[0].setContentPane(ranobe[0]);
                catalog[0].validate();
                for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                    ranobe[0].applyTheme(theme);
                    verifyReadableText(find(ranobe[0], CatalogExploreView.class), theme.getBackdrop(), theme);
                }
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

    private enum OfflineRun { OPEN, SAVE, RESUME }

    private static void verifyOfflineChapters(MainWindow owner, Path profile, OfflineRun run, boolean scroll)
            throws Exception {
        Path mangaRoot = profile.resolve("smoke-offline-manga");
        Path ranobeRoot = profile.resolve("smoke-offline-ranobe");
        String mangaId = "manga-offline";
        String novelId = "ranobe-offline";
        String marker = "A novel chapter available without the internet.";
        if (run != OfflineRun.RESUME) {
            var image = new ByteArrayOutputStream();
            require(ImageIO.write(new BufferedImage(24, 36, BufferedImage.TYPE_INT_RGB), "png", image), "PNG test fixture");
            new ChapterStore(mangaRoot).save(new ChapterStore.Key(mangaId, "chapter-1"), "Manga offline",
                    "Глава 1", Map.of("number", "1", "source", "MangaDex", "chapterSource", "MangaDex", "language", "ru"),
                    output -> {
                        output.add(image.toByteArray());
                        output.add(image.toByteArray());
                    });
            String html = "<p>" + marker + "</p>" + "<p>Other text from the same novel.</p>".repeat(180);
            new ChapterStore(ranobeRoot).save(new ChapterStore.Key(novelId, "chapter-1"), "Novel offline",
                    "Глава 1", Map.of("number", "1", "volume", "1"),
                    output -> output.add(html.getBytes(StandardCharsets.UTF_8)));
        }

        var networkCalls = new AtomicInteger();
        var mangaSource = new MangaService() {
            @Override public List<MangaChapter> fetchChapters(MangaItem item) {
                networkCalls.incrementAndGet();
                throw new AssertionError("Offline manga catalog accessed the network");
            }

            @Override public List<String> fetchPageUrls(MangaChapter chapter) {
                networkCalls.incrementAndGet();
                throw new AssertionError("Offline manga pages accessed the network");
            }

            @Override public BufferedImage loadImageCached(String url) {
                networkCalls.incrementAndGet();
                throw new AssertionError("Offline manga image accessed the network");
            }

            @Override public BufferedImage loadMangaPageCached(String url) {
                networkCalls.incrementAndGet();
                throw new AssertionError("Offline manga image accessed the network");
            }
        };
        var ranobeSource = new RanobeService() {
            @Override public List<RanobeChapter> fetchChapters(String id) {
                networkCalls.incrementAndGet();
                throw new AssertionError("Offline novel catalog accessed the network");
            }

            @Override public RanobeChapterContent fetchChapterContent(
                    com.luminaread.model.ranobe.RanobeChapter chapter, String id) {
                networkCalls.incrementAndGet();
                throw new AssertionError("Offline novel text accessed the network");
            }
        };

        JDialog[] window = new JDialog[1];
        MangaPanel[] manga = new MangaPanel[1];
        RanobePanel[] ranobe = new RanobePanel[1];
        var voice = new SpeechProbe();
        try {
            onEdt(() -> {
                manga[0] = new MangaPanel(null, mangaSource, false, new ChapterStore(mangaRoot));
                manga[0].setAnimationsEnabled(false);
                ranobe[0] = new RanobePanel(null, ranobeSource, false, url -> {
                    networkCalls.incrementAndGet();
                    throw new AssertionError("Offline novel artwork accessed the network");
                }, new ChapterStore(ranobeRoot), voice, () -> 190);
                ranobe[0].setAnimationsEnabled(false);
                window[0] = new JDialog(owner);
                window[0].setContentPane(manga[0]);
                window[0].setSize(950, 580);
                window[0].setLocationRelativeTo(owner);
                window[0].setVisible(true);
                if (run == OfflineRun.RESUME) require(manga[0].resumeReading(mangaId), "resume manga");
                else selectItem(find(find(manga[0], CatalogExploreView.class), JComboBox.class, "Раздел:"), "На устройстве");
            });
            if (run != OfflineRun.RESUME) openDownloaded(manga[0], "manga");
            await(() -> {
                var page = find(manga[0], MangaPageView.class);
                return page != null && page.isShowing() && !find(page, JLabel.class).isVisible();
            }, "decode downloaded manga page");
            onEdt(() -> require(button(manga[0], "Озвучить текст") == null, "Manga should not offer speech"));
            if (scroll) checkMangaScroll(manga[0], run == OfflineRun.RESUME);
            else {
                if (run == OfflineRun.SAVE) turnOfflinePage(manga[0]);
                if (run != OfflineRun.OPEN) await(() -> showsPageTwo(manga[0]), "manga position on page 2");
            }

            onEdt(() -> {
                window[0].setContentPane(ranobe[0]);
                window[0].validate();
                if (run == OfflineRun.RESUME) require(ranobe[0].resumeReading(novelId), "resume novel");
                else selectItem(find(find(ranobe[0], CatalogExploreView.class), JComboBox.class, "Раздел:"), "На устройстве");
            });
            if (run != OfflineRun.RESUME) openDownloaded(ranobe[0], "novel");
            await(() -> {
                var reader = find(ranobe[0], JEditorPane.class);
                String text = run == OfflineRun.RESUME && !scroll ? "Other text from the same novel" : marker;
                return reader != null && reader.isShowing() && reader.getText().contains(text);
            }, "read downloaded novel text");
            if (run == OfflineRun.OPEN) verifyNovelSettingsAndSpeech(ranobe[0], voice, marker);
            if (scroll) checkNovelScroll(ranobe[0], run == OfflineRun.RESUME);
            else {
                if (run == OfflineRun.SAVE) turnOfflinePage(ranobe[0]);
                if (run != OfflineRun.OPEN) await(() -> showsPageTwo(ranobe[0]), "novel position on page 2");
            }
            require(networkCalls.get() == 0, "Opening downloaded chapters caused a network request");
            var flush = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Void>>();
            onEdt(() -> flush.set(java.util.concurrent.CompletableFuture.allOf(manga[0].flushPreferences(),
                    ranobe[0].flushPreferences())));
            flush.get().get(5, TimeUnit.SECONDS);
        } finally {
            onEdt(() -> {
                if (manga[0] != null) manga[0].disposeResources();
                if (ranobe[0] != null) ranobe[0].disposeResources();
                if (window[0] != null) window[0].dispose();
            });
        }
    }

    private static void verifyNovelSettingsAndSpeech(RanobePanel reader, SpeechProbe voice, String marker)
            throws Exception {
        SwingUtilities.invokeLater(() -> button(reader, "Настройки чтения").doClick(0));
        await(() -> dialog("Настройки текста ранобэ") != null, "open novel reading settings");
        onEdt(() -> {
            var settings = dialog("Настройки текста ранобэ");
            var label = find(settings, JLabel.class, "Тема чтения");
            require(label != null && label.getLabelFor() instanceof JComboBox<?>, "Missing novel reading palettes");
            var choices = (JComboBox<?>) label.getLabelFor();
            var text = find(reader, JEditorPane.class);
            int original = choices.getSelectedIndex();
            require(choices.getItemCount() == ThemePalette.PRESETS.size(), "Missing a novel reading palette");
            for (int index = 0; index < choices.getItemCount(); index++) {
                choices.setSelectedIndex(index);
                var theme = (ThemePalette) choices.getSelectedItem();
                require(text.getBackground().equals(theme.getBackground()), "Novel ignored the reading theme");
            }
            choices.setSelectedIndex(original);
            settings.dispose();
        });
        onEdt(() -> {
            var start = button(reader, "Озвучить текст");
            require(start != null && start.isShowing() && start.isEnabled(), "Downloaded novel should offer speech");
            start.doClick(0);
            require(voice.isSpeaking() && voice.text.contains(marker) && voice.rate == 190,
                    "Novel speech did not use downloaded text and the configured rate");
            start.doClick(0);
            require(!voice.isSpeaking(), "Novel speech did not stop");
            start.doClick(0);
            require(voice.isSpeaking(), "Novel speech did not restart");
            button(reader, "← К главам").doClick(0);
            require(!voice.isSpeaking(), "Novel speech continued after leaving the reader");
        });
    }

    private static void openDownloaded(Container panel, String type) throws Exception {
        await(() -> find(panel, DownloadedChapterCard.class) != null, "list downloaded " + type);
        onEdt(() -> button(find(panel, DownloadedChapterCard.class), "Читать").doClick());
    }

    private static void turnOfflinePage(Container panel) throws Exception {
        onEdt(() -> button(panel, "📖 Постранично").doClick());
        var next = find(panel, JButton.class, "Следующая страница");
        await(next::isShowing, "show offline page controls");
        onEdt(next::doClick);
    }

    private static void checkMangaScroll(MangaPanel panel, boolean resume) throws Exception {
        var canvas = find(panel, MangaReaderCanvas.class);
        var viewport = (JViewport) canvas.getParent();
        await(() -> canvas.getComponentCount() == 2 && ((MangaPageView) canvas.getComponent(1)).hasImage(),
                "lay out second manga page");
        var second = (MangaPageView) canvas.getComponent(1);
        if (!resume) onEdt(() -> viewport.setViewPosition(new java.awt.Point(0, second.getY() + second.getHeight() / 4)));
        await(() -> {
            int offset = viewport.getViewPosition().y - second.getY();
            return offset > second.getHeight() / 5 && offset < second.getHeight() / 3;
        }, "manga scroll position on page 2");
    }

    private static void checkNovelScroll(RanobePanel panel, boolean resume) throws Exception {
        var reader = find(panel, JEditorPane.class);
        var scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, reader);
        var bar = scroll.getVerticalScrollBar();
        await(() -> bar.getMaximum() - bar.getVisibleAmount() > 200, "lay out the novel text");
        if (!resume) onEdt(() -> bar.setValue((bar.getMaximum() - bar.getVisibleAmount()) / 2));
        await(() -> {
            double fraction = (double) bar.getValue() / (bar.getMaximum() - bar.getVisibleAmount());
            return fraction > 0.48 && fraction < 0.52;
        }, "novel scroll position halfway through the chapter");
    }

    private static boolean showsPageTwo(Container root) {
        for (Component component : root.getComponents()) {
            if (component instanceof JLabel label && label.isShowing() && label.getText() != null
                    && label.getText().startsWith("Стр. 2 / ")) return true;
            if (component instanceof Container child && showsPageTwo(child)) return true;
        }
        return false;
    }

    private static void verifyAndSelectFavorites(Container panel) {
        JButton check = button(panel, "Проверить обновления");
        require(!check.isShowing(), "Update check is visible outside favorites");
        find(panel, JComboBox.class).setSelectedIndex(1);
        require(check.isShowing() && check.isEnabled() && check.isFocusable(), "Update check is unavailable in favorites");
    }

    private static void verifyUpdateReport(String title, String name, String result) throws Exception {
        await(() -> {
            JDialog report = dialog(title);
            return report != null && find(report, JTextArea.class).getText().contains(result);
        }, "show favorite updates");
        onEdt(() -> {
            JDialog report = dialog(title);
            String text = find(report, JTextArea.class).getText();
            require(text.contains(name) && text.contains(result), "Incorrect update result: " + text);
            report.dispose();
        });
    }

    private static void verifyBackupDialog(MainWindow window, LibraryStorageService storage, Path archive) throws Exception {
        onEdt(() -> {
            button(find(window, ReaderPanel.class), "< Продолжить чтение").doClick();
            require(find(window, ContinueReadingPanel.class).isShowing(), "The reader did not return to Continue Reading");
            button(window, "Настройки и загрузки").doClick();
        });
        var section = find(window, BackupSection.class);
        SwingUtilities.invokeLater(() -> button(section, "Создать копию").doClick());
        await(() -> dialog("Куда сохранить резервную копию") != null, "choose a backup destination");
        onEdt(() -> approveFile("Куда сохранить резервную копию", archive));
        await(() -> Files.isRegularFile(archive) && availableButton(section, "Восстановить из архива"),
                "save a backup");
        previewBackup(section, "Восстановить из архива", archive);
        onEdt(() -> button(dialog("Восстановление библиотеки"), "Отмена").doClick());
        await(() -> dialog("Восстановление библиотеки") == null, "cancel restoration preview");
        require(!storage.restoreStatus().pending(), "Cancel staged a restore");

        previewBackup(section, "Восстановить из архива", archive);
        onEdt(() -> button(dialog("Восстановление библиотеки"), "Восстановить при запуске").doClick());
        await(() -> storage.restoreStatus().pending() && availableButton(section, "Выбрать другой архив")
                && availableButton(section, "Отменить восстановление"), "show scheduled restoration controls");
        onEdt(() -> require(!button(section, "Объединить с архивом").isEnabled(),
                "Merge is available with a scheduled restoration"));

        previewBackup(section, "Выбрать другой архив", archive);
        onEdt(() -> {
            var preview = dialog("Восстановление библиотеки");
            require(availableButton(preview, "Заменить копию для восстановления"), "Missing replacement confirmation");
            button(preview, "Отмена").doClick();
        });
        await(() -> dialog("Восстановление библиотеки") == null, "cancel replacement preview");
        require(storage.restoreStatus().pending(), "Cancel replacement removed the existing plan");

        SwingUtilities.invokeLater(() -> button(section, "Отменить восстановление").doClick());
        await(() -> dialog("Отмена восстановления") != null, "confirm cancellation of a scheduled restoration");
        onEdt(() -> find(dialog("Отмена восстановления"), JOptionPane.class).setValue(JOptionPane.YES_OPTION));
        await(() -> !storage.restoreStatus().pending() && availableButton(section, "Восстановить из архива")
                        && availableButton(section, "Объединить с архивом"),
                "cancel scheduled restoration");
        require(Files.isRegularFile(archive), "Cancel removed the backup archive");
    }

    private static void previewBackup(BackupSection section, String action, Path archive) throws Exception {
        SwingUtilities.invokeLater(() -> button(section, action).doClick());
        await(() -> dialog("Выберите резервную копию LuminaRead") != null, "choose a backup to restore");
        onEdt(() -> approveFile("Выберите резервную копию LuminaRead", archive));
        await(() -> dialog("Восстановление библиотеки") != null, "preview restoration");
    }

    private static String verifyMergeDialog(MainWindow window, LibraryStorageService storage, Path profile)
            throws Exception {
        int localBooks = storage.getAllBooks().size();
        Path file = Files.writeString(profile.resolve("Book from archive.txt"), "This book is present only in the archive.");
        Book incoming = storage.importBookFile(file.toFile(), false);
        Path archive = profile.resolve("desktop-merge.zip");
        new LibraryBackup(storage).exportTo(archive, true);
        storage.removeBook(incoming, false);
        Files.delete(file);

        var shelf = find(window, LibraryPanel.class);
        var search = find(shelf, JTextField.class);
        String[] previousSearch = new String[1];
        onEdt(() -> {
            previousSearch[0] = search.getText();
            search.setText("");
        });
        var section = find(window, BackupSection.class);
        previewMerge(section, archive);
        onEdt(() -> {
            var preview = dialog("Объединение библиотек");
            var details = find(preview, JTextArea.class);
            require(details != null && details.getText().contains("Новые книги: 1. Дубликаты книг: " + localBooks + ".")
                    && details.getText().contains("Уже в библиотеке"), "Incorrect merge preview");
            button(preview, "Отмена").doClick();
        });
        await(() -> dialog("Объединение библиотек") == null, "cancel merge preview");
        require(storage.findBook(incoming.getId()) == null, "Cancelling the preview imported a book");

        previewMerge(section, archive);
        // Keep the worker from merging until the shelf is visible.
        synchronized (storage) {
            onEdt(() -> button(dialog("Объединение библиотек"), "Объединить").doClick());
            await(() -> !button(section, "Объединить с архивом").isEnabled(), "start the merge worker");
            onEdt(() -> button(window, "Моя библиотека").doClick());
            await(shelf::isShowing, "navigate to the shelf during the merge");
            require(storage.findBook(incoming.getId()) == null, "The merge finished before navigation");
        }
        await(() -> {
            var info = find(shelf, JButton.class, "О книге «" + incoming.getTitle() + "»");
            return info != null && info.isShowing();
        }, "show the merged book on the already open shelf");
        require(storage.getAllBooks().size() == localBooks + 1 && !storage.restoreStatus().pending(),
                "Merge duplicated books or scheduled a restoration");
        onEdt(() -> search.setText(previousSearch[0]));
        return incoming.getId();
    }

    private static void previewMerge(BackupSection section, Path archive) throws Exception {
        String title = "Выберите архив для объединения библиотек";
        SwingUtilities.invokeLater(() -> button(section, "Объединить с архивом").doClick());
        await(() -> dialog(title) != null, "choose a backup to merge");
        onEdt(() -> approveFile(title, archive));
        await(() -> dialog("Объединение библиотек") != null, "preview the merge");
    }

    private static void verifyFailedBackupRecovery(LibraryStorageService storage, Path profile, Path archive,
                                                   String liveBookId) throws Exception {
        Path blocker = Files.createDirectory(profile.resolve(".luminaread/library-before-restore.bin"));
        Path marker = Files.createFile(blocker.resolve("keep"));
        var backup = new LibraryBackup(storage);
        var preview = backup.inspect(archive);
        backup.stageRestore(archive, preview);
        var failed = new LibraryStorageService();
        require(failed.restoreStatus().pending() && !failed.restoreStatus().failure().isBlank()
                && failed.findBook(liveBookId) != null, "Failed restore did not retain the current library and its plan");

        MainWindow[] windows = new MainWindow[1];
        onEdt(() -> {
            windows[0] = new MainWindow(failed, new OnlineCatalogService(), new TtsService(), text -> "");
            windows[0].setSize(1040, 720);
            windows[0].setVisible(true);
            button(windows[0], "Настройки и загрузки").doClick();
        });
        var section = find(windows[0], BackupSection.class);
        onEdt(() -> require(availableButton(section, "Причина сбоя")
                && availableButton(section, "Повторить восстановление")
                && availableButton(section, "Выбрать другой архив")
                && availableButton(section, "Отменить восстановление"), "Missing failed restoration actions"));
        SwingUtilities.invokeLater(() -> button(section, "Причина сбоя").doClick());
        await(() -> dialog("Причина сбоя восстановления") != null, "show restoration failure details");
        onEdt(() -> {
            var details = dialog("Причина сбоя восстановления");
            var explanation = find(details, JTextArea.class);
            require(explanation != null && !explanation.getText().isBlank(), "Missing restoration failure reason");
            details.dispose();
        });

        Files.delete(marker);
        Files.delete(blocker);
        onEdt(() -> button(section, "Повторить восстановление").doClick());
        await(() -> failed.restoreStatus().pending() && failed.restoreStatus().failure().isBlank()
                && availableButton(section, "Отменить восстановление")
                && !availableButton(section, "Причина сбоя"), "retry failed restoration");
        require(failed.findBook(liveBookId) != null, "Retry before restart changed the current library");
        onEdt(() -> windows[0].dispatchEvent(new WindowEvent(windows[0], WindowEvent.WINDOW_CLOSING)));
        await(() -> !windows[0].isDisplayable(), "close the recovery window");
        var restored = new LibraryStorageService();
        require(!restored.restoreStatus().pending() && restored.findBook(liveBookId) == null
                        && restored.getAllBooks().size() == preview.summary().books(),
                "Restart did not apply the retried restoration");
    }

    private static void approveFile(String title, Path file) {
        var chooser = find(dialog(title), JFileChooser.class);
        if (FileDialogs.isAqua(chooser)) {
            var header = find(chooser, JTableHeader.class);
            require(header != null && header.getDefaultRenderer() instanceof FileDialogs.FileHeader,
                    "Aqua file dialog must paint each heading once");
            require(header.getColumnModel().getColumnCount() == 2, "File dialog headings are missing");
        }
        chooser.setSelectedFile(file.toFile());
        chooser.approveSelection();
    }

    private static Path book(Path dir, String name) throws Exception {
        return Files.writeString(dir.resolve(name), "Название: " + name + " " + "Длинное название книги ".repeat(30) + "\n\n"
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

    private static JDialog inputDialog() {
        for (Window window : Window.getWindows()) {
            if (window instanceof JDialog dialog && dialog.isShowing()) {
                var pane = find(dialog, JOptionPane.class);
                if (pane != null && pane.getWantsInput()) return dialog;
            }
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

    private static boolean availableButton(Container root, String text) {
        var action = button(root, text);
        return action != null && action.isShowing() && action.isEnabled();
    }

    private static <T> T find(Container root, Class<T> type) {
        return find(root, type, null);
    }

    private static <T> T find(Container root, Class<T> type, String accessibleName) {
        if (type.isInstance(root) && (accessibleName == null || root.getAccessibleContext() != null
                && accessibleName.equals(root.getAccessibleContext().getAccessibleName()))) return type.cast(root);
        for (Component c : root.getComponents()) {
            if (c instanceof Container child) {
                T nested = find(child, type, accessibleName);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class SpeechProbe implements ITtsService {
        String text;
        int rate;
        private Runnable finished;

        @Override public void speakText(String text, int rate, int minutes, Runnable onStop) {
            stop();
            this.text = text;
            this.rate = rate;
            finished = onStop;
        }

        @Override public boolean isSpeaking() { return finished != null; }

        @Override public void stop() {
            var callback = finished;
            finished = null;
            if (callback != null) callback.run();
        }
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
