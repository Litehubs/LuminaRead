package com.luminaread.ui;

import com.luminaread.model.ReaderSettings;
import com.luminaread.service.LibraryBackup;
import com.luminaread.service.LibraryStorageService;
import com.luminaread.util.WrapLayout;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.File;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class BackupSection extends JPanel {
    private final LibraryStorageService library;
    private final LibraryBackup backup;
    private final Runnable onLibraryMerged;
    private final JCheckBox includeBooks = new JCheckBox("Включить файлы книг");
    private final JButton export = new JButton("Создать копию");
    private final JButton restore = new JButton("Восстановить из архива");
    private final JButton merge = new JButton("Объединить с архивом");
    private final JButton retry = new JButton("Повторить восстановление");
    private final JButton discard = new JButton("Отменить восстановление");
    private final JButton failureDetails = new JButton("Причина сбоя");
    private final JButton cancel = new JButton("Отменить");
    private final JLabel title = new JLabel("Резервная копия библиотеки");
    private final JLabel status = new JLabel("Сохраняет библиотеку, прогресс, закладки, цитаты и настройки.");
    private final JLabel restoreStatus = new JLabel();
    private final JPanel recovery = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 4));
    private BackupTask<?> active;
    private boolean closed;

    BackupSection(LibraryStorageService library, Runnable onLibraryMerged) {
        this.library = library;
        this.backup = new LibraryBackup(library);
        this.onLibraryMerged = onLibraryMerged;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setAlignmentX(Component.LEFT_ALIGNMENT);
        title.setFont(ModernUiFactory.uiFont(Font.BOLD, 16));
        includeBooks.setOpaque(false);

        var actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 4));
        actions.setOpaque(false);
        actions.setAlignmentX(Component.LEFT_ALIGNMENT);
        actions.add(includeBooks);
        actions.add(export);
        actions.add(restore);
        actions.add(merge);
        actions.add(cancel);
        recovery.setOpaque(false);
        recovery.setAlignmentX(Component.LEFT_ALIGNMENT);
        recovery.add(restoreStatus);
        recovery.add(failureDetails);
        recovery.add(retry);
        recovery.add(discard);
        cancel.addActionListener(event -> stop());
        status.setAlignmentX(Component.LEFT_ALIGNMENT);

        add(title);
        add(Box.createVerticalStrut(6));
        add(actions);
        add(recovery);
        add(status);
        export.addActionListener(event -> export());
        restore.addActionListener(event -> inspect());
        merge.addActionListener(event -> inspectMerge());
        retry.addActionListener(event -> retry());
        discard.addActionListener(event -> discard());
        failureDetails.addActionListener(event -> showDetails(library.restoreStatus().failure(),
                "Причина сбоя восстановления"));
        setBusy(false);
        refreshRestore();
    }

    void applyTheme(ThemePalette theme) {
        setBackground(theme.getSurface());
        title.setForeground(theme.getTextPrimary());
        status.setForeground(theme.getTextSecondary());
        restoreStatus.setForeground(theme.getTextSecondary());
        ModernUiFactory.styleCheckBox(includeBooks, theme);
        ModernUiFactory.stylePrimaryButton(export, theme);
        ModernUiFactory.styleFlatButton(restore, theme);
        ModernUiFactory.styleFlatButton(merge, theme);
        ModernUiFactory.styleFlatButton(retry, theme);
        ModernUiFactory.styleFlatButton(discard, theme);
        ModernUiFactory.styleFlatButton(failureDetails, theme);
        ModernUiFactory.styleFlatButton(cancel, theme);
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(theme.getBorder(), 1, true),
                BorderFactory.createEmptyBorder(16, 18, 16, 18)));
    }

    private void export() {
        var chooser = chooser("Куда сохранить резервную копию");
        chooser.setSelectedFile(new File("LuminaRead-" + LocalDate.now() + ".zip"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path selected = chooser.getSelectedFile().toPath();
        Path target = selected.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")
                ? selected : selected.resolveSibling(selected.getFileName() + ".zip");
        boolean files = includeBooks.isSelected();
        var settings = new ReaderSettings(library.getSettings());
        run("Создаю резервную копию…", (cancelled, progress) -> {
            library.awaitWrites();
            return backup.exportTo(target, files, settings, cancelled, progress);
        }, summary -> {
            String message = "Копия сохранена. Книг в каталоге: " + summary.books();
            if (files) message += ". Файлов в архиве: " + summary.files();
            status.setText(message + ".");
        });
    }

    private void inspect() {
        var chooser = chooser("Выберите резервную копию LuminaRead");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path source = chooser.getSelectedFile().toPath();
        run("Проверяю архив…", (cancelled, progress) -> backup.inspect(source, cancelled), preview -> confirm(source, preview));
    }

    private void confirm(Path source, LibraryBackup.Preview preview) {
        status.setText("Архив проверен.");
        if (!isShowing()) return;
        boolean replacing = library.restoreStatus().pending();
        LibraryBackup.Summary summary = preview.summary();
        String message = """
                При следующем запуске библиотека, прогресс и настройки будут заменены данными из копии.

                Сейчас в библиотеке: %d книг, %d закладок, %d цитат.
                В архиве: %d книг, %d закладок, %d цитат, %d файлов книг.

                Если файла нет в архиве и он недоступен в текущей библиотеке,
                его расположение можно будет указать при открытии книги.
                """.formatted(library.getAllBooks().size(), library.getBookmarks(null).size(),
                library.getHighlights(null).size(), summary.books(), summary.bookmarks(), summary.quotes(), summary.files());
        if (replacing) message = "Этот архив заменит ранее запланированное восстановление.\n\n" + message;
        Object[] choices = {replacing ? "Заменить копию для восстановления" : "Восстановить при запуске", "Отмена"};
        int answer = JOptionPane.showOptionDialog(this, message, "Восстановление библиотеки",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choices, choices[1]);
        if (answer != 0) return;
        run("Подготавливаю восстановление…", (cancelled, progress) -> {
            if (replacing) backup.replaceRestore(source, preview, cancelled);
            else backup.stageRestore(source, preview, cancelled);
            return null;
        }, unused -> status.setText("Копия готова."));
    }

    private void inspectMerge() {
        var chooser = chooser("Выберите архив для объединения библиотек");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path source = chooser.getSelectedFile().toPath();
        run("Проверяю архив для объединения…", (cancelled, progress) -> backup.inspectMerge(source, cancelled),
                preview -> confirmMerge(source, preview));
    }

    private void confirmMerge(Path source, LibraryBackup.MergePreview preview) {
        status.setText("Архив проверен.");
        if (!isShowing()) return;
        var summary = preview.summary();
        String message = """
                Книги, позиции чтения и настройки в текущей библиотеке сохранятся.
                Книги, закладки и цитаты из архива будут добавлены без дубликатов, а коллекции пополнятся.
                Изменения вступят в силу сразу после объединения.

                Новые книги: %d. Дубликаты книг: %d.
                Пропущено книг: %d. Новые книги без файла в архиве: %d.
                Файлы для восстановления у книг на полке: %d.
                Новые закладки: %d. Новые цитаты: %d.
                Новые коллекции: %d. Коллекции для пополнения: %d.
                Пропущено закладок и цитат: %d.
                """.formatted(summary.addedBooks(), summary.duplicates(), summary.skippedBooks(),
                summary.missingFiles(), summary.recoveredFiles(), summary.addedBookmarks(), summary.addedQuotes(),
                summary.addedCollections(), summary.updatedCollections(), summary.skippedNotes());
        if (!preview.issues().isEmpty()) {
            message += "\nДубликаты, пропуски и конфликты\n• " + String.join("\n• ", preview.issues());
        }
        var details = new JTextArea(message, 12, 48);
        details.setEditable(false);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        details.setCaretPosition(0);
        var scroll = new JScrollPane(details);
        Object[] choices = {"Объединить", "Отмена"};
        int answer = JOptionPane.showOptionDialog(this, scroll, "Объединение библиотек",
                JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, choices, choices[1]);
        if (answer != 0) return;
        run("Объединяю библиотеки…", (cancelled, progress) -> backup.merge(source, preview, cancelled),
                (result, cancelRequested) -> {
                    status.setText("Добавлено книг: %d, закладок: %d, цитат: %d. Восстановлено файлов: %d."
                            .formatted(result.addedBooks(), result.addedBookmarks(), result.addedQuotes(),
                                    result.recoveredFiles()));
                    onLibraryMerged.run();
                });
    }

    private void retry() {
        run("Проверяю отложенное восстановление…", (cancelled, progress) -> {
            library.awaitWrites();
            library.retryRestore(cancelled);
            return null;
        }, unused -> status.setText("Копия проверена и готова к восстановлению."));
    }

    private void discard() {
        if (JOptionPane.showConfirmDialog(this,
                "Отменить отложенное восстановление? Библиотека и архив останутся доступны.",
                "Отмена восстановления", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        run("Отменяю восстановление…", (cancelled, progress) -> {
            if (cancelled.getAsBoolean()) throw new InterruptedIOException("Операция отменена.");
            library.cancelRestore();
            return null;
        }, unused -> status.setText("Запланированное восстановление отменено."));
    }

    private void refreshRestore() {
        var current = library.restoreStatus();
        boolean pending = current.pending();
        boolean failed = pending && !current.failure().isBlank();
        restore.setText(pending ? "Выбрать другой архив" : "Восстановить из архива");
        merge.setToolTipText(pending ? "Завершите или отмените отложенное восстановление." : null);
        restoreStatus.setText(failed ? "Восстановление не удалось. Открыта предыдущая библиотека."
                : "Перезапустите LuminaRead, чтобы восстановить библиотеку.");
        failureDetails.setVisible(failed);
        retry.setVisible(failed);
        recovery.setVisible(pending);
    }

    private static JFileChooser chooser(String title) {
        var chooser = FileDialogs.create();
        chooser.setDialogTitle(title);
        chooser.setFileFilter(new FileNameExtensionFilter("Резервная копия ZIP", "zip"));
        return chooser;
    }

    CompletableFuture<Void> stop() {
        if (active == null) return CompletableFuture.completedFuture(null);
        active.cancelRequested = true;
        cancel.setEnabled(false);
        status.setText("Отменяю операцию…");
        return active.finished;
    }

    void disposeResources() {
        closed = true;
        stop();
    }

    private <T> void run(String writing, Operation<T> operation, Consumer<T> success) {
        run(writing, operation, (result, cancelRequested) -> {
            if (cancelRequested) status.setText("Операция завершена.");
            else success.accept(result);
        });
    }

    private <T> void run(String writing, Operation<T> operation, BiConsumer<T, Boolean> success) {
        if (active != null || closed) return;
        setBusy(true);
        status.setText(writing);
        active = new BackupTask<>(writing, operation, success);
        active.execute();
    }

    @FunctionalInterface
    private interface Operation<T> {
        T run(BooleanSupplier cancelled, IntConsumer progress) throws Exception;
    }

    private final class BackupTask<T> extends SwingWorker<T, Integer> {
        private final String message;
        private final Operation<T> operation;
        private final BiConsumer<T, Boolean> success;
        private final CompletableFuture<Void> finished = new CompletableFuture<>();
        private volatile boolean cancelRequested;

        private BackupTask(String message, Operation<T> operation, BiConsumer<T, Boolean> success) {
            this.message = message;
            this.operation = operation;
            this.success = success;
        }

        @Override protected T doInBackground() throws Exception {
            return operation.run(() -> cancelRequested, percent -> publish(percent));
        }

        @Override protected void process(java.util.List<Integer> updates) {
            if (!cancelRequested && !closed && active == this) {
                status.setText(message + " " + updates.get(updates.size() - 1) + "%");
            }
        }

        @Override protected void done() {
            active = null;
            finished.complete(null);
            if (closed) return;
            setBusy(false);
            refreshRestore();
            try {
                success.accept(get(), cancelRequested);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                status.setText("Операция прервана.");
            } catch (ExecutionException ex) {
                if (ex.getCause() instanceof InterruptedIOException && cancelRequested) {
                    status.setText("Операция отменена.");
                    return;
                }
                status.setText("Операцию не удалось завершить.");
                if (!isShowing() || cancelRequested) return;
                showDetails(ex.getCause().getMessage(), "Ошибка резервного копирования");
            }
        }
    }

    private void setBusy(boolean busy) {
        export.setEnabled(!busy);
        restore.setEnabled(!busy);
        merge.setEnabled(!busy && !library.restoreStatus().pending());
        retry.setEnabled(!busy);
        discard.setEnabled(!busy);
        failureDetails.setEnabled(!busy);
        includeBooks.setEnabled(!busy);
        cancel.setEnabled(busy);
        cancel.setVisible(busy);
    }

    private void showDetails(String reason, String title) {
        var details = new JTextArea(reason, 4, 42);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        details.setEditable(false);
        JOptionPane.showMessageDialog(this, new JScrollPane(details), title, JOptionPane.ERROR_MESSAGE);
    }
}
