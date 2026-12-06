package com.luminaread.ui;

import com.luminaread.AppVersion;
import com.luminaread.service.update.AppUpdates;
import com.luminaread.service.update.AppUpdates.Release;
import com.luminaread.util.SystemBrowser;
import com.luminaread.util.WrapLayout;

import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.IOException;
import java.net.URI;
import java.util.Optional;
import java.util.concurrent.Callable;

final class AppUpdatesSection extends JPanel {
    @FunctionalInterface
    interface Browser {
        void open(URI uri) throws IOException;
    }

    private final Optional<String> installed;
    private final Callable<Release> fetch;
    private final Browser browser;
    private final LatestSwingRequest<Release> checkRequest = new LatestSwingRequest<>();
    private final LatestSwingRequest<Void> openRequest = new LatestSwingRequest<>();
    private final JLabel current = new JLabel();
    private final JLabel status = new JLabel();
    private final JButton check = ModernUiFactory.createFlatButton("Проверить обновления", ThemePalette.byId(null));
    private final JButton download = ModernUiFactory.createFlatButton("", ThemePalette.byId(null));
    private final JScrollPane notesPane = ModernUiFactory.dialogText("", 4, 30, ThemePalette.byId(null));
    private final JTextArea notes = (JTextArea) notesPane.getViewport().getView();
    private URI target;

    AppUpdatesSection() {
        this(AppVersion.current(), () -> new AppUpdates().check(), SystemBrowser::open);
    }

    AppUpdatesSection(Optional<String> installed, Callable<Release> fetch, Browser browser) {
        this.installed = installed;
        this.fetch = fetch;
        this.browser = browser;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setAlignmentX(Component.LEFT_ALIGNMENT);
        setOpaque(false);
        current.setText(installed.map(v -> "Установленная версия — " + v).orElse("Установленная версия неизвестна."));
        current.setAlignmentX(Component.LEFT_ALIGNMENT);
        status.setAlignmentX(Component.LEFT_ALIGNMENT);
        current.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        status.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        notes.getAccessibleContext().setAccessibleName("Изменения в выпуске");
        notesPane.setAlignmentX(Component.LEFT_ALIGNMENT);
        notesPane.setMaximumSize(new Dimension(Integer.MAX_VALUE, notesPane.getPreferredSize().height));
        notesPane.setVisible(false);
        download.setVisible(false);
        check.addActionListener(event -> check());
        download.addActionListener(event -> openDownload());
        var actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 6));
        actions.setOpaque(false);
        actions.setAlignmentX(Component.LEFT_ALIGNMENT);
        actions.add(check);
        actions.add(download);
        add(current);
        add(actions);
        add(status);
        add(notesPane);
    }

    private void check() {
        check.setEnabled(false);
        target = null;
        download.setVisible(false);
        notesPane.setVisible(false);
        status.setText("Проверяю обновления…");
        checkRequest.start(fetch, this::showRelease, error -> {
            status.setText("Не удалось проверить обновления. Попробуйте ещё раз.");
            check.setEnabled(true);
        });
    }

    private void showRelease(Release release) {
        boolean canDownload = installed.map(v -> AppUpdates.isNewer(release.version(), v)).orElse(true);
        if (installed.isEmpty()) {
            status.setText("Последний выпуск — " + release.version() + ".");
        } else if (canDownload) {
            status.setText("Доступна новая версия — " + release.version() + ".");
        } else {
            status.setText("Обновлений нет. Последний выпуск — " + release.version() + ".");
        }
        notes.setText(release.notes().isBlank() ? "Для этого выпуска нет описания изменений." : release.notes());
        notes.setCaretPosition(0);
        notesPane.setVisible(true);
        if (canDownload) {
            target = release.download();
            download.setText(release.packageName().isBlank() ? "Открыть страницу выпуска" : "Скачать " + release.packageName());
            download.setVisible(true);
        }
        check.setEnabled(true);
        revalidate();
    }

    private void openDownload() {
        URI uri = target;
        if (uri == null) return;
        check.setEnabled(false);
        download.setEnabled(false);
        status.setText("Открываю ссылку в браузере…");
        openRequest.start(() -> {
            browser.open(uri);
            return null;
        }, unused -> finishOpening("Ссылка открыта в браузере."),
                error -> finishOpening("Не удалось открыть браузер. Попробуйте ещё раз."));
    }

    private void finishOpening(String message) {
        status.setText(message);
        check.setEnabled(true);
        download.setEnabled(true);
    }

    void applyTheme(ThemePalette theme) {
        current.setForeground(theme.getTextSecondary());
        status.setForeground(theme.getTextPrimary());
        ModernUiFactory.styleFlatButton(check, theme);
        ModernUiFactory.stylePrimaryButton(download, theme);
        notes.setBackground(theme.getCardBackground());
        ModernUiFactory.styleTextColors(notes, theme);
        notesPane.getViewport().setBackground(theme.getCardBackground());
        notesPane.setBorder(FocusCue.border(theme.getControlBorder(), theme.getTextPrimary(), notes));
        ModernUiFactory.styleScrollPane(notesPane, theme);
    }

    void disposeResources() {
        checkRequest.cancel();
        openRequest.cancel();
        check.setEnabled(false);
        download.setEnabled(false);
        target = null;
    }
}
