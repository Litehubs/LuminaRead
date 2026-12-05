package com.luminaread.ui;

import com.luminaread.model.Highlight;
import com.luminaread.model.PdfNoteAnchor;
import com.luminaread.parser.PdfTextLayer.Box;
import com.luminaread.parser.PdfTextLayer.Page;
import com.luminaread.service.PdfOcrCache;
import com.luminaread.service.PdfSource;
import com.luminaread.ui.PdfTextSelection.Range;
import com.luminaread.util.WrapLayout;

import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;

/** Search and selection for the page images in either PDF viewing mode. */
final class PdfTextTools extends JPanel {
    private static final int MATCH_LIMIT = 5000;
    private static final Color FOUND_COLOR = new Color(255, 174, 36, 112);
    private static final Color SELECTION_COLOR = new Color(70, 145, 255, 120);

    private final IntSupplier currentPage;
    private final BiConsumer<Integer, Box> reveal;
    private final Runnable repaintPages;
    private final Runnable focusPage;
    private final PdfTextDocument document;
    private final PdfFindBar bar;
    private final JButton recognize = new JButton();
    private final Timer debounce = new Timer(210, event -> search(1));
    private final LatestSwingRequest<List<Match>> request = new LatestSwingRequest<>();

    private List<Match> matches = List.of();
    private int matchIndex = -1;
    private int searchedRevision = -1;
    private boolean searching;
    private int requestedStep = 1;
    private PagePoint dragStart;
    private PagePoint dragEnd;
    private Range selection;
    private List<Box> selectedBoxes = List.of();
    private List<Box> matchBoxes = List.of();
    private SpeechRequest speechRequest;

    PdfTextTools(IntSupplier currentPage, BiConsumer<Integer, Box> reveal, Runnable repaintPages, Runnable focusPage,
                 PdfOcrCache cache) {
        super(new WrapLayout(FlowLayout.LEFT, 5, 4));
        this.currentPage = currentPage;
        this.reveal = reveal;
        this.repaintPages = repaintPages;
        this.focusPage = focusPage;
        document = new PdfTextDocument(this::textChanged, cache);
        bar = new PdfFindBar(ThemePalette.byId(null), this::search, this::queryChanged, this::hideFind);
        recognize.addActionListener(event -> {
            if (document.scanning()) document.stopRecognition();
            else document.recognizeAll();
        });
        add(bar);
        add(recognize);
        debounce.setRepeats(false);
        setOpaque(false);
        setVisible(false);
        updateStatus();
    }

    void open(PdfSource.Session file, int pages) {
        document.open(file, pages);
    }

    void close() {
        cancelSpeechText();
        document.close();
        clearSelection();
        clearFind();
    }

    NoteSelection noteSelection() {
        if (selection == null || dragStart == null || selectedBoxes.isEmpty()) return null;
        int page = dragStart.page();
        Page selectedPage = document.page(page);
        String text = PdfTextSelection.text(selectedPage, selection).strip();
        if (text.isEmpty()) return null;
        if (text.length() > Highlight.MAX_PDF_QUOTE_LENGTH) {
            throw new IllegalArgumentException("Выделите фрагмент поменьше.");
        }
        String identity = document.fingerprint();
        if (identity == null) throw new IllegalArgumentException("Не удалось проверить версию PDF для заметки.");
        return new NoteSelection(text, PdfPageNotes.anchor(page, identity, selectedPage, selection));
    }

    void readSpeechText(Consumer<SpeechText> onReady) {
        if (selection != null && dragStart != null) {
            String selected = PdfTextSelection.text(document.page(dragStart.page()), selection).strip();
            if (!selected.isEmpty()) {
                onReady.accept(new SpeechText(selected, true, ""));
                return;
            }
        }
        speechRequest = new SpeechRequest(currentPage.getAsInt(), onReady);
        document.load();
        finishSpeechText();
    }

    boolean cancelSpeechText() {
        boolean pending = speechRequest != null;
        speechRequest = null;
        return pending;
    }

    private void finishSpeechText() {
        if (speechRequest == null || document.loading()) return;
        SpeechRequest request = speechRequest;
        speechRequest = null;
        Page page = document.page(request.page());
        if (page != null && !document.restricted() && !page.text().isBlank()) {
            request.onReady().accept(new SpeechText(page.text(), false, ""));
            return;
        }
        String status = document.status();
        if (status.isEmpty()) {
            status = document.canRecognize()
                    ? "На странице нет распознанного текста. В меню «Найти в PDF» запустите распознавание скана."
                    : "На этой странице PDF нет текста для озвучивания.";
        }
        request.onReady().accept(new SpeechText("", false, status));
    }

