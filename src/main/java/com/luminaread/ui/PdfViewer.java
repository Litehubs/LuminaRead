package com.luminaread.ui;

import com.luminaread.parser.PdfPages;
import com.luminaread.util.WeightedCache;
import com.luminaread.util.WrapLayout;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JScrollBar;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagLayout;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.IntConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Displays one PDF page and only requests thumbnails for the visible rows. Lives on the EDT. */
final class PdfViewer extends JPanel {
    private static final Logger LOG = Logger.getLogger(PdfViewer.class.getName());
    private static final int PAGE_EDGE = 2400;
    private static final int PAGE_PADDING = 16;
    private static final int MAX_DISPLAY_EDGE = 8192;

    private final IntConsumer onPageChanged;
    private final JLabel sheet = new JLabel("", SwingConstants.CENTER);
    private final JPanel canvas = new JPanel(new GridBagLayout());
    private final JScrollPane pageScroll = new JScrollPane(canvas);
    private final JLabel position = new JLabel();
    private final JLabel scaleLabel = new JLabel("Масштаб");
    private final JComboBox<Zoom> scale = new JComboBox<>(Zoom.values());
    private final JButton retry = new JButton("Повторить");
    private final JPanel toolbar = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 4));
    private final PdfThumbnails thumbnails;
    private final LatestSwingRequest<BufferedImage> pageRequest = new LatestSwingRequest<>();
    private final Timer pageTimer = new Timer(60, event -> loadPage());
    private WeightedCache<Integer, BufferedImage> pageCache;

    private Path source;
    private int pageCount;
    private int page = -1;
    private boolean thumbnailsVisible;
    private BufferedImage image;

    PdfViewer(IntConsumer onPageChanged) {
        super(new BorderLayout());
        this.onPageChanged = Objects.requireNonNull(onPageChanged);
        thumbnails = new PdfThumbnails(onPageChanged);
        sheet.setFocusable(true);
        sheet.setFont(ModernUiFactory.uiFont(Font.PLAIN, 14));
        sheet.getAccessibleContext().setAccessibleName("Страница PDF");
        canvas.setBorder(BorderFactory.createEmptyBorder(PAGE_PADDING, PAGE_PADDING, PAGE_PADDING, PAGE_PADDING));
        canvas.add(sheet);
        FocusCue.follow(sheet, pageScroll);
        pageScroll.getVerticalScrollBar().setUnitIncrement(36);
        pageScroll.getHorizontalScrollBar().setUnitIncrement(36);
        bindScroll(KeyEvent.VK_UP, 0, pageScroll.getVerticalScrollBar(), -1);
        bindScroll(KeyEvent.VK_DOWN, 0, pageScroll.getVerticalScrollBar(), 1);
        bindScroll(KeyEvent.VK_LEFT, InputEvent.SHIFT_DOWN_MASK, pageScroll.getHorizontalScrollBar(), -1);
        bindScroll(KeyEvent.VK_RIGHT, InputEvent.SHIFT_DOWN_MASK, pageScroll.getHorizontalScrollBar(), 1);
        pageScroll.getViewport().addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) {
                sizePage();
            }
        });

        scale.getAccessibleContext().setAccessibleName("Масштаб PDF");
        scale.setToolTipText("Проценты относительно ширины области просмотра");
        scaleLabel.setLabelFor(scale);
        scale.addActionListener(event -> sizePage());
        position.getAccessibleContext().setAccessibleName("Номер страницы PDF");
        position.setFont(ModernUiFactory.uiFont(Font.BOLD, 13));
        retry.setVisible(false);
        retry.addActionListener(event -> loadPage());
        toolbar.add(position);
        toolbar.add(scaleLabel);
        toolbar.add(scale);
        toolbar.add(retry);

        pageTimer.setRepeats(false);
        add(toolbar, BorderLayout.NORTH);
        add(thumbnails, BorderLayout.WEST);
        add(pageScroll, BorderLayout.CENTER);
        applyTheme(ThemePalette.byId(null));
    }

    void open(Path path, int pages, int initialPage) {
        if (pages < 1) throw new IllegalArgumentException("У PDF нет страниц");
        close();
        source = Objects.requireNonNull(path);
        pageCount = pages;
        pageCache = new WeightedCache<>(2, 36L * 1024 * 1024);
        thumbnails.open(path, pages);
        setThumbnailsVisible(thumbnailsVisible);
        showPage(initialPage);
    }

    void showPage(int target) {
        if (source == null) return;
        int next = Math.max(0, Math.min(pageCount - 1, target));
        if (next == page) return;
        page = next;
        pageRequest.cancel();
        pageTimer.stop();
        retry.setVisible(false);
        position.setText((page + 1) + " / " + pageCount);
        pageScroll.getViewport().setViewPosition(new Point());
        thumbnails.select(page);

        BufferedImage cached = pageCache.get(page);
        if (cached != null) {
            displayPage(cached);
        } else {
            showMessage("Загрузка страницы…");
            pageTimer.restart();
        }
    }

    void navigate(int step) {
        if (source == null) return;
        int target = (int) Math.max(0, Math.min(pageCount - 1L, (long) page + step));
        if (target != page) onPageChanged.accept(target);
    }

    void toggleThumbnails() {
        setThumbnailsVisible(!thumbnailsVisible);
    }

    void setThumbnailsVisible(boolean visible) {
        thumbnailsVisible = visible;
        thumbnails.setVisible(visible && source != null);
        if (thumbnails.isVisible()) thumbnails.select(page);
        revalidate();
        repaint();
    }

    void focusPage() {
        sheet.requestFocusInWindow();
    }

    Rectangle pageViewportBounds(Component ancestor) {
        return SwingUtilities.convertRectangle(pageScroll, pageScroll.getViewport().getBounds(), ancestor);
    }

    private void bindScroll(int key, int modifiers, JScrollBar bar, int direction) {
        KeyStroke stroke = KeyStroke.getKeyStroke(key, modifiers);
        sheet.getInputMap().put(stroke, stroke);
        sheet.getActionMap().put(stroke, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                bar.setValue(bar.getValue() + direction * bar.getUnitIncrement(direction));
            }
        });
    }

    void applyTheme(ThemePalette theme) {
        toolbar.setBackground(theme.getSurface());
        toolbar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, theme.getBorder()));
        canvas.setBackground(theme.getBackdrop());
        pageScroll.setBackground(theme.getBackdrop());
        pageScroll.setBorder(FocusCue.border(null, theme.getTextPrimary(), sheet));
        pageScroll.getViewport().setBackground(theme.getBackdrop());
        ModernUiFactory.styleScrollPane(pageScroll, theme);
        sheet.setForeground(theme.getTextPrimary());
        position.setForeground(theme.getTextPrimary());
        scaleLabel.setForeground(theme.getTextPrimary());
        thumbnails.applyTheme(theme);
        ModernUiFactory.styleComboBox(scale, theme);
        ModernUiFactory.styleFlatButton(retry, theme);
    }

    void close() {
        source = null;
        page = -1;
        pageCount = 0;
        pageTimer.stop();
        pageRequest.cancel();
        thumbnails.close();
        pageCache = null;
        position.setText("");
        retry.setVisible(false);
        showMessage("");
    }

    private void loadPage() {
        if (source == null || page < 0) return;
        Path file = source;
        int index = page;
        retry.setVisible(false);
        showMessage("Загрузка страницы…");
        pageRequest.start(() -> PdfPages.render(file, index, PAGE_EDGE), result -> {
            pageCache.put(index, result, PdfPageIcon.bytes(result));
            displayPage(result);
        }, error -> {
            LOG.log(Level.WARNING, "Не удалось отобразить страницу PDF", error);
            showMessage("Не удалось отобразить страницу " + (index + 1));
            retry.setVisible(true);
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
        sizePage();
    }

    private void sizePage() {
        if (image == null) return;
        Dimension extent = pageScroll.getViewport().getExtentSize();
        int width = Math.max(1, extent.width - 2 * PAGE_PADDING);
        int height = Math.max(1, extent.height - 2 * PAGE_PADDING);
        double factor = (double) width / image.getWidth();
        Zoom zoom = (Zoom) scale.getSelectedItem();
        if (zoom == Zoom.PAGE) factor = Math.min(factor, (double) height / image.getHeight());
        else if (zoom != null) factor *= zoom.factor;
        factor = Math.min(factor, (double) MAX_DISPLAY_EDGE / Math.max(image.getWidth(), image.getHeight()));
        PdfPageIcon icon = PdfPageIcon.scaled(image, factor);
        if (!icon.equals(sheet.getIcon())) sheet.setIcon(icon);
    }

    private enum Zoom {
        PAGE("По странице", 1), WIDTH("По ширине", 1),
        SMALL("75%", 0.75), LARGE("125%", 1.25), LARGER("150%", 1.5), DOUBLE("200%", 2);

        private final String label;
        private final double factor;

        Zoom(String label, double factor) {
            this.label = label;
            this.factor = factor;
        }

        @Override public String toString() { return label; }
    }

}
