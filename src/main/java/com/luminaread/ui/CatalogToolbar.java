package com.luminaread.ui;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.Component;
import java.awt.Container;

final class CatalogToolbar {
    private CatalogToolbar() {}

    static void apply(JPanel bar, ThemePalette theme) {
        bar.setBackground(theme.getSurface());
        styleControls(bar, theme);
    }

    private static void styleControls(Container row, ThemePalette theme) {
        for (Component component : row.getComponents()) {
            if (component instanceof JPanel group) styleControls(group, theme);
            else if (component instanceof JLabel label) label.setForeground(theme.getTextPrimary());
            else if (component instanceof JButton button) ModernUiFactory.styleFlatButton(button, theme);
        }
    }

    static void styleMode(JButton button, boolean selected, ThemePalette theme) {
        button.setSelected(selected);
        if (selected) ModernUiFactory.stylePrimaryButton(button, theme);
        else ModernUiFactory.styleFlatButton(button, theme);
    }
}
