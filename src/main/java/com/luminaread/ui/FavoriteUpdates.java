package com.luminaread.ui;

import com.luminaread.service.catalog.ChapterUpdates;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Owns the controls and the lifetime of a single check in a favorites view. */
final class FavoriteUpdates extends JPanel {
    private static final Logger LOG = Logger.getLogger(FavoriteUpdates.class.getName());
    private final LatestSwingRequest<List<ChapterUpdates.Entry>> request = new LatestSwingRequest<>();
    private final JButton check = new JButton("Проверить обновления");
    private final JComboBox<String> languages;
    private final JLabel languageLabel = new JLabel("Язык глав:");
    private ThemePalette theme = ThemePalette.byId(null);
    private boolean checking;
    private long run;
    private JDialog resultDialog;
    private JTextArea resultText;

    FavoriteUpdates(boolean chooseLanguage, Function<String, List<ChapterUpdates.Title>> titles) {
        super(new FlowLayout(FlowLayout.LEFT, 8, 0));
        setOpaque(false);
        setAlignmentX(Component.LEFT_ALIGNMENT);
        setVisible(false);
        if (chooseLanguage) {
            languages = new JComboBox<>(new String[]{"Русский", "Английский"});
            languageLabel.setLabelFor(languages);
            add(languageLabel);
            add(languages);
        } else {
            languages = null;
        }
        add(check);
        check.addActionListener(event -> {
            if (checking) {
                stopCheck();
                resultText.append("\nПроверка отменена. Выше показаны полученные результаты.\n");
                return;
            }
            String language = languages == null ? "" : languages.getSelectedIndex() == 0 ? "ru" : "en";
            List<ChapterUpdates.Title> snapshot = titles.apply(language);
            if (snapshot.isEmpty()) return;
            startCheck(snapshot);
        });
    }

    void applyTheme(ThemePalette palette) {
        theme = palette;
        ModernUiFactory.styleFlatButton(check, theme);
        if (languages != null) {
            languageLabel.setForeground(theme.getTextSecondary());
            ModernUiFactory.styleComboBox(languages, theme);
        }
    }

    void showInFavorites(boolean favorites, boolean hasTitles) {
        cancel();
        setVisible(favorites);
        check.setEnabled(hasTitles);
        if (languages != null) languages.setEnabled(hasTitles);
    }

    void cancel() {
        stopCheck();
        if (resultDialog != null) {
            resultDialog.dispose();
            resultDialog = null;
            resultText = null;
        }
    }

    private void stopCheck() {
        run++;
        request.cancel();
        if (checking) setChecking(false);
    }

    private void setChecking(boolean active) {
        checking = active;
        check.setText(active ? "Отменить проверку" : "Проверить обновления");
        if (languages != null) languages.setEnabled(!active);
    }

    private void startCheck(List<ChapterUpdates.Title> titles) {
        cancel();
        long version = run;
        setChecking(true);
        JTextArea report = new JTextArea("Главы после сохранённой позиции\n", Math.min(16, titles.size() * 3 + 2), 46);
        report.setEditable(false);
        report.setLineWrap(true);
        report.setWrapStyleWord(true);
        report.setFont(ModernUiFactory.uiFont(Font.PLAIN, 14));
        report.setForeground(theme.getTextPrimary());
        report.setBackground(theme.getCardBackground());
        report.setSelectionColor(theme.getAccent());
        report.setSelectedTextColor(theme.getTextOnAccent());
        report.setCaretPosition(0);
        report.getAccessibleContext().setAccessibleName("Результаты проверки обновлений");
        String title = "Обновления в избранном";
        if (languages != null) title += " · " + languages.getSelectedItem();
        JScrollPane scroll = new JScrollPane(report);
        ModernUiFactory.styleScrollPane(scroll, theme);
        resultText = report;
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this), title, Dialog.ModalityType.MODELESS);
        JPanel content = new JPanel(new BorderLayout(0, 10));
        content.setBackground(theme.getSurface());
        content.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
        content.add(scroll, BorderLayout.CENTER);
        JButton close = ModernUiFactory.createFlatButton("Закрыть", theme);
        close.addActionListener(event -> dialog.dispose());
        content.add(close, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.getRootPane().registerKeyboardAction(event -> dialog.dispose(),
                KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                if (resultDialog == dialog) cancel();
            }
        });
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        resultDialog = dialog;
        request.start(() -> ChapterUpdates.check(titles, entry -> SwingUtilities.invokeLater(() -> {
            if (version == run && checking) report.append(formatEntry(entry));
        })), results -> {
            setChecking(false);
            report.setText(report(results));
            report.setCaretPosition(0);
        }, this::showError);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void showError(Throwable error) {
        setChecking(false);
        LOG.log(Level.WARNING, "Ошибка проверки обновлений", error);
        resultText.append("\nНе удалось завершить проверку обновлений избранного.\n");
    }

    static String report(List<ChapterUpdates.Entry> entries) {
        StringBuilder text = new StringBuilder("Главы после сохранённой позиции\n");
        entries.stream().sorted(Comparator.comparing(entry -> entry.result().status()))
                .forEach(entry -> text.append(formatEntry(entry)));
        return text.toString();
    }

    private static String formatEntry(ChapterUpdates.Entry entry) {
        var result = entry.result();
        String message = switch (result.status()) {
            case NEW -> "Новых глав: " + result.newChapters() + " · " + result.latest();
            case CAUGHT_UP -> "Новых глав нет";
            case NOT_STARTED -> result.latest().isEmpty() ? "Чтение ещё не начато"
                    : "Чтение ещё не начато · " + result.latest();
            case NO_CHAPTERS -> "Доступных глав нет";
            case UNKNOWN_POSITION -> "Не удалось сравнить главы с сохранённой позицией";
            case UNAVAILABLE -> "Не удалось загрузить главы";
            case TIMED_OUT -> "Не проверено за отведённое время";
        };
        return "\n" + entry.name().replace('\n', ' ').replace('\r', ' ') + "\n" + message + "\n";
    }
}