    void clearSelection() {
        dragStart = dragEnd = null;
        selection = null;
        selectedBoxes = List.of();
        repaintPages.run();
    }

    void showFind() {
        setVisible(true);
        document.load();
        updateStatus();
        SwingUtilities.invokeLater(() -> {
            if (isShowing()) bar.focusField();
        });
    }

    void applyTheme(ThemePalette theme) {
        bar.applyTheme(theme);
        ModernUiFactory.styleFlatButton(recognize, theme);
    }

    void install(JComponent surface, Function<Point, PagePoint> locate) {
        var drag = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) {
                if (!SwingUtilities.isLeftMouseButton(event)) return;
                dragStart = locate.apply(event.getPoint());
                dragEnd = null;
                selection = null;
                selectedBoxes = List.of();
                surface.requestFocusInWindow();
                repaintPages.run();
            }

            @Override public void mouseDragged(MouseEvent event) {
                if (dragStart == null || (event.getModifiersEx() & InputEvent.BUTTON1_DOWN_MASK) == 0) return;
                PagePoint end = locate.apply(event.getPoint());
                if (end == null || dragStart.page() != end.page()) return;
                dragEnd = end;
                if (document.page(end.page()) == null || document.page(end.page()).text().isBlank()) {
                    document.prioritize(end.page());
                }
                updateSelection();
            }
        };
        surface.addMouseListener(drag);
        surface.addMouseMotionListener(drag);
        surface.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK), "copyPdfText");
        surface.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_C, InputEvent.META_DOWN_MASK), "copyPdfText");
        surface.getActionMap().put("copyPdfText", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                copySelection();
            }
        });
    }

    void paintHighlights(Graphics graphics, int page, Rectangle bounds) {
        if (matchIndex >= 0 && matches.get(matchIndex).page() == page) {
            paintBoxes(graphics, bounds, matchBoxes, FOUND_COLOR);
        }
        if (dragStart != null && dragStart.page() == page) {
            paintBoxes(graphics, bounds, selectedBoxes, SELECTION_COLOR);
        }
    }

    static void paintBoxes(Graphics graphics, Rectangle bounds, List<Box> boxes, Color color) {
        if (boxes.isEmpty()) return;
        Graphics highlight = graphics.create();
        try {
            highlight.clipRect(bounds.x, bounds.y, bounds.width, bounds.height);
            highlight.setColor(color);
            for (Box box : boxes) {
                Rectangle area = pixels(box, bounds);
                highlight.fillRect(area.x, area.y, area.width, area.height);
            }
        } finally {
            highlight.dispose();
        }
    }

    static Rectangle pixels(Box box, Rectangle sheet) {
        int x = (int) Math.floor(box.x() * sheet.width);
        int y = (int) Math.floor(box.y() * sheet.height);
        int right = (int) Math.ceil((box.x() + box.width()) * sheet.width);
        int bottom = (int) Math.ceil((box.y() + box.height()) * sheet.height);
        return new Rectangle(sheet.x + x, sheet.y + y, right - x, bottom - y);
    }

    private void updateSelection() {
        if (dragStart == null || dragEnd == null) return;
        Page page = document.page(dragStart.page());
        if (page == null) return;
        int start = PdfTextSelection.caret(page, dragStart.x(), dragStart.y());
        int end = PdfTextSelection.caret(page, dragEnd.x(), dragEnd.y());
        selection = PdfTextSelection.between(start, end);
        selectedBoxes = PdfTextSelection.boxes(page, selection);
        repaintPages.run();
    }

    private void copySelection() {
        if (selection == null || GraphicsEnvironment.isHeadless()) return;
        String text = PdfTextSelection.text(document.page(dragStart.page()), selection);
        if (text.isEmpty()) return;
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
        } catch (IllegalStateException | SecurityException ex) {
            bar.setStatus("Не удалось скопировать текст");
        }
    }

    private void hideFind() {
        clearFind();
        focusPage.run();
    }

    private void clearFind() {
        setVisible(false);
        bar.clearQuery();
        queryChanged();
    }

    private void queryChanged() {
        debounce.stop();
        request.cancel();
        searchedRevision = -1;
        searching = false;
        matchIndex = -1;
        matches = List.of();
        matchBoxes = List.of();
        if (isVisible() && !bar.query().isBlank()) debounce.restart();
        updateStatus();
        repaintPages.run();
    }

    private void textChanged() {
        updateSelection();
        if (isVisible() && document.ready() && !document.restricted() && !searching
                && document.revision() != searchedRevision && !bar.query().isBlank()) {
            search(requestedStep);
        }
        updateStatus();
        finishSpeechText();
    }

    private void search(int direction) {
        debounce.stop();
        Pattern pattern = PdfTextSelection.query(bar.query());
        if (pattern == null || document.restricted()) return;
        requestedStep = direction;
        if (!document.ready()) {
            document.load();
            return;
        }
        if (searchedRevision == document.revision()) {
            if (!searching && !matches.isEmpty()) {
                int size = Math.min(matches.size(), MATCH_LIMIT);
                selectMatch(Math.floorMod(matchIndex + direction, size));
            }
            return;
        }
        searchedRevision = document.revision();
        List<Page> pages = document.snapshot();
        searching = true;
        updateStatus();
        request.start(() -> find(pages, pattern), result -> {
            Match previous = matchIndex < 0 ? null : matches.get(matchIndex);
            searching = false;
            matches = result;
            matchIndex = -1;
            matchBoxes = List.of();
            int previousIndex = previous == null ? -1 : matches.indexOf(previous);
            if (previousIndex >= 0 && previousIndex < MATCH_LIMIT) {
                highlightMatch(previousIndex);
                updateStatus();
            } else if (matches.isEmpty()) {
                updateStatus();
                repaintPages.run();
            } else {
                selectMatch(firstMatch(currentPage.getAsInt(), requestedStep));
            }
            if (document.revision() != searchedRevision) search(requestedStep);
        }, error -> {
            searching = false;
            bar.setStatus("Не удалось выполнить поиск");
        });
    }

    private static List<Match> find(List<Page> pages, Pattern pattern) throws InterruptedException {
        var found = new ArrayList<Match>();
        for (int page = 0; page < pages.size() && found.size() <= MATCH_LIMIT; page++) {
            if (Thread.interrupted()) throw new InterruptedException();
            for (Range range : PdfTextSelection.find(pages.get(page), pattern, MATCH_LIMIT + 1 - found.size())) {
                found.add(new Match(page, range));
            }
        }
        return found;
    }

    private int firstMatch(int page, int direction) {
        int last = Math.min(matches.size(), MATCH_LIMIT) - 1;
        if (direction > 0) {
            for (int i = 0; i <= last; i++) {
                if (matches.get(i).page() >= page) return i;
            }
            return 0;
        }
        for (int i = last; i >= 0; i--) {
            if (matches.get(i).page() <= page) return i;
        }
        return last;
    }

    private void selectMatch(int index) {
        Match match = highlightMatch(index);
        reveal.accept(match.page(), matchBoxes.isEmpty() ? null : matchBoxes.get(0));
        repaintPages.run();
        updateStatus();
    }

    private Match highlightMatch(int index) {
        matchIndex = index;
        Match match = matches.get(index);
        matchBoxes = PdfTextSelection.boxes(document.page(match.page()), match.range());
        return match;
    }

    private void updateStatus() {
        boolean ocr = document.scanning();
        String button = ocr ? "Остановить распознавание"
                : document.hasRecognizedPages() ? "Продолжить распознавание" : "Распознать скан";
        recognize.setText(button);
        recognize.getAccessibleContext().setAccessibleName(button);
        recognize.setVisible(ocr || document.canRecognize());
        bar.setNavigationEnabled(!searching && matches.size() > 1);
        String status = document.status();
        if (ocr && !matches.isEmpty()) status += "  ·  Найдено " + Math.min(matches.size(), MATCH_LIMIT)
                + (matches.size() > MATCH_LIMIT ? "+" : "");
        if (status.isEmpty()) {
            if (searching) status = "Ищу…";
            else if (matchIndex >= 0) {
                status = (matchIndex + 1) + " / " + Math.min(matches.size(), MATCH_LIMIT)
                        + (matches.size() > MATCH_LIMIT ? "+" : "");
            } else if (searchedRevision >= 0) status = "Совпадений нет";
        }
        if (document.cacheFailed()) {
            status += (status.isEmpty() ? "" : "  ·  ") + "Кэш OCR недоступен";
        }
        bar.setStatus(status);
    }

    record PagePoint(int page, double x, double y) {
        static PagePoint at(int page, Point point, Rectangle bounds) {
            return bounds.contains(point) ? new PagePoint(page, (point.x - bounds.x) / (double) bounds.width,
                    (point.y - bounds.y) / (double) bounds.height) : null;
        }
    }

    record NoteSelection(String text, PdfNoteAnchor anchor) {}

    record SpeechText(String text, boolean selection, String status) {}

    private record SpeechRequest(int page, Consumer<SpeechText> onReady) {}

    private record Match(int page, Range range) {}
}
