package com.luminaread.ui;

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
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.File;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

final class BackupSection extends JPanel {
    private final LibraryStorageService library;
    private final LibraryBackup backup;
    private final JCheckBox includeBooks = new JCheckBox("Включить файлы книг");
    private final JButton export = new JButton("Создать копию");
    private final JButton restore = new JButton("Восстановить из архива");
    private final JLabel title = new JLabel("Резервная копия библиотеки");
    private final JLabel status = new JLabel("Сохраняет библиотеку, прогресс, закладки, цитаты и настройки.");

    BackupSection(LibraryStorageService library) {
        this.library = library;
        this.backup = new LibraryBackup(library);
        if (library.hasRestoreFailure()) {
            status.setText("Восстановление не завершилось. Открыта предыдущая библиотека.");
        }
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
        status.setAlignmentX(Component.LEFT_ALIGNMENT);

        add(title);
        add(Box.createVerticalStrut(6));
        add(actions);
        add(status);
        export.addActionListener(event -> export());
        restore.addActionListener(event -> inspect());
    }

    void applyTheme(ThemePalette theme) {
        setBackground(theme.getSurface());
        title.setForeground(theme.getTextPrimary());
        status.setForeground(theme.getTextSecondary());
        includeBooks.setForeground(theme.getTextPrimary());
        ModernUiFactory.stylePrimaryButton(export, theme);
        ModernUiFactory.styleFlatButton(restore, theme);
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
        run("Создаю резервную копию…", () -> backup.exportTo(target, files), summary -> {
            String message = "Копия сохранена. Книг в каталоге: " + summary.books();
            if (files) message += ". Файлов в архиве: " + summary.files();
            status.setText(message + ".");
        });
    }

    private void inspect() {
        var chooser = chooser("Выберите резервную копию LuminaRead");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path source = chooser.getSelectedFile().toPath();
        run("Проверяю архив…", () -> backup.inspect(source), preview -> confirm(source, preview));
    }

    private void confirm(Path source, LibraryBackup.Preview preview) {
        status.setText("Архив проверен.");
        if (!isShowing()) return;
        LibraryBackup.Summary summary = preview.summary();
        String message = """
                При следующем запуске библиотека, прогресс и настройки будут заменены данными из копии.

                Сейчас в библиотеке: %d книг, %d закладок, %d цитат.
                В архиве: %d книг, %d закладок, %d цитат, %d файлов книг.

                Если файла нет в архиве и он недоступен в текущей библиотеке,
                его расположение можно будет указать при открытии книги.
                """.formatted(library.getAllBooks().size(), library.getBookmarks(null).size(),
                library.getHighlights(null).size(), summary.books(), summary.bookmarks(), summary.quotes(), summary.files());
        Object[] choices = {"Восстановить при запуске", "Отмена"};
        int answer = JOptionPane.showOptionDialog(this, message, "Восстановление библиотеки",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choices, choices[1]);
        if (answer != 0) return;
        run("Подготавливаю восстановление…", () -> {
            backup.stageRestore(source, preview);
            return null;
        }, unused -> status.setText("Копия готова. Перезапустите LuminaRead, чтобы восстановить библиотеку."));
    }

    private static JFileChooser chooser(String title) {
        var chooser = FileDialogs.create();
        chooser.setDialogTitle(title);
        chooser.setFileFilter(new FileNameExtensionFilter("Резервная копия ZIP", "zip"));
        return chooser;
    }

    private <T> void run(String writing, Callable<T> operation, Consumer<T> success) {
        setBusy(true);
        status.setText(writing);
        library.writeAsync(() -> {
            try {
                T result = operation.call();
                SwingUtilities.invokeLater(() -> {
                    setBusy(false);
                    success.accept(result);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    setBusy(false);
                    status.setText("Операцию не удалось завершить.");
                    if (!isShowing()) return;
                    var details = new JTextArea(ex.getMessage(), 4, 42);
                    details.setLineWrap(true);
                    details.setWrapStyleWord(true);
                    details.setEditable(false);
                    JOptionPane.showMessageDialog(this, new JScrollPane(details),
                            "Ошибка резервного копирования", JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }

    private void setBusy(boolean busy) {
        export.setEnabled(!busy);
        restore.setEnabled(!busy);
        includeBooks.setEnabled(!busy);
    }
}
