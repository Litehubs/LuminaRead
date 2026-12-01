package com.luminaread.ui;

import javax.swing.UIManager;
import javax.swing.plaf.ColorUIResource;
import java.awt.Color;

/** Palette defaults for platform controls created on demand by Swing dialogs. */
final class DialogColors {
    private DialogColors() {}

    static void apply(ThemePalette theme) {
        Color surface = theme.getSurface();
        Color card = theme.getCardBackground();
        Color text = theme.getTextPrimary();
        put(surface, "control", "Panel.background", "OptionPane.background", "Button.background",
                "CheckBox.background", "RadioButton.background", "ToolTip.background",
                "MenuBar.background", "Menu.background", "MenuItem.background", "PopupMenu.background");
        put(card, "TextField.background", "TextArea.background", "TextPane.background",
                "List.background", "Table.background", "Tree.background");
        put(text, "controlText", "textText", "Label.foreground", "OptionPane.messageForeground",
                "Button.foreground", "CheckBox.foreground", "RadioButton.foreground", "ToolTip.foreground",
                "TextField.foreground", "TextArea.foreground", "TextPane.foreground", "List.foreground",
                "Table.foreground", "Tree.foreground", "Menu.foreground", "MenuItem.foreground");
        put(theme.getAccent(), "TextField.selectionBackground", "TextArea.selectionBackground",
                "TextPane.selectionBackground", "List.selectionBackground", "Table.selectionBackground",
                "Tree.selectionBackground", "Menu.selectionBackground", "MenuItem.selectionBackground");
        put(theme.getTextOnAccent(), "TextField.selectionForeground", "TextArea.selectionForeground",
                "TextPane.selectionForeground", "List.selectionForeground", "Table.selectionForeground",
                "Tree.selectionForeground", "Menu.selectionForeground", "MenuItem.selectionForeground");
    }

    private static void put(Color color, String... keys) {
        var resource = new ColorUIResource(color);
        for (String key : keys) UIManager.put(key, resource);
    }
}
