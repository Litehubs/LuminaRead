package com.luminaread.ui;

import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.Objects;
import java.util.function.IntConsumer;

final class PdfZoomControls extends JPanel {
    private final JButton zoomOut;
    private final JButton zoomIn;

    PdfZoomControls(IntConsumer onStep) {
        super(new FlowLayout(FlowLayout.LEFT, 4, 0));
        Objects.requireNonNull(onStep);
        setOpaque(false);

        zoomOut = createButton("Уменьшить масштаб PDF", () -> onStep.accept(-1));
        zoomIn = createButton("Увеличить масштаб PDF", () -> onStep.accept(1));
        add(zoomOut);
        add(zoomIn);
        setStepEnabled(false, false);
        applyTheme(ThemePalette.byId(null));
    }

    void setStepEnabled(boolean canZoomOut, boolean canZoomIn) {
        zoomOut.setEnabled(canZoomOut);
        zoomIn.setEnabled(canZoomIn);
    }

    void applyTheme(ThemePalette theme) {
        styleButton(zoomOut, theme, false);
        styleButton(zoomIn, theme, true);
    }

    private static JButton createButton(String name, Runnable action) {
        JButton button = new JButton();
        button.setToolTipText(name);
        button.getAccessibleContext().setAccessibleName(name);
        button.addActionListener(event -> action.run());
        return button;
    }

    private static void styleButton(JButton button, ThemePalette theme, boolean increase) {
        ModernUiFactory.styleFlatButton(button, theme);
        button.setIcon(new Magnifier(theme.getTextPrimary(), increase));
        Color disabled = UiColors.withContrast(theme.getTextSecondary(), theme.getTextPrimary(), 3,
                theme.getSurface());
        button.setDisabledIcon(new Magnifier(disabled, increase));
    }

    private record Magnifier(Color color, boolean increase) implements Icon {
        private static final int SIZE = 16;
        private static final BasicStroke STROKE = new BasicStroke(1.5f, BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND);

        @Override public int getIconWidth() { return SIZE; }
        @Override public int getIconHeight() { return SIZE; }

        @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
            Graphics2D icon = (Graphics2D) graphics.create(x, y, SIZE, SIZE);
            try {
                icon.setColor(color);
                icon.setStroke(STROKE);
                icon.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                icon.drawOval(1, 1, 10, 10);
                icon.drawLine(10, 10, 14, 14);
                icon.drawLine(4, 6, 8, 6);
                if (increase) icon.drawLine(6, 4, 6, 8);
            } finally {
                icon.dispose();
            }
        }
    }
}
