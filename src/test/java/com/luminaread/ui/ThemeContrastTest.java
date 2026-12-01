package com.luminaread.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Color;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThemeContrastTest {
    @Test
    void textAndControlsStayReadableAcrossEveryPalette() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var combo = new JComboBox<>(new String[]{"Все коллекции", "Избранное"});
            var field = new JTextField("Поиск");
            var button = ModernUiFactory.createPrimaryButton("Открыть книгу", ThemePalette.byId(null));
            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                for (Color background : new Color[]{theme.getBackground(), theme.getCardBackground(),
                        theme.getSurface(), theme.getBackdrop()}) {
                    readable(theme, theme.getTextPrimary(), background);
                    readable(theme, theme.getTextSecondary(), background);
                    readable(theme, theme.getAccentText(), background);
                    assertTrue(UiColors.contrast(theme.getControlBorder(), background) >= 3, theme.getId());
                }
                ModernUiFactory.styleComboBox(combo, theme);
                ModernUiFactory.styleTextField(field, theme);
                ModernUiFactory.stylePrimaryButton(button, theme);
                readable(theme, button.getForeground(), button.getBackground());
                readable(theme, field.getForeground(), field.getBackground());
                readable(theme, field.getSelectedTextColor(), field.getSelectionColor());
                readable(theme, combo.getForeground(), combo.getBackground());
                var list = new JList<String>();
                for (boolean selected : new boolean[]{false, true}) {
                    JLabel row = (JLabel) combo.getRenderer()
                            .getListCellRendererComponent(list, combo.getItemAt(0), 0, selected, true);
                    readable(theme, row.getForeground(), row.getBackground());
                    assertEquals("Все коллекции", row.getText());
                }
                assertEquals(-1, button.getFont().canDisplayUpTo(button.getText()), theme.getId());
            }
        });
    }

    private static void readable(ThemePalette theme, Color text, Color background) {
        double ratio = UiColors.contrast(text, background);
        assertTrue(ratio >= 4.5, () -> theme.getId() + " contrast " + ratio + " for " + text + " on " + background);
    }
}
