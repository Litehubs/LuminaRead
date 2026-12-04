package com.luminaread.ui;

import com.luminaread.parser.PdfPages;
import com.luminaread.parser.PdfPages.PageSize;
import com.luminaread.parser.PdfTextLayer.Box;
import com.luminaread.service.PdfSource;

import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Timer;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.image.BufferedImage;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Scrollable PDF pages. Layout and cached images belong to the Swing event thread. */
final class PdfPageStrip extends JScrollPane {
    private static final Logger LOG = Logger.getLogger(PdfPageStrip.class.getName());
    private static final int PIXEL_BUDGET = 20_000_000;

    private final IntConsumer onScroll;
    private final Consumer<Boolean> showRetry;
    private final PdfTextTools textTools;
    private final PdfPageNotes notes;
    private final Canvas canvas = new Canvas();
    private final LatestSwingRequest<List<PageSize>> sizeRequest = new LatestSwingRequest<>();
    private final LatestSwingRequest<BufferedImage> renderRequest = new LatestSwingRequest<>();
    private final Timer renderTimer = new Timer(70, event -> renderVisiblePage());
    private final Map<Integer, BufferedImage> images = new HashMap<>();
    private final BitSet failedPages = new BitSet();

    private PdfSource.Session source;
    private int count;
    private int page;
    private List<PageSize> sizes = List.of();
    private PdfStripLayout layout;
    private boolean fitPage = true;
    private double zoom = 1;
    private boolean positioning;
    private int viewY;
    private int layoutWidth;
    private int layoutHeight;
    private int rendering = -1;
    private boolean sizeFailed;
    private Anchor pendingMatch;

