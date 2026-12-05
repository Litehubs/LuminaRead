package com.luminaread.ui;

import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.event.ChangeListener;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.util.BitSet;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** Keeps page geometry while retaining raster images only around the viewport. */
final class MangaPageScroll implements AutoCloseable {
    static final int OFFSET_SCALE = 10_000;

    record Position(int page, int offset) {}

    private final JScrollPane scrollPane;
    private final JViewport viewport;
    private final MangaReaderCanvas canvas;
    private final MangaPageView[] pages;
    private final BiFunction<Integer, Consumer<BufferedImage>, Runnable> load;
    private final Consumer<Position> savePosition;
    private final IntFunction<String> pageError;
    private final Supplier<ThemePalette> theme;
    private final ChangeListener viewportListener = event -> viewportChanged();
    private final BitSet failed = new BitSet();
    private Dimension extent = new Dimension();
    private Position position;
    private int scrollY;
    private boolean layoutDirty = true;
    private boolean layingOut;
    private boolean refreshPending;
    private int loadingPage = -1;
    private Runnable cancelLoad;
    private long loadVersion;
    private boolean closed;

    MangaPageScroll(JScrollPane scrollPane, int count, Position position,
                       BiFunction<Integer, Runnable, MangaPageView> create,
                       BiFunction<Integer, Consumer<BufferedImage>, Runnable> load,
                       Consumer<Position> savePosition, IntFunction<String> pageError,
                       Supplier<ThemePalette> theme) {
        this.scrollPane = scrollPane;
        this.viewport = scrollPane.getViewport();
        this.canvas = (MangaReaderCanvas) viewport.getView();
        this.position = position;
        this.load = load;
        this.savePosition = savePosition;
        this.pageError = pageError;
        this.theme = theme;
        pages = new MangaPageView[count];
        for (int i = 0; i < count; i++) {
            int index = i;
            pages[i] = create.apply(index, () -> {
                failed.clear(index);
                scheduleRefresh();
            });
            canvas.add(pages[i]);
        }
        viewport.addChangeListener(viewportListener);
        scheduleRefresh();
    }

    private void viewportChanged() {
        if (layingOut || closed) return;
        int y = viewport.getViewPosition().y;
        if (!layoutDirty && extent.equals(viewport.getExtentSize()) && y != scrollY) {
            scrollY = y;
            int index = pageAt(y);
            MangaPageView page = pages[index];
            int offset = (int) ((long) (y - page.getY()) * OFFSET_SCALE / Math.max(1, page.getHeight()));
            position = new Position(index, Math.max(0, Math.min(offset, OFFSET_SCALE - 1)));
            savePosition.accept(position);
        }
        scheduleRefresh();
    }

    private void scheduleRefresh() {
        if (refreshPending || closed) return;
        refreshPending = true;
        SwingUtilities.invokeLater(this::refresh);
    }

    private void refresh() {
        refreshPending = false;
        if (closed) return;
        Dimension currentExtent = viewport.getExtentSize();
        if (currentExtent.width <= 0 || currentExtent.height <= 0) return;
        if (layoutDirty || !extent.equals(currentExtent)) layoutPages();

        int first = pageAt(scrollY);
        int last = pageAt(scrollY + extent.height - 1);
        int nearbyFirst = Math.max(0, first - 1);
        int nearbyLast = Math.min(pages.length - 1, last + 1);
        for (int i = 0; i < nearbyFirst; i++) pages[i].releaseImage();
        for (int i = nearbyLast + 1; i < pages.length; i++) pages[i].releaseImage();
        int visible = nextPage(first, last);
        if (loadingPage >= 0) {
            int keepFrom = visible >= 0 ? first : nearbyFirst;
            int keepTo = visible >= 0 ? last : nearbyLast;
            if (loadingPage >= keepFrom && loadingPage <= keepTo) return;
            cancelLoading();
        }
        int next = visible >= 0 ? visible : nextPage(nearbyFirst, nearbyLast);
        if (next >= 0) loadPage(next);
    }

    private void layoutPages() {
        layingOut = true;
        try {
            extent = viewport.getExtentSize();
            // Apply the layout before restoring the anchor, so new image heights cannot shift it.
            canvas.invalidate();
            viewport.doLayout();
            canvas.doLayout();
            MangaPageView anchor = pages[position.page()];
            int y = anchor.getY() + (int) ((long) anchor.getHeight() * position.offset() / OFFSET_SCALE);
            y = Math.max(0, Math.min(y, canvas.getHeight() - extent.height));
            if (viewport.getViewPosition().y != y) SmoothScrollUtil.resetScroll(scrollPane, y);
            scrollY = viewport.getViewPosition().y;
            layoutDirty = false;
        } finally {
            layingOut = false;
        }
    }

    private int pageAt(int y) {
        int left = 0;
        int right = pages.length - 1;
        while (left < right) {
            int next = (left + right + 1) / 2;
            if (pages[next].getY() <= y) left = next;
            else right = next - 1;
        }
        return left;
    }

    private int nextPage(int from, int to) {
        for (int index = from; index <= to; index++) {
            if (!pages[index].hasImage() && !failed.get(index)) return index;
        }
        return -1;
    }

    private void loadPage(int index) {
        MangaPageView page = pages[index];
        loadingPage = index;
        long version = ++loadVersion;
        cancelLoad = load.apply(index, image -> {
            if (closed || version != loadVersion) return;
            loadingPage = -1;
            cancelLoad = null;
            if (image == null) {
                failed.set(index);
                page.setError(pageError.apply(index), theme.get());
            } else {
                layoutDirty = page.setImage(image) || layoutDirty;
            }
            scheduleRefresh();
        });
    }

    private void cancelLoading() {
        loadVersion++;
        if (cancelLoad != null) cancelLoad.run();
        cancelLoad = null;
        loadingPage = -1;
    }

    @Override public void close() {
        closed = true;
        cancelLoading();
        viewport.removeChangeListener(viewportListener);
        for (MangaPageView page : pages) page.releaseImage();
    }
}
