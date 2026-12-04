package com.luminaread.ui;

import com.luminaread.service.PdfSource;
import com.luminaread.util.WeightedCache;

import javax.swing.AbstractListModel;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.Timer;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.HierarchyEvent;
import java.awt.image.BufferedImage;
import java.util.function.IntConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Requests PDF previews on demand for rows visible in the thumbnail list. */
final class PdfThumbnails extends JScrollPane {
    private static final Logger LOG = Logger.getLogger(PdfThumbnails.class.getName());
    private static final int THUMB_EDGE = 180;
    private static final int THUMB_WIDTH = 92;
    private static final int THUMB_HEIGHT = 116;

    private final JList<Integer> list = new JList<>();
    private final LatestSwingRequest<BufferedImage> request = new LatestSwingRequest<>();
    private final Timer timer = new Timer(120, event -> loadVisibleThumbnail());
    private WeightedCache<Integer, Preview> cache;
    private PdfSource.Session source;
    private int requested = -1;
    private boolean selecting;

    PdfThumbnails(IntConsumer onSelected) {
        setViewportView(list);
        setHorizontalScrollBarPolicy(HORIZONTAL_SCROLLBAR_NEVER);
        setPreferredSize(new Dimension(151, 0));
        list.getAccessibleContext().setAccessibleName("Миниатюры PDF");
        list.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFixedCellHeight(THUMB_HEIGHT + 28);
        list.setFixedCellWidth(THUMB_WIDTH + 16);
        list.setCellRenderer(new ThemedListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                     boolean selected, boolean hasFocus) {
                super.getListCellRendererComponent(list, value, index, selected, hasFocus);
                setHorizontalAlignment(SwingConstants.CENTER);
                setHorizontalTextPosition(SwingConstants.CENTER);
                setVerticalTextPosition(SwingConstants.BOTTOM);
                if (value instanceof Integer number) {
                    Preview preview = cache == null ? null : cache.get(number);
                    setIcon(preview == null ? null : preview.icon());
                    setText(preview == Preview.UNAVAILABLE ? (number + 1) + " · Недоступна"
                            : Integer.toString(number + 1));
                    getAccessibleContext().setAccessibleName("Страница " + (number + 1));
                }
                return this;
            }
        });
        list.addListSelectionListener(event -> {
            if (selecting || event.getValueIsAdjusting()) return;
            int target = list.getSelectedIndex();
            if (target >= 0) onSelected.accept(target);
        });
        timer.setRepeats(false);
        getViewport().addChangeListener(event -> queue());
        list.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) == 0) return;
            if (list.isShowing()) queue();
            else cancel();
        });
        setVisible(false);
    }

    void open(PdfSource.Session file, int pages) {
        source = file;
        cache = new WeightedCache<>(128, 12L * 1024 * 1024);
        list.setModel(new AbstractListModel<>() {
            @Override public int getSize() { return pages; }
            @Override public Integer getElementAt(int index) { return index; }
        });
    }

    void select(int page) {
        selecting = true;
        try {
            list.setSelectedIndex(page);
            if (isVisible()) list.ensureIndexIsVisible(page);
        } finally {
            selecting = false;
        }
        queue();
    }

    void close() {
        source = null;
        cancel();
        list.setListData(new Integer[0]);
        setVisible(false);
        cache = null;
    }

    void applyTheme(ThemePalette theme) {
        setBackground(theme.getSurface());
        getViewport().setBackground(theme.getSurface());
        list.setBackground(theme.getSurface());
        list.setForeground(theme.getTextPrimary());
        list.setSelectionBackground(theme.getAccent());
        list.setSelectionForeground(theme.getTextOnAccent());
        setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, theme.getBorder()));
        ModernUiFactory.styleScrollPane(this, theme);
    }

    private void queue() {
        if (source != null && list.isShowing()) timer.restart();
    }

    private void loadVisibleThumbnail() {
        if (source == null || !list.isShowing()) return;
        int first = list.getFirstVisibleIndex();
        int last = list.getLastVisibleIndex();
        if (first < 0 || last < first) return;
        if (requested >= first && requested <= last) return;
        cancel();

        // A cache smaller than the viewport would refetch evicted rows indefinitely.
        for (int index = first; index <= last && index < first + 64; index++) {
            if (cache.get(index) == null) {
                load(index);
                break;
            }
        }
    }

    private void load(int page) {
        PdfSource.Session file = source;
        requested = page;
        request.start(() -> file.render(page, THUMB_EDGE), image -> {
            double factor = Math.min((double) THUMB_WIDTH / image.getWidth(), (double) THUMB_HEIGHT / image.getHeight());
            finish(page, new Preview(PdfPageIcon.scaled(image, factor)), PdfPageIcon.bytes(image));
        }, error -> {
            LOG.log(Level.FINE, "Не удалось отобразить миниатюру PDF", error);
            finish(page, Preview.UNAVAILABLE, 1);
        });
    }

    private void finish(int page, Preview preview, long bytes) {
        requested = -1;
        cache.put(page, preview, bytes);
        list.repaint();
        queue();
    }

    private void cancel() {
        timer.stop();
        request.cancel();
        requested = -1;
    }

    private record Preview(Icon icon) {
        private static final Preview UNAVAILABLE = new Preview(null);
    }
}
