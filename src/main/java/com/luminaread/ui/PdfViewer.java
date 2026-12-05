package com.luminaread.ui;

import com.luminaread.model.Highlight;
import com.luminaread.model.PdfNoteAnchor;
import com.luminaread.parser.PdfTextLayer.Box;
import com.luminaread.service.PdfOcrCache;
import com.luminaread.service.PdfSource;
import com.luminaread.util.WeightedCache;
import com.luminaread.util.WrapLayout;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Displays physical PDF pages and coordinates navigation across the two reading modes. */
final class PdfViewer extends JPanel {
    private static final Logger LOG = Logger.getLogger(PdfViewer.class.getName());
    private static final int PAGE_EDGE = 2400;
    private static final int PAGE_PADDING = 16;
    private static final int MAX_DISPLAY_EDGE = 8192;

    private final IntConsumer onPageChanged;
    private final JLabel sheet = new JLabel("", SwingConstants.CENTER) {
        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            if (getIcon() != null) {
                Rectangle bounds = sheetBounds();
                notes.paint(graphics, page, bounds);
                textTools.paintHighlights(graphics, page, bounds);
            }
        }
    };
    private final JPanel canvas = new JPanel(new GridBagLayout());
    private final JScrollPane pageScroll = new JScrollPane(canvas);
    private final JLabel pageLabel = new JLabel("Страница");
    private final JTextField pageNumber = new JTextField(4);
    private final JLabel pageTotal = new JLabel();
    private final JButton goToPage = new JButton("Перейти");
    private final JLabel pageInputError = new JLabel();
    private final JLabel noteStatus = new JLabel();
    private final JLabel scaleLabel = new JLabel("Масштаб");
    private final JComboBox<Zoom> scale = new JComboBox<>(Zoom.values());
    private final PdfZoomControls zoomControls = new PdfZoomControls(this::stepZoom);
    private final JCheckBox continuous = new JCheckBox("Вертикальная прокрутка");
    private final JButton find = new JButton("Найти в PDF");
    private final JButton retry = new JButton("Повторить");
    private final PdfTextTools textTools;
    private final PdfPageNotes notes;
    private final PdfPageStrip strip;
    private final JPanel toolbar = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 4));
    private final JPanel topControls = new JPanel(new BorderLayout());
    private final PdfThumbnails thumbnails;
    private final LatestSwingRequest<BufferedImage> pageRequest = new LatestSwingRequest<>();
    private final Timer pageTimer = new Timer(60, event -> loadPage());
    private WeightedCache<Integer, BufferedImage> pageCache;

    private PdfSource.Session source;
    private int pageCount;
    private int page = -1;
    private boolean thumbnailsVisible;
    private boolean zenMode;
    private BufferedImage image;
    private Box pendingMatch;

    PdfViewer(IntConsumer onPageChanged, PdfOcrCache cache) {
        super(new BorderLayout());
        this.onPageChanged = Objects.requireNonNull(onPageChanged);
        textTools = new PdfTextTools(() -> page, this::revealMatch, this::repaintPages, this::focusPage, cache);
        notes = new PdfPageNotes(this::repaintPages, this::revealNote, this::showNoteStatus);
        strip = new PdfPageStrip(this::pageScrolled, retry::setVisible, textTools, notes);
        thumbnails = new PdfThumbnails(onPageChanged);
        sheet.setFocusable(true);
        sheet.setFont(ModernUiFactory.uiFont(Font.PLAIN, 14));
        sheet.getAccessibleContext().setAccessibleName("Страница PDF");
        canvas.setBorder(BorderFactory.createEmptyBorder(PAGE_PADDING, PAGE_PADDING, PAGE_PADDING, PAGE_PADDING));
        canvas.add(sheet);
        textTools.install(sheet, point -> sheet.getIcon() == null ? null
                : PdfTextTools.PagePoint.at(page, point, sheetBounds()));
        FocusCue.follow(sheet, pageScroll);
        pageScroll.getVerticalScrollBar().setUnitIncrement(36);
        pageScroll.getHorizontalScrollBar().setUnitIncrement(36);
        bindPageTurn(sheet, "previousPdfPage", -1, KeyEvent.VK_LEFT, KeyEvent.VK_PAGE_UP);
        bindPageTurn(sheet, "nextPdfPage", 1, KeyEvent.VK_RIGHT, KeyEvent.VK_PAGE_DOWN, KeyEvent.VK_SPACE);
        bindScrollKeys(sheet, pageScroll);
        JComponent stripCanvas = strip.pageCanvas();
        bindPageTurn(stripCanvas, "previousPdfPage", -1, KeyEvent.VK_LEFT);
        bindPageTurn(stripCanvas, "nextPdfPage", 1, KeyEvent.VK_RIGHT);
        bindScrollKeys(stripCanvas, strip);
        bindScroll(stripCanvas, KeyEvent.VK_PAGE_UP, 0, strip.getVerticalScrollBar(), -1, true);
        bindScroll(stripCanvas, KeyEvent.VK_PAGE_DOWN, 0, strip.getVerticalScrollBar(), 1, true);
        bindScroll(stripCanvas, KeyEvent.VK_SPACE, 0, strip.getVerticalScrollBar(), 1, true);
        bindScroll(stripCanvas, KeyEvent.VK_SPACE, InputEvent.SHIFT_DOWN_MASK, strip.getVerticalScrollBar(), -1, true);
        pageScroll.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) {
                sizePage(true);
            }
        });

        pageLabel.setLabelFor(pageNumber);
        pageNumber.getAccessibleContext().setAccessibleName("Номер страницы PDF");
        pageNumber.setHorizontalAlignment(JTextField.RIGHT);
        pageNumber.setToolTipText("Введите номер страницы и нажмите Enter");
        pageNumber.setEnabled(false);
        pageNumber.addActionListener(event -> jumpToPage());
        pageNumber.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) {
                pageNumber.selectAll();
            }
        });
        pageNumber.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "resetPageNumber");
        pageNumber.getActionMap().put("resetPageNumber", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                updatePageNumber();
                focusPage();
            }
        });
        pageNumber.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { clearPageInputError(); }
            @Override public void removeUpdate(DocumentEvent event) { clearPageInputError(); }
            @Override public void changedUpdate(DocumentEvent event) { clearPageInputError(); }
        });
        pageTotal.getAccessibleContext().setAccessibleName("Всего страниц PDF");
        goToPage.getAccessibleContext().setAccessibleName("Перейти к странице PDF");
        goToPage.setEnabled(false);
        goToPage.addActionListener(event -> jumpToPage());
        pageInputError.setVisible(false);
        JPanel pageNavigation = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        pageNavigation.setOpaque(false);
        pageNavigation.add(pageLabel);
        pageNavigation.add(pageNumber);
        pageNavigation.add(pageTotal);
        pageNavigation.add(goToPage);

        scale.getAccessibleContext().setAccessibleName("Масштаб PDF");
        scale.setToolTipText("Проценты относительно ширины области просмотра");
        scaleLabel.setLabelFor(scale);
        scale.addActionListener(event -> updateZoom());
        continuous.setToolTipText("Показывать страницы PDF одну за другой");
        continuous.setEnabled(false);
        continuous.addActionListener(event -> changeMode());
        find.setEnabled(false);
        find.addActionListener(event -> focusFind());
        retry.setVisible(false);
        retry.addActionListener(event -> {
            if (isContinuous()) strip.retry();
            else loadPage();
        });
        JPanel scaleControls = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        scaleControls.setOpaque(false);
        scaleControls.add(scaleLabel);
        scaleControls.add(scale);
        scaleControls.add(zoomControls);
        toolbar.add(pageNavigation);
        toolbar.add(scaleControls);
        toolbar.add(continuous);
        toolbar.add(find);
        toolbar.add(retry);
        toolbar.add(pageInputError);
        noteStatus.setVisible(false);
        toolbar.add(noteStatus);
        topControls.add(toolbar, BorderLayout.NORTH);
        topControls.add(textTools, BorderLayout.SOUTH);
        textTools.setOpaque(true);

        pageTimer.setRepeats(false);
        add(topControls, BorderLayout.NORTH);
        add(thumbnails, BorderLayout.WEST);
        add(pageScroll, BorderLayout.CENTER);
        applyTheme(ThemePalette.byId(null));
    }

    void open(Path path, int pages, int initialPage) {
        if (pages < 1) throw new IllegalArgumentException("У PDF нет страниц");
        close();
        source = new PdfSource.Session(path);
        pageCount = pages;
        textTools.open(source, pages);
        notes.open(source, pages);
        find.setEnabled(true);
        pageTotal.setText("/ " + pageCount);
        pageNumber.setEnabled(true);
        goToPage.setEnabled(true);
        continuous.setEnabled(true);
        thumbnails.open(source, pages);
        setThumbnailsVisible(thumbnailsVisible);
        showActiveView();
        if (isContinuous()) {
            page = clampPage(initialPage);
            updatePageControls();
            strip.open(source, pages, page);
        } else {
            pageCache = new WeightedCache<>(2, 36L * 1024 * 1024);
            showPage(initialPage);
        }
        updateZoom();
    }

    void showPage(int target) {
        if (source == null) return;
        int next = clampPage(target);
        if (next == page) return;
        page = next;
        pendingMatch = null;
        textTools.clearSelection();
        updatePageControls();
        if (isContinuous()) {
            strip.showPage(page);
            return;
        }
        pageRequest.cancel();
        pageTimer.stop();
        retry.setVisible(false);
        pageScroll.getViewport().setViewPosition(new Point());

        BufferedImage cached = pageCache.get(page);
        if (cached != null) {
            displayPage(cached);
        } else {
            showMessage("Загрузка страницы…");
            pageTimer.restart();
        }
    }

    private int clampPage(int target) {
        return Math.max(0, Math.min(pageCount - 1, target));
    }

    private void updatePageControls() {
        updatePageNumber();
        thumbnails.select(page);
    }

    private void pageScrolled(int index) {
        page = index;
        updatePageControls();
        onPageChanged.accept(index);
    }

    boolean isContinuous() {
        return continuous.isSelected();
    }

    private void changeMode() {
        if (source == null) return;
        retry.setVisible(false);
        showActiveView();
        if (isContinuous()) {
            pageTimer.stop();
            pageRequest.cancel();
            pageCache = null;
            showMessage("");
            strip.open(source, pageCount, page);
        } else {
            strip.close();
            pageCache = new WeightedCache<>(2, 36L * 1024 * 1024);
            int current = page;
            page = -1;
            showPage(current);
        }
        updateZoom();
    }

    private void showActiveView() {
        JScrollPane active = isContinuous() ? strip : pageScroll;
        if (active.getParent() == this) return;
        remove(isContinuous() ? pageScroll : strip);
        add(active, BorderLayout.CENTER);
        revalidate();
        repaint();
    }

    private void updateZoom() {
        Zoom selected = (Zoom) scale.getSelectedItem();
        zoomControls.setStepEnabled(source != null && selected.ordinal() > Zoom.SMALL.ordinal(),
                source != null && selected != Zoom.DOUBLE);
        if (isContinuous()) strip.setScale(selected == Zoom.PAGE, selected.factor);
        else sizePage(true);
    }

    private void stepZoom(int step) {
        Zoom current = (Zoom) scale.getSelectedItem();
        if (current == Zoom.PAGE && step > 0) {
            scale.setSelectedItem(firstLargerZoom());
            return;
        }
        int target = current.ordinal() + step;
        if (target >= Zoom.SMALL.ordinal() && target <= Zoom.DOUBLE.ordinal()) scale.setSelectedIndex(target);
    }

    private Zoom firstLargerZoom() {
        for (Zoom candidate : new Zoom[]{Zoom.SMALL, Zoom.WIDTH}) {
            boolean larger = isContinuous() ? strip.wouldMagnify(candidate.factor)
                    : image != null && scaledPage(candidate).getIconWidth() > scaledPage(Zoom.PAGE).getIconWidth();
            if (larger) return candidate;
        }
        return Zoom.LARGE;
    }

    void navigate(int step) {
        if (source == null) return;
        int target = (int) Math.max(0, Math.min(pageCount - 1L, (long) page + step));
        if (target != page) onPageChanged.accept(target);
    }

    private void jumpToPage() {
        if (source == null) return;
        int number;
        try {
            number = Integer.parseInt(pageNumber.getText().strip());
        } catch (NumberFormatException ignored) {
            number = 0;
        }
        if (number < 1 || number > pageCount) {
            String message = "Введите номер страницы от 1 до " + pageCount;
            pageInputError.setText(message);
            pageInputError.setVisible(true);
            pageNumber.getAccessibleContext().setAccessibleDescription(message);
            pageNumber.requestFocusInWindow();
            pageNumber.selectAll();
            return;
        }
        if (number - 1 != page) onPageChanged.accept(number - 1);
        else if (isContinuous()) strip.showPage(page);
        updatePageNumber();
        focusPage();
    }

    private void updatePageNumber() {
        String number = page < 0 ? "" : Integer.toString(page + 1);
        if (!number.equals(pageNumber.getText())) pageNumber.setText(number);
        clearPageInputError();
    }

    private void clearPageInputError() {
        if (!pageInputError.isVisible()) return;
        pageInputError.setVisible(false);
        pageNumber.getAccessibleContext().setAccessibleDescription(null);
    }

    void toggleThumbnails() {
        setThumbnailsVisible(!thumbnailsVisible);
    }

    void setThumbnailsVisible(boolean visible) {
        thumbnailsVisible = visible;
        thumbnails.setVisible(visible && source != null && !zenMode);
        if (thumbnails.isVisible()) thumbnails.select(page);
        revalidate();
        repaint();
    }

    void setZenMode(boolean enabled) {
        zenMode = enabled;
        topControls.setVisible(!enabled);
        setThumbnailsVisible(thumbnailsVisible);
    }

    void focusPage() {
        (isContinuous() ? strip.pageCanvas() : sheet).requestFocusInWindow();
    }

    void focusFind() {
        if (source != null) textTools.showFind();
    }

    PdfTextTools.NoteSelection noteSelection() {
        return textTools.noteSelection();
    }

    void readSpeechText(Consumer<PdfTextTools.SpeechText> onReady) {
        textTools.readSpeechText(onReady);
    }

    boolean cancelSpeechText() {
        return textTools.cancelSpeechText();
    }

    void clearSelection() {
        textTools.clearSelection();
    }

    void showNotes(List<Highlight> saved, PdfNoteAnchor target) {
        notes.show(saved, target);
    }

    private void revealNote(int index, Box box) {
        if (index == page) revealMatch(index, box);
    }

    private void showNoteStatus(String message) {
        noteStatus.setText(message);
        noteStatus.setVisible(!message.isEmpty());
    }

    private void revealMatch(int index, Box box) {
        if (index != page) onPageChanged.accept(index);
        if (index != page || box == null) return;
        if (isContinuous()) {
            strip.reveal(box);
        } else {
            pendingMatch = box;
            revealSinglePage();
        }
    }

    private void revealSinglePage() {
        if (pendingMatch == null || sheet.getIcon() == null) return;
        sheet.scrollRectToVisible(PdfTextTools.pixels(pendingMatch, sheetBounds()));
        pendingMatch = null;
    }

    private Rectangle sheetBounds() {
        var icon = sheet.getIcon();
        int width = icon.getIconWidth();
        int height = icon.getIconHeight();
        return new Rectangle((sheet.getWidth() - width) / 2, (sheet.getHeight() - height) / 2, width, height);
    }

    private void repaintPages() {
        sheet.repaint();
        strip.pageCanvas().repaint();
    }

    Rectangle pageViewportBounds(Component ancestor) {
        JScrollPane viewport = isContinuous() ? strip : pageScroll;
        return SwingUtilities.convertRectangle(viewport, viewport.getViewport().getBounds(), ancestor);
    }

    private void bindPageTurn(JComponent target, String action, int step, int... keys) {
        // The focused page takes precedence over JScrollPane's ancestor scrolling bindings.
        for (int key : keys) {
            target.getInputMap().put(KeyStroke.getKeyStroke(key, 0), action);
        }
        target.getActionMap().put(action, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                navigate(step);
            }
        });
    }

    private static void bindScrollKeys(JComponent target, JScrollPane scroll) {
        bindScroll(target, KeyEvent.VK_UP, 0, scroll.getVerticalScrollBar(), -1, false);
        bindScroll(target, KeyEvent.VK_DOWN, 0, scroll.getVerticalScrollBar(), 1, false);
        bindScroll(target, KeyEvent.VK_LEFT, InputEvent.SHIFT_DOWN_MASK, scroll.getHorizontalScrollBar(), -1, false);
        bindScroll(target, KeyEvent.VK_RIGHT, InputEvent.SHIFT_DOWN_MASK, scroll.getHorizontalScrollBar(), 1, false);
    }

    private static void bindScroll(JComponent target, int key, int modifiers, JScrollBar bar, int direction,
                                   boolean block) {
        KeyStroke stroke = KeyStroke.getKeyStroke(key, modifiers);
        target.getInputMap().put(stroke, stroke);
        target.getActionMap().put(stroke, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                int amount = block ? bar.getBlockIncrement(direction) : bar.getUnitIncrement(direction);
                bar.setValue(bar.getValue() + direction * amount);
            }
        });
    }

    void applyTheme(ThemePalette theme) {
        toolbar.setBackground(theme.getSurface());
        textTools.setBackground(theme.getSurface());
        toolbar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, theme.getBorder()));
        canvas.setBackground(theme.getBackdrop());
        pageScroll.setBackground(theme.getBackdrop());
        pageScroll.setBorder(FocusCue.border(null, theme.getTextPrimary(), sheet));
        pageScroll.getViewport().setBackground(theme.getBackdrop());
        ModernUiFactory.styleScrollPane(pageScroll, theme);
        sheet.setForeground(theme.getTextPrimary());
        pageLabel.setForeground(theme.getTextPrimary());
        pageTotal.setForeground(theme.getTextPrimary());
        pageInputError.setForeground(theme.getTextPrimary());
        noteStatus.setForeground(theme.getTextPrimary());
        scaleLabel.setForeground(theme.getTextPrimary());
        thumbnails.applyTheme(theme);
        strip.applyTheme(theme);
        zoomControls.applyTheme(theme);
        textTools.applyTheme(theme);
        ModernUiFactory.styleTextField(pageNumber, theme);
        ModernUiFactory.styleComboBox(scale, theme);
        ModernUiFactory.styleCheckBox(continuous, theme);
        ModernUiFactory.styleFlatButton(find, theme);
        ModernUiFactory.styleFlatButton(goToPage, theme);
        ModernUiFactory.styleFlatButton(retry, theme);
    }

    void close() {
        source = null;
        page = -1;
        pageCount = 0;
        pageTimer.stop();
        pageRequest.cancel();
        textTools.close();
        notes.close();
        pendingMatch = null;
        thumbnails.close();
        strip.close();
        pageCache = null;
        pageTotal.setText("");
        pageNumber.setEnabled(false);
        goToPage.setEnabled(false);
        continuous.setEnabled(false);
        find.setEnabled(false);
        zoomControls.setStepEnabled(false, false);
        updatePageNumber();
        retry.setVisible(false);
        showMessage("");
    }

    private void loadPage() {
        if (source == null || page < 0) return;
        PdfSource.Session file = source;
        int index = page;
        retry.setVisible(false);
        showMessage("Загрузка страницы…");
        pageRequest.start(() -> file.render(index, PAGE_EDGE), result -> {
            pageCache.put(index, result, PdfPageIcon.bytes(result));
            displayPage(result);
        }, error -> {
            LOG.log(Level.WARNING, "Не удалось отобразить страницу PDF", error);
            showMessage(error instanceof PdfSource.Changed ? error.getMessage()
                    : "Не удалось отобразить страницу " + (index + 1));
            retry.setVisible(!(error instanceof PdfSource.Changed));
        });
    }

    private void showMessage(String text) {
        image = null;
        sheet.setIcon(null);
        sheet.setText(text);
    }

    private void displayPage(BufferedImage pageImage) {
        image = pageImage;
        sheet.setText(null);
        sizePage(false);
        revealSinglePage();
    }

    private void sizePage(boolean preserveAnchor) {
        if (image == null) return;
        PdfPageIcon icon = scaledPage((Zoom) scale.getSelectedItem());
        if (icon.equals(sheet.getIcon())) return;

        var viewport = pageScroll.getViewport();
        Rectangle visible = viewport.getViewRect();
        Rectangle previousSheet = preserveAnchor && sheet.getIcon() != null ? sheet.getBounds() : new Rectangle();
        sheet.setIcon(icon);
        // Resolve scrollbar visibility and the new sheet bounds before restoring the center.
        pageScroll.doLayout();
        viewport.doLayout();
        canvas.doLayout();
        if (previousSheet.isEmpty() || visible.isEmpty()) return;

        Rectangle newSheet = sheet.getBounds();
        Dimension extent = viewport.getExtentSize();
        Dimension content = viewport.getViewSize();
        viewport.setViewPosition(new Point(
                anchoredOffset(visible.getCenterX(), previousSheet.x, previousSheet.width,
                        newSheet.x, newSheet.width, extent.width, content.width),
                anchoredOffset(visible.getCenterY(), previousSheet.y, previousSheet.height,
                        newSheet.y, newSheet.height, extent.height, content.height)));
    }

    private PdfPageIcon scaledPage(Zoom zoom) {
        Insets insets = pageScroll.getInsets();
        int width = Math.max(1, pageScroll.getWidth() - insets.left - insets.right - 2 * PAGE_PADDING);
        int height = Math.max(1, pageScroll.getHeight() - insets.top - insets.bottom - 2 * PAGE_PADDING);
        double widthFactor = (double) width / image.getWidth();
        double limit = (double) MAX_DISPLAY_EDGE / Math.max(image.getWidth(), image.getHeight());
        if (zoom == Zoom.PAGE) {
            double fit = Math.min(widthFactor, (double) height / image.getHeight());
            return PdfPageIcon.scaled(image, Math.min(fit, limit));
        }

        double multiplier = zoom.factor;
        PdfPageIcon icon = PdfPageIcon.scaled(image, Math.min(widthFactor * multiplier, limit));
        // Base the scale on the available area while allowing for a vertical scrollbar.
        // Starting from the current extent would make the scale depend on the previous zoom.
        if (icon.getIconWidth() > width) height -= pageScroll.getHorizontalScrollBar().getPreferredSize().height;
        if (icon.getIconHeight() > height) {
            width = Math.max(1, width - pageScroll.getVerticalScrollBar().getPreferredSize().width);
            double factor = (double) width / image.getWidth() * multiplier;
            icon = PdfPageIcon.scaled(image, Math.min(factor, limit));
        }
        return icon;
    }

    private static int anchoredOffset(double oldCenter, int oldStart, int oldSize,
                                      int newStart, int newSize, int extent, int contentSize) {
        double fraction = Math.max(0, Math.min(1, (oldCenter - oldStart) / oldSize));
        int offset = (int) Math.round(newStart + fraction * newSize - extent / 2.0);
        return Math.max(0, Math.min(offset, contentSize - extent));
    }

    private enum Zoom {
        PAGE("По странице", 1), SMALL("75%", 0.75), WIDTH("По ширине", 1),
        LARGE("125%", 1.25), LARGER("150%", 1.5), DOUBLE("200%", 2);

        private final String label;
        private final double factor;

        Zoom(String label, double factor) {
            this.label = label;
            this.factor = factor;
        }

        @Override public String toString() { return label; }
    }

}
