package com.luminaread.ui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.plaf.basic.BasicButtonUI;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

final class SidebarPanel extends JPanel {
    private static final int WIDTH = 235;
    private static final Font NAV_FONT = ModernUiFactory.uiFont(Font.PLAIN, 14);

    private final Map<String, NavButton> buttons = new LinkedHashMap<>();
    private final JPanel rows = new JPanel(new GridLayout(0, 1, 0, 3));
    private final SidebarArt artwork = new SidebarArt();
    private final BrandMark brandIcon = new BrandMark();
    private final JLabel brand = new JLabel("LuminaRead");
    private final Consumer<String> navigate;
    private ThemePalette theme;
    private Color selectedFill;
    private Color hoverFill;
    private Color selectedHoverFill;
    private Color selectedMark;
    private Color lowerBackground;

    SidebarPanel(Consumer<String> navigate) {
        super(new BorderLayout(0, 18));
        this.navigate = navigate;
        getAccessibleContext().setAccessibleName("Разделы LuminaRead");

        brand.setFont(NAV_FONT.deriveFont(Font.BOLD, 22f));
        JPanel header = new JPanel(new BorderLayout(9, 0));
        header.setOpaque(false);
        header.add(brandIcon, BorderLayout.WEST);
        header.add(brand, BorderLayout.CENTER);

        JPanel menu = new JPanel(new BorderLayout(0, 25));
        menu.setOpaque(false);
        menu.add(header, BorderLayout.NORTH);
        rows.setOpaque(false);
        menu.add(rows, BorderLayout.CENTER);
        add(menu, BorderLayout.NORTH);
        add(artwork, BorderLayout.CENTER);
    }

    @Override public Dimension getPreferredSize() {
        Dimension size = super.getPreferredSize();
        return new Dimension(Math.max(WIDTH, size.width + 4), size.height);
    }

    void addSection(String key, String label, SidebarIcon icon) {
        NavButton button = new NavButton(label, icon);
        button.addActionListener(event -> navigate.accept(key));
        buttons.put(key, button);
        rows.add(button);
    }

    void select(String key) {
        buttons.forEach((section, button) -> button.markSelected(section.equals(key)));
    }

    void applyTheme(ThemePalette palette) {
        theme = palette;
        Color background = tint(theme.getSurface(), theme.getBackground(), 65);
        selectedFill = tint(background, theme.getAccent(), 18);
        hoverFill = tint(background, theme.getTextPrimary(), 13);
        selectedHoverFill = tint(selectedFill, theme.getTextPrimary(), 8);
        selectedMark = UiColors.withContrast(theme.getAccent(), theme.getTextPrimary(), 3,
                selectedFill, selectedHoverFill);
        lowerBackground = tint(background, theme.getAccent(), 9);
        setBackground(background);
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 0, 1, theme.getBorder()),
                BorderFactory.createEmptyBorder(25, 16, 16, 16)));
        brand.setForeground(theme.getTextPrimary());
        brandIcon.setForeground(theme.getTextPrimary());
        buttons.values().forEach(button -> button.setForeground(theme.getTextPrimary()));
        artwork.applyTheme(theme);
        repaint();
    }

    void setAnimationsEnabled(boolean enabled) {
        artwork.setAnimationsEnabled(enabled);
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        int height = getHeight();
        if (lowerBackground == null || height < 4) return;
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setPaint(new GradientPaint(0, height / 2f, getBackground(), 0, height, lowerBackground));
            g.fillRect(0, height / 2, getWidth(), height - height / 2);
        } finally {
            g.dispose();
        }
    }

    private static Color tint(Color base, Color overlay, int percent) {
        int baseWeight = 100 - percent;
        return new Color(
                (base.getRed() * baseWeight + overlay.getRed() * percent) / 100,
                (base.getGreen() * baseWeight + overlay.getGreen() * percent) / 100,
                (base.getBlue() * baseWeight + overlay.getBlue() * percent) / 100);
    }

    private final class BrandMark extends JLabel {
        BrandMark() {
            super(SidebarIcon.BRAND, SwingConstants.CENTER);
            setPreferredSize(new Dimension(34, 34));
        }

        @Override protected void paintComponent(Graphics graphics) {
            if (selectedFill != null) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(selectedFill);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                } finally {
                    g.dispose();
                }
            }
            super.paintComponent(graphics);
        }
    }

    private final class NavButton extends JButton implements HoverTracker.Target {
        private final HoverEffect hover = new HoverEffect(this);

        NavButton(String label, SidebarIcon icon) {
            super(label, icon);
            setUI(new BasicButtonUI());
            setFont(NAV_FONT);
            setHorizontalAlignment(SwingConstants.LEADING);
            setIconTextGap(10);
            setBorder(BorderFactory.createEmptyBorder(0, 13, 0, 8));
            setOpaque(false);
            setContentAreaFilled(false);
            setFocusable(true);
            setFocusPainted(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addFocusListener(new FocusAdapter() {
                @Override public void focusGained(FocusEvent event) { repaint(); }
                @Override public void focusLost(FocusEvent event) { repaint(); }
            });
        }

        @Override public void setHovered(boolean hovered) {
            hover.setHovered(hovered);
        }

        @Override public void clearHover() {
            hover.clear();
        }

        @Override public Dimension getPreferredSize() {
            Dimension preferred = super.getPreferredSize();
            return new Dimension(preferred.width, Math.max(43, preferred.height + 12));
        }

        void markSelected(boolean selected) {
            if (isSelected() == selected) return;
            setSelected(selected);
            getAccessibleContext().setAccessibleDescription(selected ? "Текущий раздел" : null);
        }

        @Override protected void paintComponent(Graphics graphics) {
            if (theme != null) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    paintState(g);
                } finally {
                    g.dispose();
                }
            }
            super.paintComponent(graphics);
        }

        private void paintState(Graphics2D g) {
            boolean pressed = FocusCue.interactive(this) && getModel().isArmed() && getModel().isPressed();
            float strength = pressed ? 1f : hover.strength();
            if (isSelected() || strength > 0) {
                Color base = isSelected() ? selectedFill : SidebarPanel.this.getBackground();
                Color highlight = isSelected() ? selectedHoverFill : hoverFill;
                g.setColor(UiColors.mix(base, highlight, strength));
                g.fillRoundRect(0, 1, getWidth(), getHeight() - 2, 13, 13);
            }
            if (isSelected()) {
                g.setColor(selectedMark);
                g.fillRoundRect(3, (getHeight() - 17) / 2, 3, 17, 3, 3);
            }
            if (FocusCue.visible(this)) {
                g.setColor(theme.getTextPrimary());
                g.setStroke(new BasicStroke(1.5f));
                g.drawRoundRect(1, 2, getWidth() - 3, getHeight() - 5, 12, 12);
            }
        }
    }
}
