package com.luminaread.ui;

import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThemeContrastTest {
    @Test
    void neonCoastBackdropIsReadableAndLeavesTheReadingSurfacePlain() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var theme = ThemePalette.byId(NeonCoast.THEME_ID);
            assertEquals(NeonCoast.THEME_ID, theme.getId());
            var backdrop = new WorkspaceBackdrop(new CardLayout());
            backdrop.applyTheme(theme);
            backdrop.setSize(560, 440);
            var workspace = render(backdrop, theme.getBackground());
            assertNotEquals(workspace.getRGB(0, 0), workspace.getRGB(559, 439));
            for (int color : workspace.getRGB(0, 0, workspace.getWidth(), workspace.getHeight(), null, 0,
                    workspace.getWidth())) {
                var background = new Color(color);
                readable(theme, theme.getTextPrimary(), background);
                readable(theme, theme.getTextSecondary(), background);
                readable(theme, theme.getAccentText(), background);
            }

            backdrop.showView(true, true);
            var reader = render(backdrop, theme.getBackground());
            assertTrue(IntStream.of(reader.getRGB(0, 0, reader.getWidth(), reader.getHeight(), null, 0,
                    reader.getWidth())).allMatch(pixel -> pixel == theme.getBackground().getRGB()));
        });
    }

    @Test
    void textAndControlsStayReadableAcrossEveryPalette() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var combo = new JComboBox<>(new String[]{"Все коллекции", "Избранное"});
            var field = new JTextField("Поиск");
            var button = ModernUiFactory.createPrimaryButton("Открыть книгу", ThemePalette.byId(null));
            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                for (Color background : new Color[]{theme.getBackground(), theme.getCardBackground(),
                        theme.getSurface(), theme.getBackdrop(), theme.getStrongestBackdrop()}) {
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
                readable(theme, field.getDisabledTextColor(), field.getBackground());
                readable(theme, combo.getForeground(), combo.getBackground());
                var popup = assertInstanceOf(JPopupMenu.class, combo.getAccessibleContext().getAccessibleChild(0));
                var scroll = assertInstanceOf(JScrollPane.class, popup.getComponent(0));
                @SuppressWarnings("unchecked")
                var list = (JList<String>) assertInstanceOf(JList.class, scroll.getViewport().getView());
                assertEquals(theme.getCardBackground(), popup.getBackground());
                assertEquals(theme.getCardBackground(), scroll.getViewport().getBackground());
                readable(theme, list.getForeground(), list.getBackground());
                readable(theme, list.getSelectionForeground(), list.getSelectionBackground());
                assertTrue(UiColors.contrast(scroll.getVerticalScrollBar().getForeground(),
                        scroll.getVerticalScrollBar().getBackground()) >= 3, theme.getId());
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

    @Test
    void paintsDisabledChoicesAndButtonsWithReadableText() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                var check = new JCheckBox("Включить файлы книг");
                var radio = new JRadioButton("Две страницы рядом");
                var button = ModernUiFactory.createPrimaryButton("Открыть книгу", theme);
                ModernUiFactory.styleCheckBox(check, theme);
                ModernUiFactory.styleRadioButton(radio, theme);
                for (AbstractButton control : new AbstractButton[]{check, radio, button}) {
                    control.setFont(control.getFont().deriveFont(Font.BOLD, 18f));
                    control.setEnabled(false);
                    var rendered = paint(control, theme.getSurface());
                    assertTrue(hasColor(rendered, theme.getTextSecondary()), theme.getId() + " " + control.getText());
                    readable(theme, theme.getTextSecondary(), theme.getSurface());
                }

                button.setEnabled(true);
                button.getModel().setArmed(true);
                button.getModel().setPressed(true);
                var pressed = paint(button, theme.getSurface());
                var face = new Color(pressed.getRGB(8, pressed.getHeight() / 2));
                readable(theme, button.getForeground(), face);
                assertTrue(hasColor(pressed, theme.getControlBorder()), theme.getId());
            }
        });
    }

    @Test
    void separatesSliderThumbFromTrackAndStylesReadOnlyDialogText() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                var slider = new JSlider(0, 100, 50);
                slider.setPaintTicks(true);
                slider.setMajorTickSpacing(25);
                ModernUiFactory.styleSlider(slider, theme);
                var rendered = paint(slider, theme.getSurface());
                Color thumb = theme.getAccentText();
                Color outline = theme.getCardBackground();
                Color track = theme.getControlBorder();
                boolean separatesTrack = IntStream.range(0, rendered.getHeight()).anyMatch(y ->
                        rowHasColor(rendered, y, thumb) && rowHasColor(rendered, y, outline)
                                && rowHasColor(rendered, y, track));
                assertTrue(separatesTrack, theme.getId());
                readable(theme, thumb, outline);
                assertTrue(UiColors.contrast(outline, track) >= 3, theme.getId());

                var scroll = ModernUiFactory.dialogText("Резервная копия библиотеки", 3, 32, theme);
                var text = assertInstanceOf(JTextArea.class, scroll.getViewport().getView());
                assertFalse(text.isEditable());
                readable(theme, text.getForeground(), text.getBackground());
                readable(theme, text.getSelectedTextColor(), text.getSelectionColor());
                assertEquals(text.getBackground(), scroll.getViewport().getBackground());
            }
        });
    }

    private static BufferedImage paint(JComponent control, Color background) {
        control.setSize(220, Math.max(control.getPreferredSize().height, 30));
        return render(control, background);
    }

    private static BufferedImage render(JComponent control, Color background) {
        var image = new BufferedImage(control.getWidth(), control.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(background);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            control.paint(graphics);
            return image;
        } finally {
            graphics.dispose();
        }
    }

    private static boolean hasColor(BufferedImage image, Color color) {
        return IntStream.range(0, image.getHeight()).anyMatch(y -> rowHasColor(image, y, color));
    }

    private static boolean rowHasColor(BufferedImage image, int y, Color color) {
        return IntStream.range(0, image.getWidth()).anyMatch(x -> image.getRGB(x, y) == color.getRGB());
    }

    private static void readable(ThemePalette theme, Color text, Color background) {
        double ratio = UiColors.contrast(text, background);
        assertTrue(ratio >= 4.5, () -> theme.getId() + " contrast " + ratio + " for " + text + " on " + background);
    }
}