    PdfPageStrip(IntConsumer onScroll, Consumer<Boolean> showRetry, PdfTextTools textTools, PdfPageNotes notes) {
        super(VERTICAL_SCROLLBAR_ALWAYS, HORIZONTAL_SCROLLBAR_AS_NEEDED);
        this.onScroll = onScroll;
        this.showRetry = showRetry;
        this.textTools = textTools;
        this.notes = notes;
        getAccessibleContext().setAccessibleName("Область непрерывного просмотра PDF");
        setViewportView(canvas);
        canvas.setFont(ModernUiFactory.uiFont(Font.PLAIN, 14));
        canvas.setFocusable(true);
        canvas.getAccessibleContext().setAccessibleName("Страницы PDF");
        textTools.install(canvas, this::locateText);
        FocusCue.follow(canvas, this);
        getVerticalScrollBar().setUnitIncrement(36);
        getHorizontalScrollBar().setUnitIncrement(36);
        getViewport().addChangeListener(event -> viewportChanged());
        addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) {
                if (layoutWidth != getWidth() || layoutHeight != getHeight()) relayout();
            }
        });
        renderTimer.setRepeats(false);
    }

    JPanel pageCanvas() {
        return canvas;
    }

    void open(PdfSource.Session file, int pages, int initialPage) {
        close();
        source = file;
        count = pages;
        page = initialPage;
        loadSizes();
    }

    void close() {
        source = null;
        sizes = List.of();
        layout = null;
        pendingMatch = null;
        sizeFailed = false;
        failedPages.clear();
        images.clear();
        sizeRequest.cancel();
        cancelRender();
        canvas.setPreferredSize(new Dimension());
        getViewport().setViewPosition(new Point());
        canvas.repaint();
    }

    void showPage(int index) {
        page = index;
        pendingMatch = null;
        position(null);
    }

    void reveal(Box box) {
        var anchor = new Anchor(box.x() + box.width() / 2, box.y() + box.height() / 2);
        if (layout == null) pendingMatch = anchor;
        else position(anchor);
    }

    private void position(Anchor anchor) {
        if (layout == null) return;
        positioning = true;
        try {
            moveViewport(anchor);
        } finally {
            positioning = false;
        }
        updateVisiblePages();
    }

    private PdfTextTools.PagePoint locateText(Point point) {
        if (layout == null) return null;
        int index = layout.pageAt(point.y);
        if (!images.containsKey(index)) return null;
        return PdfTextTools.PagePoint.at(index, point, layout.bounds(index, canvas.getWidth()));
    }

    void setScale(boolean fitPage, double zoom) {
        if (this.fitPage == fitPage && this.zoom == zoom) return;
        this.fitPage = fitPage;
        this.zoom = zoom;
        relayout();
    }

    boolean wouldMagnify(double factor) {
        return layout != null && (int) (pageAreaWidth() * factor) > layout.bounds(page, canvas.getWidth()).width;
    }

    void retry() {
        if (source == null) return;
        if (sizeFailed) {
            loadSizes();
        } else if (layout != null) {
            // Retry failed pages currently on screen, even if a different page is the reading position.
            Rectangle visible = getViewport().getViewRect();
            failedPages.clear(layout.pageAt(visible.y), layout.pageAt(visible.y + visible.height - 1) + 1);
            updateVisiblePages();
        }
    }

    void applyTheme(ThemePalette theme) {
        setBackground(theme.getBackdrop());
        getViewport().setBackground(theme.getBackdrop());
        setBorder(FocusCue.border(null, theme.getTextPrimary(), canvas));
        ModernUiFactory.styleScrollPane(this, theme);
        canvas.setBackground(theme.getBackdrop());
        canvas.setForeground(theme.getTextPrimary());
        canvas.repaint();
    }

    private void loadSizes() {
        PdfSource.Session file = source;
        int pages = count;
        sizeFailed = false;
        showRetry.accept(false);
        canvas.repaint();
        sizeRequest.start(() -> file.sizes(pages), result -> {
            sizes = result;
            relayout();
        }, error -> {
            LOG.log(Level.WARNING, "Не удалось получить размеры страниц PDF", error);
            sizeFailed = true;
            showRetry.accept(true);
            canvas.repaint();
        });
    }

    private void relayout() {
        if (sizes.isEmpty() || getWidth() <= 0 || getHeight() <= 0) return;
        Rectangle visible = getViewport().getViewRect();
        Anchor anchor = pendingMatch;
        if (anchor == null && layout != null && !visible.isEmpty()) anchor = anchor(visible);
        pendingMatch = null;
        layoutWidth = getWidth();
        layoutHeight = getHeight();
        var insets = getInsets();
        int height = Math.max(1, layoutHeight - insets.top - insets.bottom - 2 * PdfStripLayout.GAP);
        layout = new PdfStripLayout(sizes, pageAreaWidth(), height, fitPage, zoom);
        positioning = true;
        try {
            canvas.setPreferredSize(layout.size());
            doLayout();
            getViewport().doLayout();
            moveViewport(anchor);
        } finally {
            positioning = false;
        }
        updateVisiblePages();
        canvas.repaint();
    }

    private int pageAreaWidth() {
        var insets = getInsets();
        return Math.max(1, getWidth() - insets.left - insets.right
                - getVerticalScrollBar().getPreferredSize().width - 2 * PdfStripLayout.GAP);
    }

    private Anchor anchor(Rectangle visible) {
        Rectangle sheet = layout.bounds(page, canvas.getWidth());
        return new Anchor(fraction(visible.getCenterX(), sheet.x, sheet.width),
                fraction(visible.getCenterY(), sheet.y, sheet.height));
    }

    private void moveViewport(Anchor anchor) {
        var viewport = getViewport();
        Dimension extent = viewport.getExtentSize();
        Rectangle sheet = layout.bounds(page, canvas.getWidth());
        double x = anchor == null ? sheet.getCenterX() : sheet.x + anchor.x() * sheet.width;
        double y;
        if (anchor != null) {
            y = sheet.y + anchor.y() * sheet.height - extent.height / 2.0;
        } else {
            y = Math.min(sheet.getCenterY() - extent.height / 2.0, sheet.y - PdfStripLayout.GAP);
        }
        viewport.setViewPosition(new Point(
                offset(x - extent.width / 2.0, canvas.getWidth() - extent.width),
                offset(y, canvas.getHeight() - extent.height)));
        viewY = viewport.getViewPosition().y;
    }

    private static int offset(double value, int limit) {
        return Math.max(0, Math.min((int) Math.round(value), limit));
    }

    private static double fraction(double point, int start, int length) {
        return Math.max(0, Math.min(1, (point - start) / length));
    }

    private void viewportChanged() {
        if (layout == null || positioning || layoutWidth != getWidth() || layoutHeight != getHeight()) return;
        Rectangle visible = getViewport().getViewRect();
        if (visible.y != viewY && !visible.isEmpty()) {
            viewY = visible.y;
            int current = readingPage(visible);
            if (current != page) {
                page = current;
                onScroll.accept(page);
            }
        }
        updateVisiblePages();
    }

    private int readingPage(Rectangle visible) {
        if (visible.y == 0) return 0;
        if (visible.y + visible.height >= canvas.getHeight()) return count - 1;
        return layout.pageAt((int) visible.getCenterY());
    }

    private void updateVisiblePages() {
        Rectangle visible = getViewport().getViewRect();
        if (layout == null || visible.isEmpty()) return;
        int first = layout.pageAt(visible.y);
        int last = layout.pageAt(visible.y + visible.height - 1);
        int pixelsPerPage = PIXEL_BUDGET / (last - first + 1);
        boolean removed = images.entrySet().removeIf(entry -> entry.getKey() < first || entry.getKey() > last
                || (long) entry.getValue().getWidth() * entry.getValue().getHeight() > pixelsPerPage);
        int failed = failedPages.nextSetBit(first);
        showRetry.accept(failed >= 0 && failed <= last);
        if (rendering >= 0 && (rendering < first || rendering > last)) cancelRender();
        // Let rapid scrolling settle before starting another PDF worker process.
        if (rendering < 0 && nextPage(first, last) >= 0) renderTimer.restart();
        if (removed) canvas.repaint();
    }

    private void renderVisiblePage() {
        Rectangle visible = getViewport().getViewRect();
        if (layout == null || visible.isEmpty()) return;
        int first = layout.pageAt(visible.y);
        int last = layout.pageAt(visible.y + visible.height - 1);
        int next = nextPage(first, last);
        if (next < 0) return;
        int edge = Math.min(PdfPages.MAX_EDGE, (int) Math.sqrt(PIXEL_BUDGET / (last - first + 1)));
        PdfSource.Session file = source;
        rendering = next;
        renderRequest.start(() -> file.render(next, edge), image -> {
            images.put(next, image);
            renderFinished();
        }, error -> {
            LOG.log(Level.WARNING, "Не удалось отобразить страницу PDF", error);
            failedPages.set(next);
            renderFinished();
        });
    }

    private void renderFinished() {
        rendering = -1;
        updateVisiblePages();
        canvas.repaint();
    }

    private int nextPage(int first, int last) {
        if (page >= first && page <= last && needsImage(page)) return page;
        for (int candidate = first; candidate <= last; candidate++) {
            if (needsImage(candidate)) return candidate;
        }
        return -1;
    }

    private boolean needsImage(int index) {
        return !images.containsKey(index) && !failedPages.get(index);
    }

    private void cancelRender() {
        renderTimer.stop();
        renderRequest.cancel();
        rendering = -1;
    }

    private record Anchor(double x, double y) {}

    private final class Canvas extends JPanel {
        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            if (source == null) return;
            if (layout == null) {
                message(graphics, getVisibleRect(), sizeFailed ? "Не удалось подготовить прокрутку PDF"
                        : "Подготовка страниц PDF…", getForeground());
                return;
            }
            Rectangle clip = graphics.getClipBounds();
            if (clip == null) clip = getVisibleRect();
            int first = layout.pageAt(clip.y);
            int last = layout.pageAt(clip.y + clip.height - 1);
            for (int index = first; index <= last; index++) {
                Rectangle bounds = layout.bounds(index, getWidth());
                if (!bounds.intersects(clip)) continue;
                BufferedImage image = images.get(index);
                if (image != null) {
                    new PdfPageIcon(image, bounds.width, bounds.height).paintIcon(this, graphics, bounds.x, bounds.y);
                    notes.paint(graphics, index, bounds);
                    textTools.paintHighlights(graphics, index, bounds);
                } else {
                    graphics.setColor(Color.WHITE);
                    graphics.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
                    String text = failedPages.get(index) ? "Не удалось отобразить страницу " : "Страница ";
                    message(graphics, bounds, text + (index + 1), Color.DARK_GRAY);
                }
            }
        }

        private void message(Graphics graphics, Rectangle area, String text, Color color) {
            var metrics = graphics.getFontMetrics();
            int width = metrics.stringWidth(text);
            if (width > area.width || metrics.getHeight() > area.height) return;
            graphics.setColor(color);
            graphics.drawString(text, area.x + (area.width - width) / 2,
                    area.y + (area.height - metrics.getHeight()) / 2 + metrics.getAscent());
        }
    }
}
