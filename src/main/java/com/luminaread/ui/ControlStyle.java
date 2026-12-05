package com.luminaread.ui;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.AbstractButton;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JProgressBar;
import javax.swing.JRadioButton;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.plaf.basic.BasicCheckBoxUI;
import javax.swing.plaf.basic.BasicComboBoxUI;
import javax.swing.plaf.basic.BasicComboPopup;
import javax.swing.plaf.basic.BasicGraphicsUtils;
import javax.swing.plaf.basic.BasicListUI;
import javax.swing.plaf.basic.BasicPopupMenuUI;
import javax.swing.plaf.basic.BasicProgressBarUI;
import javax.swing.plaf.basic.BasicRadioButtonUI;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.basic.BasicScrollPaneUI;
import javax.swing.plaf.basic.BasicSliderUI;
import javax.swing.plaf.basic.ComboPopup;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;

final class ControlStyle {
    private static final int CORNER = 12;

    private ControlStyle() {}

    static void button(JButton button, ThemePalette theme, boolean primary) {
        HoverEffect.install(button);
        if (!(button.getUI() instanceof Button)) button.setUI(new Button());
        button.putClientProperty(ThemePalette.class, theme);
        button.setForeground(primary ? theme.getTextOnAccent() : theme.getTextPrimary());
        button.setBackground(primary ? theme.getAccent() : theme.getSurface());
        button.setOpaque(false);
        button.setContentAreaFilled(false);
        button.setBorderPainted(false);
        button.setFocusable(true);
        button.setRolloverEnabled(true);
        button.setBorder(BorderFactory.createEmptyBorder(7, 12, 7, 12));
        button.repaint();
    }

