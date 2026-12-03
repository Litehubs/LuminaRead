package com.luminaread.ui;

import com.luminaread.model.ReaderSettings;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Dialog;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.KeyEvent;
import java.util.function.Consumer;

final class ReaderTypographyDialog {
    private ReaderTypographyDialog() {}

    static void show(ReaderPanel owner, ReaderSettings s, ThemePalette currentTheme,
                     Consumer<ThemePalette> changeTheme, Runnable save, Runnable refresh) {
        JDialog dialog = new JDialog(
                SwingUtilities.getWindowAncestor(owner),
                "Настройки чтения и оформления",
                Dialog.ModalityType.APPLICATION_MODAL
        );
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.setLayout(new BorderLayout());
        dialog.getRootPane().registerKeyboardAction(event -> dialog.dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(18, 22, 18, 22));
        form.setBackground(currentTheme.getBackground());

        JComboBox<ThemePalette> themeCombo = new JComboBox<>(
                ThemePalette.PRESETS.values().toArray(new ThemePalette[0]));
        themeCombo.setSelectedItem(currentTheme);

        var fontCombo = new BookFontPicker(s.getFontFamily());

        JSlider fontSizeSlider = new JSlider(12, 36, s.getFontSize());
        fontSizeSlider.setMajorTickSpacing(4);
        fontSizeSlider.setPaintTicks(true);
        fontSizeSlider.setPaintLabels(true);

        JComboBox<String> lineHeightCombo = new JComboBox<>(new String[]{
                "1.2", "1.4", "1.6", "1.8", "2.0"
        });
        int lhIndex = (int) Math.round((s.getLineHeight() - 1.2) / 0.2);
        lineHeightCombo.setSelectedIndex(Math.max(0, Math.min(4, lhIndex)));

        JComboBox<String> alignCombo = new JComboBox<>(new String[]{
                "По левому краю", "По ширине страницы"
        });
        alignCombo.setSelectedIndex(s.getTextAlignment() == ReaderSettings.TextAlignment.LEFT ? 0 : 1);

        JSlider marginSlider = new JSlider(20, 180, s.getHorizontalMarginPx());
        marginSlider.setMajorTickSpacing(40);
        marginSlider.setPaintTicks(true);
        marginSlider.setPaintLabels(true);

        JComboBox<String> modeCombo = new JComboBox<>(new String[]{
                "Листание", "Вертикальная прокрутка"
        });
        modeCombo.setSelectedIndex(s.getReadingMode() == ReaderSettings.ReadingMode.PAGED ? 0 : 1);

        JCheckBox twoColCheck = new JCheckBox("Две страницы рядом", s.isTwoColumnSpread());
        JSlider autoScrollSpeedSlider = new JSlider(10, 150, s.getAutoScrollSpeed());
        JSlider ttsRateSlider = new JSlider(110, 300, s.getTtsRateWpm());

        addRow(form, "Цветовая тема", themeCombo, currentTheme);
        addRow(form, "Шрифт книги", fontCombo, currentTheme);
        addRow(form, "Размер шрифта, пт", fontSizeSlider, currentTheme);
        addRow(form, "Межстрочный интервал", lineHeightCombo, currentTheme);
        addRow(form, "Выравнивание текста", alignCombo, currentTheme);
        addRow(form, "Боковые поля, пиксели", marginSlider, currentTheme);
        addRow(form, "Режим чтения", modeCombo, currentTheme);
        addRow(form, "Книжный разворот", twoColCheck, currentTheme);
        addRow(form, "Скорость автопрокрутки", autoScrollSpeedSlider, currentTheme);
        addRow(form, "Скорость озвучки, слов в минуту", ttsRateSlider, currentTheme);

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 10));
        btnRow.setBackground(currentTheme.getSurface());
        btnRow.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, currentTheme.getBorder()));
        JButton cancelBtn = ModernUiFactory.createFlatButton("Отмена", currentTheme);
        cancelBtn.addActionListener(event -> dialog.dispose());
        JButton applyBtn = ModernUiFactory.createPrimaryButton("Применить настройки", currentTheme);
        applyBtn.addActionListener(e -> {
            ThemePalette chosenTheme = (ThemePalette) themeCombo.getSelectedItem();
            if (chosenTheme != null) {
                s.setThemeId(chosenTheme.getId());
                changeTheme.accept(chosenTheme);
            }
            s.setFontFamily((String) fontCombo.getSelectedItem());
            s.setFontSize(fontSizeSlider.getValue());
            double[] lhValues = {1.2, 1.4, 1.6, 1.8, 2.0};
            s.setLineHeight(lhValues[Math.max(0, lineHeightCombo.getSelectedIndex())]);
            s.setTextAlignment(alignCombo.getSelectedIndex() == 0
                    ? ReaderSettings.TextAlignment.LEFT
                    : ReaderSettings.TextAlignment.JUSTIFY);
            s.setHorizontalMarginPx(marginSlider.getValue());
            s.setReadingMode(modeCombo.getSelectedIndex() == 0
                    ? ReaderSettings.ReadingMode.PAGED
                    : ReaderSettings.ReadingMode.SCROLL);
            s.setTwoColumnSpread(twoColCheck.isSelected());
            s.setAutoScrollSpeed(autoScrollSpeedSlider.getValue());
            s.setTtsRateWpm(ttsRateSlider.getValue());

            int scaledChars = Math.max(900, Math.min(4800, (int) (2400.0 * 19.0 / s.getFontSize())));
            if (s.isTwoColumnSpread()) scaledChars = (int) (scaledChars * 0.85);
            s.setCharsPerPage(scaledChars);

            try {
                save.run();
            } catch (java.io.UncheckedIOException | SecurityException ex) {
                UiPersistenceErrors.show(dialog, "Не удалось сохранить настройки чтения.", ex);
                return;
            }
            refresh.run();
            dialog.dispose();
        });

        btnRow.add(cancelBtn);
        btnRow.add(applyBtn);
        dialog.getRootPane().setDefaultButton(applyBtn);
        dialog.add(form, BorderLayout.CENTER);
        dialog.add(btnRow, BorderLayout.SOUTH);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    private static void addRow(JPanel form, String text, JComponent control, ThemePalette theme) {
        JLabel label = new JLabel(text);
        label.setForeground(theme.getTextPrimary());
        label.setLabelFor(control);
        if (control instanceof JComboBox<?> combo) {
            ModernUiFactory.styleComboBox(combo, theme);
        } else if (control instanceof JCheckBox check) {
            ModernUiFactory.styleCheckBox(check, theme);
        } else if (control instanceof JSlider slider) {
            ModernUiFactory.styleSlider(slider, theme);
            if (slider.getLabelTable() != null) {
                var ticks = slider.getLabelTable().elements();
                while (ticks.hasMoreElements()) {
                    if (ticks.nextElement() instanceof JComponent tickLabel) tickLabel.setForeground(theme.getTextPrimary());
                }
            }
        } else {
            control.setOpaque(false);
            control.setForeground(theme.getTextPrimary());
        }
        var cell = new GridBagConstraints();
        cell.gridy = form.getComponentCount() / 2;
        cell.gridx = 0;
        cell.anchor = GridBagConstraints.LINE_START;
        cell.insets = new Insets(5, 0, 5, 14);
        form.add(label, cell);
        cell.gridx = 1;
        cell.weightx = 1;
        cell.fill = GridBagConstraints.HORIZONTAL;
        cell.insets = new Insets(5, 0, 5, 0);
        form.add(control, cell);
    }
}
