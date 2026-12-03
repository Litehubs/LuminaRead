package com.luminaread.ui;

import com.luminaread.parser.PdfPages;
import com.luminaread.util.WeightedCache;
import com.luminaread.util.WrapLayout;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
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
    private final JLabel pageLabel = new JLabel("Страница");
    private final JTextField pageNumber = new JTextField(4);
    private final JLabel pageTotal = new JLabel();
    private final JButton goToPage = new JButton("Перейти");
    private final JLabel pageInputError = new JLabel();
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
        bindPageTurn("previousPdfPage", -1, KeyEvent.VK_LEFT, KeyEvent.VK_PAGE_UP);
        bindPageTurn("nextPdfPage", 1, KeyEvent.VK_RIGHT, KeyEvent.VK_PAGE_DOWN, KeyEvent.VK_SPACE);
        bindScroll(KeyEvent.VK_UP, 0, pageScroll.getVerticalScrollBar(), -1);
        bindScroll(KeyEvent.VK_DOWN, 0, pageScroll.getVerticalScrollBar(), 1);
        bindScroll(KeyEvent.VK_LEFT, InputEvent.SHIFT_DOWN_MASK, pageScroll.getHorizontalScrollBar(), -1);
        bindScroll(KeyEvent.VK_RIGHT, InputEvent.SHIFT_DOWN_MASK, pageScroll.getHorizontalScrollBar(), 1);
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
        scale.addActionListener(event -> sizePage(true));
        retry.setVisible(false);
        retry.addActionListener(event -> loadPage());
        JPanel zoomControls = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        zoomControls.setOpaque(false);
        zoomControls.add(scaleLabel);
        zoomControls.add(scale);
        toolbar.add(pageNavigation);
        toolbar.add(zoomControls);
        toolbar.add(retry);
        toolbar.add(pageInputError);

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
        pageTotal.setText("/ " + pageCount);
        pageNumber.setEnabled(true);
        goToPage.setEnabled(true);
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
        updatePageNumber();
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

    private void bindPageTurn(String action, int step, int... keys) {
        // The focused page takes precedence over JScrollPane's ancestor scrolling bindings.
        for (int key : keys) {
            sheet.getInputMap().put(KeyStroke.getKeyStroke(key, 0), action);
        }
        sheet.getActionMap().put(action, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                navigate(step);
            }
        });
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
        pageLabel.setForeground(theme.getTextPrimary());
        pageTotal.setForeground(theme.getTextPrimary());
        pageInputError.setForeground(theme.getTextPrimary());
        scaleLabel.setForeground(theme.getTextPrimary());
        thumbnails.applyTheme(theme);
        ModernUiFactory.styleTextField(pageNumber, theme);
        ModernUiFactory.styleComboBox(scale, theme);
        ModernUiFactory.styleFlatButton(goToPage, theme);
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
        pageTotal.setText("");
        pageNumber.setEnabled(false);
        goToPage.setEnabled(false);
        updatePageNumber();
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
        sizePage(false);
    }

    private void sizePage(boolean preserveAnchor) {
        if (image == null) return;
        PdfPageIcon icon = scaledPage();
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

    private PdfPageIcon scaledPage() {
        Insets insets = pageScroll.getInsets();
        int width = Math.max(1, pageScroll.getWidth() - insets.left - insets.right - 2 * PAGE_PADDING);
        int height = Math.max(1, pageScroll.getHeight() - insets.top - insets.bottom - 2 * PAGE_PADDING);
        double widthFactor = (double) width / image.getWidth();
        double limit = (double) MAX_DISPLAY_EDGE / Math.max(image.getWidth(), image.getHeight());
        Zoom zoom = (Zoom) scale.getSelectedItem();
        if (zoom == Zoom.PAGE) {
            double fit = Math.min(widthFactor, (double) height / image.getHeight());
            return PdfPageIcon.scaled(image, Math.min(fit, limit));
        }

        double multiplier = zoom == null ? 1 : zoom.factor;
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
