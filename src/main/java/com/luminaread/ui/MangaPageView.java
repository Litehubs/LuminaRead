package com.luminaread.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;

final class MangaPageView extends JPanel {
    private static final int MAX_IMAGE_HEIGHT = 32_768;
    private static final int PLACEHOLDER_HEIGHT = 520;
    private BufferedImage image;
    private int imageWidth;
    private int imageHeight;
    private final int pageNumber;
    private final JLabel statusLabel;
    private JButton retryButton;
    private boolean retrying;
    private final int targetWidth;
    private final int alignmentMode;
    private final double dimmerOpacity;
    private final int pageGap;
    private final boolean clickToTurn;
    private final Runnable onClickLeft;
    private final Runnable onClickRight;
    private final java.util.function.Consumer<MangaPageView> onRetry;

    MangaPageView(int pageNumber, int targetWidth, int alignmentMode, double dimmerOpacity,
                          int pageGap, boolean clickToTurn, Runnable onClickLeft, Runnable onClickRight,
                          java.util.function.Consumer<MangaPageView> onRetry) {
        this.targetWidth = targetWidth;
        this.pageNumber = pageNumber;
        this.alignmentMode = alignmentMode;
        this.dimmerOpacity = dimmerOpacity;
        this.pageGap = pageGap;
        this.clickToTurn = clickToTurn;
        this.onClickLeft = onClickLeft;
        this.onClickRight = onClickRight;
        this.onRetry = onRetry;

        setLayout(new GridBagLayout());
        setOpaque(false);
        statusLabel = new JLabel("Загрузка стр. " + pageNumber + "...", SwingConstants.CENTER);
        statusLabel.setFont(ModernUiFactory.uiFont(Font.PLAIN, 14));
        GridBagConstraints statusPosition = new GridBagConstraints();
        statusPosition.gridy = 0;
        add(statusLabel, statusPosition);

        MouseAdapter clickHandler = new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (statusLabel.isVisible() && onRetry != null && e.getClickCount() == 1) {
                    retryPage();
                    return;
                }
                if (clickToTurn) {
                    if (e.getX() < getWidth() / 3) {
                        if (onClickLeft != null) onClickLeft.run();
                    } else {
                        if (onClickRight != null) onClickRight.run();
                    }
                }
            }
        };
        addMouseListener(clickHandler);
        statusLabel.addMouseListener(clickHandler);
    }

    void setCanvasBackground(Color background) {
        statusLabel.setForeground(UiColors.contrastingText(background));
    }

    boolean setImage(BufferedImage loaded) {
        boolean newSize = imageWidth != loaded.getWidth() || imageHeight != loaded.getHeight();
        imageWidth = loaded.getWidth();
        imageHeight = loaded.getHeight();
        image = loaded;
        retrying = false;
        statusLabel.setVisible(false);
        if (retryButton != null) retryButton.setVisible(false);
        if (newSize) revalidate();
        repaint();
        return newSize;
    }

    @Override public Dimension getPreferredSize() {
        int width = getWidth() > 0 ? getWidth() : targetWidth;
        return new Dimension(targetWidth, heightForWidth(width));
    }

    int heightForWidth(int width) {
        return imageWidth == 0 ? PLACEHOLDER_HEIGHT : scaleToWidth(width).height + pageGap;
    }

    boolean hasImage() { return image != null; }

    void releaseImage() {
        if (image == null) return;
        image = null;
        statusLabel.setText("Загрузка стр. " + pageNumber + "...");
        statusLabel.setCursor(Cursor.getDefaultCursor());
        statusLabel.setVisible(true);
        repaint();
    }

    private Dimension scaleToWidth(int availableWidth) {
        int width = alignmentMode == MangaPanel.ALIGN_FIT_WIDTH
                ? availableWidth : Math.min(availableWidth, targetWidth);
        // A very tall, narrow image must still fit in Swing's integer scroll range.
        int maxWidth = (int) ((long) MAX_IMAGE_HEIGHT * imageWidth / imageHeight);
        width = Math.max(1, Math.min(width, maxWidth));
        int height = Math.max(1, (int) Math.round((double) imageHeight * width / imageWidth));
        return new Dimension(width, height);
    }

    void setError(String msg, ThemePalette theme) {
        this.image = null;
        retrying = false;
        statusLabel.setText("⚠️ " + msg);
        statusLabel.setVisible(true);
        if (onRetry != null) {
            if (retryButton == null) {
                retryButton = ModernUiFactory.createFlatButton("Повторить загрузку", theme);
                retryButton.getAccessibleContext().setAccessibleName("Повторить загрузку страницы " + pageNumber);
                retryButton.addActionListener(event -> retryPage());
                GridBagConstraints retryPosition = new GridBagConstraints();
                retryPosition.gridy = 1;
                retryPosition.insets.top = 8;
                add(retryButton, retryPosition);
            }
            statusLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            retryButton.setVisible(true);
        }
        revalidate();
        repaint();
    }

    void applyTheme(ThemePalette theme) {
        if (retryButton != null) ModernUiFactory.styleFlatButton(retryButton, theme);
    }

    private void retryPage() {
        if (retryButton == null || !retryButton.isVisible() || retrying) return;
        retrying = true;
        statusLabel.setText("Повторная попытка стр. " + pageNumber + "...");
        onRetry.accept(this);
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        if (image != null && getWidth() > 0) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_SPEED);
                Dimension size = scaleToWidth(getWidth());
                int x = alignmentMode == MangaPanel.ALIGN_LEFT ? 0 : (getWidth() - size.width) / 2;
                g2.drawImage(image, x, 0, size.width, size.height, null);
                if (dimmerOpacity > 0.0) {
                    g2.setColor(new Color(0, 0, 0, (int) Math.min(240, dimmerOpacity * 255)));
                    g2.fillRect(x, 0, size.width, size.height);
                }
            } finally {
                g2.dispose();
            }
        }
    }
}
