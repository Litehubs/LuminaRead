package com.luminaread.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;

final class MangaPageView extends JPanel {
    private static final int MAX_OFFLINE_PAGE_HEIGHT = 32_000;
    private BufferedImage image;
    private int offlineImageWidth;
    private int offlineImageHeight;
    private final int pageNumber;
    private final JLabel statusLabel;
    private JButton retryButton;
    private boolean retrying;
    private int targetWidth;
    private int alignmentMode;
    private double dimmerOpacity;
    private int pageGap;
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
        setAlignmentX(Component.CENTER_ALIGNMENT);

        statusLabel = new JLabel("Загрузка стр. " + pageNumber + "...", SwingConstants.CENTER);
        statusLabel.setFont(ModernUiFactory.uiFont(Font.PLAIN, 14));
        setPreferredSize(new Dimension(targetWidth, 520));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, 520));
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

    public void setImage(BufferedImage img, int width, int align, double dimmer, int gap) {
        this.targetWidth = width;
        this.alignmentMode = align;
        this.dimmerOpacity = dimmer;
        this.pageGap = gap;
        showImage(img);
        if (img != null && img.getWidth() > 0) {
            int panelW = getWidth() > 0 ? getWidth() : width;
            setPageSize(drawWidth(panelW), img.getWidth(), img.getHeight());
        }
        revalidate();
        repaint();
    }

    boolean setOfflineImage(BufferedImage loaded) {
        boolean newSize = offlineImageWidth != loaded.getWidth() || offlineImageHeight != loaded.getHeight();
        offlineImageWidth = loaded.getWidth();
        offlineImageHeight = loaded.getHeight();
        showImage(loaded);
        repaint();
        return newSize;
    }

    void layoutOfflinePage(int width) {
        if (offlineImageWidth > 0) setPageSize(drawWidth(width), offlineImageWidth, offlineImageHeight);
    }

    boolean hasImage() { return image != null; }

    void releaseOfflineImage() {
        if (image == null) return;
        image.flush();
        image = null;
        statusLabel.setText("Загрузка стр. " + pageNumber + "...");
        statusLabel.setCursor(Cursor.getDefaultCursor());
        statusLabel.setVisible(true);
        repaint();
    }

    private void showImage(BufferedImage loaded) {
        image = loaded;
        retrying = false;
        statusLabel.setVisible(false);
        if (retryButton != null) retryButton.setVisible(false);
    }

    private void setPageSize(int drawWidth, int imageWidth, int imageHeight) {
        int height = (int) Math.round((double) imageHeight * drawWidth / imageWidth) + pageGap;
        if (offlineImageWidth > 0) {
            height = Math.max(1, height);
            setMinimumSize(new Dimension(0, height));
        }
        setPreferredSize(new Dimension(drawWidth, height));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
    }

    private int drawWidth(int panelWidth) {
        int width = alignmentMode == MangaPanel.ALIGN_FIT_WIDTH ? panelWidth : Math.min(panelWidth, targetWidth);
        if (offlineImageWidth == 0) return width;
        // A very tall, narrow image must still fit in Swing's integer scroll range.
        return Math.min(width, MAX_OFFLINE_PAGE_HEIGHT * offlineImageWidth / offlineImageHeight);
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
        if (image != null && image.getWidth() > 0) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_SPEED);

            int panelW = getWidth();
            int drawW = drawWidth(panelW);
            int drawH = (int) Math.round((double) image.getHeight() * drawW / image.getWidth());

            int drawX = (alignmentMode == MangaPanel.ALIGN_LEFT) ? 0 : Math.max(0, (panelW - drawW) / 2);
            int drawY = 0;

            g2.drawImage(image, drawX, drawY, drawW, drawH, null);

            if (dimmerOpacity > 0.0) {
                g2.setColor(new Color(0, 0, 0, (int) Math.min(240, dimmerOpacity * 255)));
                g2.fillRect(drawX, drawY, drawW, drawH);
            }
            g2.dispose();
        }
    }
}
