package com.luminaread.ui;

import com.luminaread.service.YandexAuthService;
import com.luminaread.service.YandexAuthService.Account;
import com.luminaread.service.YandexAuthService.Login;
import com.luminaread.service.YandexAuthService.Profile;
import com.luminaread.service.YandexAuthService.Remember;
import com.luminaread.service.YandexAuthService.Status;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.Font;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

final class AuthDialog extends JDialog {
    private final YandexAuthService auth = YandexAuthService.getInstance();
    private final LatestSwingRequest<Profile> request = new LatestSwingRequest<>();
    private final Consumer<Account> accountListener = this::accountChanged;
    private final JLabel title = new JLabel();
    private final JLabel name = new JLabel();
    private final JLabel email = new JLabel();
    private final JLabel hint = new JLabel("Подтвердите вход в браузере и вернитесь в LuminaRead.");
    private final JTextArea status = new JTextArea(3, 38);
    private final JButton signIn;
    private final JButton signOut;
    private final JButton cancel;
    private final JCheckBox remember = new JCheckBox("Запомнить профиль на этом устройстве");

    private boolean loading = true;
    private boolean loadFailed;
    private boolean busy;
    private Login login;

    static void show(Component parent, ThemePalette theme) {
        new AuthDialog(parent, theme).setVisible(true);
    }

    private AuthDialog(Component parent, ThemePalette theme) {
        super(parent == null ? null : SwingUtilities.getWindowAncestor(parent),
                "Яндекс ID", Dialog.ModalityType.APPLICATION_MODAL);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setResizable(false);

        signIn = ModernUiFactory.createPrimaryButton("Войти в браузере", theme);
        signOut = ModernUiFactory.createFlatButton("Выйти", theme);
        cancel = ModernUiFactory.createFlatButton("Отменить вход", theme);
        signIn.addActionListener(event -> signIn());
        signOut.addActionListener(event -> signOut());
        cancel.addActionListener(event -> dispose());

        var panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBackground(theme.getCardBackground());
        panel.setBorder(new EmptyBorder(20, 24, 20, 24));

        title.setFont(ModernUiFactory.uiFont(Font.BOLD, 16));
        title.setForeground(theme.getTextPrimary());
        panel.add(title);
        panel.add(Box.createVerticalStrut(8));

        name.setForeground(theme.getTextPrimary());
        email.setForeground(theme.getTextSecondary());
        for (JLabel label : new JLabel[]{name, email}) {
            label.setPreferredSize(new Dimension(404, label.getFontMetrics(label.getFont()).getHeight()));
            panel.add(label);
        }

        hint.setForeground(theme.getTextSecondary());
        panel.add(hint);
        panel.add(Box.createVerticalStrut(8));

        remember.setOpaque(false);
        remember.setForeground(theme.getTextPrimary());
        remember.getAccessibleContext().setAccessibleDescription(
                "Позволяет восстановить вход из системного хранилища при следующем запуске.");
        panel.add(remember);
        panel.add(signIn);
        panel.add(signOut);
        panel.add(cancel);

        status.setOpaque(false);
        status.setEditable(false);
        status.setLineWrap(true);
        status.setWrapStyleWord(true);
        status.setAlignmentX(Component.LEFT_ALIGNMENT);
        status.setFont(ModernUiFactory.uiFont(Font.PLAIN, 12));
        status.setForeground(theme.getTextPrimary());
        panel.add(Box.createVerticalStrut(8));
        panel.add(status);

        add(panel);
        status.setText("Проверяю сохранённый вход…");
        showAccount(auth.account());
        setLocationRelativeTo(parent);

        auth.addListener(accountListener);
        auth.ready().whenComplete((ignored, error) -> SwingUtilities.invokeLater(() -> {
            if (!isDisplayable()) return;
            loading = false;
            Account account = auth.account();
            loadFailed = error != null && account.status() == Status.SIGNED_OUT;
            remember.setSelected(account.remember() != Remember.NONE);
            status.setText(loadFailed ? AuthMessages.failure(unwrap(error)) : accountNote(account));
            showAccount(account);
        }));
    }

    private void accountChanged(Account account) {
        if (!isDisplayable()) return;
        if (!busy && !loading && !loadFailed) status.setText(accountNote(account));
        showAccount(account);
    }

    private void showAccount(Account account) {
        boolean verified = account.status() == Status.VERIFIED;
        boolean saved = account.status() == Status.SAVED;
        title.setText(switch (account.status()) {
            case VERIFIED -> "Выполнен вход через Яндекс ID";
            case SAVED -> "Сохранённый профиль Яндекс ID";
            case SIGNED_OUT -> "Вход через Яндекс ID";
        });
        Profile profile = account.profile();
        name.setVisible(profile != null);
        name.setText(profile == null ? "" : "Аккаунт: " + profile.title());
        name.setToolTipText(profile == null ? null : name.getText());
        boolean hasEmail = profile != null && !profile.defaultEmail().isBlank();
        email.setVisible(hasEmail);
        email.setText(hasEmail ? "Почта: " + profile.defaultEmail() : "");
        email.setToolTipText(hasEmail ? email.getText() : null);

        hint.setVisible(!verified);
        remember.setVisible(!verified);
        signIn.setVisible(!verified);
        signOut.setVisible(verified || saved || loadFailed);
        cancel.setVisible(login != null);
        signIn.setText(saved ? "Войти снова в браузере" : "Войти в браузере");
        signOut.setText(verified ? "Выйти" : "Удалить сохранённые данные");
        signIn.setEnabled(!loading && !busy);
        signOut.setEnabled(!loading && !busy);
        remember.setEnabled(!loading && !busy);
        pack();
    }

    private static String accountNote(Account account) {
        if (account.status() == Status.VERIFIED && account.remember() == Remember.PROFILE) {
            return "Профиль сохранён. После перезапуска потребуется вход в браузере.";
        }
        if (account.status() == Status.SAVED) {
            return "Чтобы снова подключить аккаунт, войдите в браузере.";
        }
        return "";
    }

    private void signIn() {
        Login attempt = auth.beginLogin(remember.isSelected());
        login = attempt;
        cancel.setEnabled(true);
        busy = true;
        status.setText("Ожидание входа в браузере…");
        showAccount(auth.account());
        request.start(attempt::run, profile -> {
            if (!isDisplayable()) return;
            login = null;
            busy = false;
            Account account = auth.account();
            if (account.status() != Status.VERIFIED || account.remember() != Remember.PROFILE) {
                dispose();
                return;
            }
            loadFailed = false;
            status.setText(accountNote(account));
            showAccount(account);
        }, this::showError);
    }

    private void signOut() {
        busy = true;
        status.setText("Завершаю выход…");
        showAccount(auth.account());
        request.start(() -> {
            auth.logout();
            return null;
        }, ignored -> dispose(), this::showError);
    }

    private void showError(Throwable error) {
        if (!isDisplayable()) return;
        login = null;
        busy = false;
        String message = error instanceof CancellationException ? "Вход отменён." : AuthMessages.failure(error);
        status.setText(message);
        showAccount(auth.account());
    }

    private static Throwable unwrap(Throwable error) {
        return error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
    }

    @Override public void dispose() {
        if (login != null && !login.cancel()) {
            cancel.setEnabled(false);
            status.setText("Завершаю сохранение входа…");
            return;
        }
        auth.removeListener(accountListener);
        if (login != null) {
            login = null;
            request.cancel();
        }
        super.dispose();
    }
}
