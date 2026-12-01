package com.luminaread.ui;

import com.luminaread.service.catalog.ChapterUpdates;

import javax.swing.*;
import java.awt.*;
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
                cancel();
                return;
            }
            String language = languages == null ? "" : languages.getSelectedIndex() == 0 ? "ru" : "en";
            List<ChapterUpdates.Title> snapshot = titles.apply(language);
            if (snapshot.isEmpty()) return;
            setChecking(true);
            request.start(() -> ChapterUpdates.check(snapshot), this::showResults, this::showError);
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
        request.cancel();
        if (checking) setChecking(false);
    }

    private void setChecking(boolean active) {
        checking = active;
        check.setText(active ? "Отменить проверку" : "Проверить обновления");
        if (languages != null) languages.setEnabled(!active);
    }

    private void showResults(List<ChapterUpdates.Entry> results) {
        setChecking(false);
        JTextArea report = new JTextArea(report(results), Math.min(16, results.size() * 2 + 2), 46);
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
        JOptionPane.showMessageDialog(this, scroll, title, JOptionPane.PLAIN_MESSAGE);
    }

    private void showError(Throwable error) {
        setChecking(false);
        LOG.log(Level.WARNING, "Ошибка проверки обновлений", error);
        JOptionPane.showMessageDialog(this, "Не удалось проверить обновления избранного.",
                "Обновления в избранном", JOptionPane.ERROR_MESSAGE);
    }

    static String report(List<ChapterUpdates.Entry> entries) {
        StringBuilder text = new StringBuilder("Главы после сохранённой позиции\n");
        entries.stream().sorted(Comparator.comparing(entry -> entry.result().status()))
                .forEach(entry -> {
                    var result = entry.result();
                    String message = switch (result.status()) {
                        case NEW -> "Новых глав: " + result.newChapters() + " · " + result.latest();
                        case CAUGHT_UP -> "Новых глав нет";
                        case NOT_STARTED -> result.latest().isEmpty() ? "Чтение ещё не начато"
                                : "Чтение ещё не начато · " + result.latest();
                        case NO_CHAPTERS -> "Доступных глав нет";
                        case UNKNOWN_POSITION -> "Не удалось сравнить главы с сохранённой позицией";
                        case UNAVAILABLE -> "Не удалось загрузить главы";
                    };
                    text.append('\n').append(entry.name().replace('\n', ' ').replace('\r', ' '))
                            .append('\n').append(message).append('\n');
                });
        return text.toString();
    }
}