    static void combo(JComboBox<?> combo, ThemePalette theme) {
        if (!(combo.getUI() instanceof Combo)) combo.setUI(new Combo());
        combo.putClientProperty(ThemePalette.class, theme);
        combo.setFocusable(true);
        combo.setOpaque(false);
        combo.setForeground(theme.getTextPrimary());
        combo.setBackground(theme.getCardBackground());
        combo.setBorder(BorderFactory.createEmptyBorder(3, 5, 3, 3));
        combo.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value,
                                                                    int index, boolean selected, boolean focused) {
                putClientProperty("html.disable", Boolean.TRUE);
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focused);
                label.setOpaque(index >= 0);
                label.setBackground(selected ? theme.getAccent() : theme.getCardBackground());
                label.setForeground(selected ? theme.getTextOnAccent() : theme.getTextPrimary());
                label.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
                return label;
            }
        });
        ((Combo) combo.getUI()).updateColors(theme);
        combo.repaint();
    }

    static void choice(AbstractButton button, ThemePalette theme) {
        boolean radio = button instanceof JRadioButton;
        if (radio && !(button.getUI() instanceof Radio)) {
            button.setUI(new Radio());
        } else if (button instanceof JCheckBox && !(button.getUI() instanceof Check)) {
            button.setUI(new Check());
        }
        button.putClientProperty(ThemePalette.class, theme);
        button.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        button.setForeground(theme.getTextPrimary());
        button.setOpaque(false);
        button.setContentAreaFilled(false);
        button.setFocusable(true);
        button.setFocusPainted(false);
        button.setBorderPainted(true);
        button.setBorder(FocusCue.border(null, theme.getTextPrimary()));
        button.setIconTextGap(6);
        Icon mark = new ChoiceMark(theme, radio);
        button.setIcon(mark);
        button.setDisabledIcon(mark);
        button.repaint();
    }

    static void progress(JProgressBar bar, ThemePalette theme) {
        if (!(bar.getUI() instanceof Progress)) bar.setUI(new Progress());
        bar.putClientProperty(ThemePalette.class, theme);
        bar.setForeground(theme.getAccent());
        bar.setBackground(theme.getSurface());
        bar.repaint();
    }

    static void scroll(JScrollPane pane, ThemePalette theme) {
        scrollbar(pane.getVerticalScrollBar(), theme);
        scrollbar(pane.getHorizontalScrollBar(), theme);
    }

    static void slider(JSlider slider, ThemePalette theme) {
        slider.putClientProperty(ThemePalette.class, theme);
        slider.setOpaque(false);
        slider.setForeground(theme.getTextPrimary());
        if (!(slider.getUI() instanceof Slider)) slider.setUI(new Slider(slider));
        if (slider.getLabelTable() != null) {
            var labels = slider.getLabelTable().elements();
            while (labels.hasMoreElements()) {
                if (labels.nextElement() instanceof JComponent label) label.setForeground(theme.getTextPrimary());
            }
        }
        slider.repaint();
    }

    private static void scrollbar(JScrollBar bar, ThemePalette theme) {
        if (bar == null) return;
        bar.setBackground(theme.getSurface());
        bar.setForeground(theme.getControlBorder());
        if (!(bar.getUI() instanceof Scroll)) bar.setUI(new Scroll());
        bar.repaint();
    }

    private static ThemePalette theme(JComponent component) {
        return component.getClientProperty(ThemePalette.class) instanceof ThemePalette palette
                ? palette : ThemePalette.byId(null);
    }

    private static Graphics2D smooth(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        return g;
    }

    private static void roundFace(Graphics graphics, JComponent component, Color fill, Color outline, boolean focus) {
        int width = component.getWidth();
        int height = component.getHeight();
        Graphics2D g = smooth(graphics);
        try {
            g.setColor(fill);
            g.fillRoundRect(0, 0, width - 1, height - 1, CORNER, CORNER);
            g.setColor(outline);
            g.drawRoundRect(0, 0, width - 1, height - 1, CORNER, CORNER);
            if (focus) {
                g.setColor(component.getForeground());
                g.setStroke(new BasicStroke(1.5f));
                g.drawRoundRect(3, 3, width - 7, height - 7, CORNER - 4, CORNER - 4);
            }
        } finally {
            g.dispose();
        }
    }

    private static void paintLabel(Graphics graphics, AbstractButton button, Rectangle bounds, String text) {
        graphics.setColor(button.isEnabled() ? button.getForeground() : theme(button).getTextSecondary());
        BasicGraphicsUtils.drawStringUnderlineCharAt(graphics, text, button.getDisplayedMnemonicIndex(),
                bounds.x, bounds.y + graphics.getFontMetrics().getAscent());
    }

    private static final class Button extends BasicButtonUI {
        @Override public void paint(Graphics graphics, JComponent component) {
            var button = (JButton) component;
            var model = button.getModel();
            ThemePalette theme = theme(button);
            Color fill = button.isEnabled() ? button.getBackground() : theme.getSurface();
            Color text = button.getForeground();
            boolean pressed = model.isArmed() && model.isPressed();
            if (FocusCue.interactive(button)) {
                double amount = pressed ? 0.16 : 0.08 * HoverTracker.buttonHoverStrength(button);
                if (amount > 0) {
                    Color shaded = UiColors.mix(fill, text, amount);
                    fill = UiColors.contrast(shaded, text) >= 4.5
                            ? shaded : UiColors.mix(fill, UiColors.contrastingText(text), amount);
                }
            }
            roundFace(graphics, button, fill, theme.getControlBorder(), FocusCue.visible(button));
            super.paint(graphics, component);
        }

        @Override protected void paintFocus(Graphics graphics, AbstractButton button,
                                            Rectangle view, Rectangle text, Rectangle icon) {
            // The focus ring is drawn on the control face.
        }

        @Override protected void paintText(Graphics graphics, AbstractButton button,
                                           Rectangle bounds, String text) {
            paintLabel(graphics, button, bounds, text);
        }
    }

    private static final class Combo extends BasicComboBoxUI {
        @Override protected ComboPopup createPopup() {
            return new ThemedComboPopup(comboBox);
        }

        @Override protected JButton createArrowButton() {
            JButton arrow = new JButton() {
                @Override protected void paintComponent(Graphics graphics) {
                    Graphics2D g = smooth(graphics);
                    try {
                        g.setColor(comboBox.getForeground());
                        g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        int x = getWidth() / 2;
                        int y = getHeight() / 2;
                        g.drawPolyline(new int[]{x - 4, x, x + 4}, new int[]{y - 2, y + 2, y - 2}, 3);
                    } finally {
                        g.dispose();
                    }
                }
            };
            arrow.setOpaque(false);
            arrow.setBorderPainted(false);
            arrow.setContentAreaFilled(false);
            arrow.setFocusable(false);
            arrow.setPreferredSize(new Dimension(24, 24));
            return arrow;
        }

        void updateColors(ThemePalette theme) {
            ((ThemedComboPopup) popup).applyTheme(theme);
        }

        @Override public void paint(Graphics graphics, JComponent component) {
            ThemePalette theme = theme(component);
            roundFace(graphics, component, comboBox.getBackground(), theme.getControlBorder(), FocusCue.visible(comboBox));
            super.paint(graphics, component);
        }

        @Override public void paintCurrentValueBackground(Graphics graphics, Rectangle bounds, boolean focused) {}

        @Override public void paintCurrentValue(Graphics graphics, Rectangle bounds, boolean focused) {
            Component value = comboBox.getRenderer().getListCellRendererComponent(
                    listBox, comboBox.getSelectedItem(), -1, false, false);
            value.setFont(comboBox.getFont());
            value.setForeground(comboBox.isEnabled() ? comboBox.getForeground() : theme(comboBox).getTextSecondary());
            currentValuePane.paintComponent(graphics, value, comboBox,
                    bounds.x, bounds.y, bounds.width, bounds.height);
        }
    }

    private static final class ThemedComboPopup extends BasicComboPopup {
        ThemedComboPopup(JComboBox<Object> combo) {
            super(combo);
            setUI(new BasicPopupMenuUI());
            list.setUI(new BasicListUI());
            scroller.setUI(new BasicScrollPaneUI());
            setOpaque(true);
            scroller.setViewportBorder(null);
        }

        void applyTheme(ThemePalette theme) {
            Color surface = theme.getCardBackground();
            setBorder(BorderFactory.createLineBorder(theme.getControlBorder()));
            setBackground(surface);
            scroller.setBackground(surface);
            scroller.getViewport().setBackground(surface);
            list.setBackground(surface);
            list.setForeground(theme.getTextPrimary());
            list.setSelectionBackground(theme.getAccent());
            list.setSelectionForeground(theme.getTextOnAccent());
            scroll(scroller, theme);
            repaint();
        }
    }

    private static final class Progress extends BasicProgressBarUI {
        @Override protected Color getSelectionForeground() { return theme(progressBar).getTextOnAccent(); }
        @Override protected Color getSelectionBackground() { return theme(progressBar).getTextPrimary(); }
    }

    private static final class Check extends BasicCheckBoxUI {
        @Override protected void paintText(Graphics graphics, AbstractButton button, Rectangle bounds, String text) {
            paintLabel(graphics, button, bounds, text);
        }
    }

    private static final class Radio extends BasicRadioButtonUI {
        @Override protected void paintText(Graphics graphics, AbstractButton button, Rectangle bounds, String text) {
            paintLabel(graphics, button, bounds, text);
        }
    }

    private record ChoiceMark(ThemePalette theme, boolean radio) implements Icon {
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }

        @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
            var button = (AbstractButton) component;
            Graphics2D g = smooth(graphics);
            try {
                g.translate(x + 1, y + 1);
                boolean selected = button.isSelected();
                g.setColor(selected ? theme.getAccent() : theme.getCardBackground());
                if (radio) g.fillOval(0, 0, 14, 14);
                else g.fillRoundRect(0, 0, 14, 14, 4, 4);
                g.setColor(theme.getControlBorder());
                if (radio) g.drawOval(0, 0, 14, 14);
                else g.drawRoundRect(0, 0, 14, 14, 4, 4);
                if (selected) {
                    g.setColor(theme.getTextOnAccent());
                    if (radio) {
                        g.fillOval(4, 4, 7, 7);
                    } else {
                        g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        g.drawPolyline(new int[]{3, 6, 11}, new int[]{7, 10, 4}, 3);
                    }
                }
            } finally {
                g.dispose();
            }
        }
    }

    private static final class Scroll extends BasicScrollBarUI {
        @Override protected JButton createDecreaseButton(int direction) { return spacer(); }
        @Override protected JButton createIncreaseButton(int direction) { return spacer(); }

        private static JButton spacer() {
            JButton button = new JButton();
            button.setFocusable(false);
            button.setPreferredSize(new Dimension());
            return button;
        }

        @Override public Dimension getPreferredSize(JComponent component) { return new Dimension(12, 12); }

        @Override protected void paintTrack(Graphics graphics, JComponent component, Rectangle bounds) {
            graphics.setColor(component.getBackground());
            graphics.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
        }

        @Override protected void paintThumb(Graphics graphics, JComponent component, Rectangle bounds) {
            if (bounds.isEmpty() || !component.isEnabled()) return;
            Graphics2D g = smooth(graphics);
            try {
                g.setColor(component.getForeground());
                g.fillRoundRect(bounds.x + 2, bounds.y + 2, bounds.width - 4, bounds.height - 4, 8, 8);
            } finally {
                g.dispose();
            }
        }
    }

    private static final class Slider extends BasicSliderUI {
        Slider(JSlider slider) { super(slider); }

        @Override protected Dimension getThumbSize() { return new Dimension(19, 19); }

        @Override public void paintFocus(Graphics graphics) {
            // The thumb carries the focus indicator.
        }

        @Override public void paintTrack(Graphics graphics) {
            Graphics2D g = smooth(graphics);
            try {
                ThemePalette theme = theme(slider);
                boolean horizontal = slider.getOrientation() == JSlider.HORIZONTAL;
                Rectangle track = trackRect;
                int x = horizontal ? track.x : track.x + track.width / 2 - 2;
                int y = horizontal ? track.y + track.height / 2 - 2 : track.y;
                g.setColor(theme.getControlBorder());
                g.fillRoundRect(x, y, horizontal ? track.width : 4, horizontal ? 4 : track.height, 4, 4);
            } finally {
                g.dispose();
            }
        }

        @Override protected void paintMinorTickForHorizSlider(Graphics graphics, Rectangle bounds, int x) {
            graphics.setColor(theme(slider).getControlBorder());
            super.paintMinorTickForHorizSlider(graphics, bounds, x);
        }

        @Override protected void paintMajorTickForHorizSlider(Graphics graphics, Rectangle bounds, int x) {
            graphics.setColor(theme(slider).getControlBorder());
            super.paintMajorTickForHorizSlider(graphics, bounds, x);
        }

        @Override protected void paintMinorTickForVertSlider(Graphics graphics, Rectangle bounds, int y) {
            graphics.setColor(theme(slider).getControlBorder());
            super.paintMinorTickForVertSlider(graphics, bounds, y);
        }

        @Override protected void paintMajorTickForVertSlider(Graphics graphics, Rectangle bounds, int y) {
            graphics.setColor(theme(slider).getControlBorder());
            super.paintMajorTickForVertSlider(graphics, bounds, y);
        }

        @Override public void paintThumb(Graphics graphics) {
            Graphics2D g = smooth(graphics);
            try {
                ThemePalette theme = theme(slider);
                Rectangle thumb = thumbRect;
                int x = thumb.x + thumb.width / 2 - 5;
                int y = thumb.y + thumb.height / 2 - 5;
                g.setColor(theme.getCardBackground());
                g.fillOval(x - 2, y - 2, 15, 15);
                g.setColor(theme.getAccentText());
                g.fillOval(x, y, 11, 11);
                if (FocusCue.visible(slider)) {
                    g.setColor(theme.getTextPrimary());
                    g.drawOval(x - 4, y - 4, 18, 18);
                }
            } finally {
                g.dispose();
            }
        }
    }
}
