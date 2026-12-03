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
    private ReportView resultView;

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
                resultView.text.append("\nПроверка отменена. Выше показаны полученные результаты.\n");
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
        if (resultView != null) resultView.applyTheme(theme);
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
            resultView = null;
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
        String title = "Обновления в избранном";
        if (languages != null) title += " · " + languages.getSelectedItem();
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this), title, Dialog.ModalityType.MODELESS);
        resultView = new ReportView(Math.min(16, titles.size() * 3 + 2), dialog::dispose, theme);
        JTextArea report = resultView.text;
        dialog.setContentPane(resultView);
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
        resultView.text.append("\nНе удалось завершить проверку обновлений избранного.\n");
    }

    private static final class ReportView extends JPanel {
        private final JTextArea text;
        private final JScrollPane scroll;
        private final JButton close;

        private ReportView(int rows, Runnable dismiss, ThemePalette theme) {
            super(new BorderLayout(0, 10));
            setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
            text = new JTextArea("Главы после сохранённой позиции\n", rows, 46);
            text.setEditable(false);
            text.setLineWrap(true);
            text.setWrapStyleWord(true);
            text.setFont(ModernUiFactory.uiFont(Font.PLAIN, 14));
            text.setCaretPosition(0);
            text.getAccessibleContext().setAccessibleName("Результаты проверки обновлений");
            scroll = new JScrollPane(text);
            add(scroll, BorderLayout.CENTER);
            close = ModernUiFactory.createFlatButton("Закрыть", theme);
            close.addActionListener(event -> dismiss.run());
            add(close, BorderLayout.SOUTH);
            applyTheme(theme);
        }

        private void applyTheme(ThemePalette theme) {
            setBackground(theme.getSurface());
            text.setForeground(theme.getTextPrimary());
            text.setCaretColor(theme.getTextPrimary());
            text.setBackground(theme.getCardBackground());
            text.setSelectionColor(theme.getAccent());
            text.setSelectedTextColor(theme.getTextOnAccent());
            text.setBorder(FocusCue.border(null, theme.getTextPrimary()));
            scroll.setBorder(BorderFactory.createLineBorder(theme.getControlBorder()));
            ModernUiFactory.styleScrollPane(scroll, theme);
            ModernUiFactory.styleFlatButton(close, theme);
        }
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
