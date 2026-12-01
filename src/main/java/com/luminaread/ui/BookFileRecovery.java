package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.service.LibraryStorageService;

import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/** Prompts for the moved file and reports the outcome on the Swing event thread. */
final class BookFileRecovery {
    private final LibraryStorageService library;
    private long request;

    BookFileRecovery(LibraryStorageService library) {
        this.library = library;
    }

    void choose(Component owner, Book book, Runnable saving, Runnable recovered, Consumer<Throwable> failed) {
        long selection = ++request;
        var chooser = FileDialogs.create();
        chooser.setDialogTitle("Укажите файл той же книги");
        if (chooser.showDialog(owner, "Восстановить путь") != JFileChooser.APPROVE_OPTION || selection != request) {
            return;
        }
        var path = chooser.getSelectedFile().toPath();
        boolean legacy = book.getContentFingerprint() == null;
        if (legacy && JOptionPane.showConfirmDialog(owner,
                "Книга добавлена в старой версии LuminaRead. Проверить совпадение файлов автоматически нельзя.\n"
                        + "Вы подтверждаете, что это та же книга и то же издание?",
                "Подтвердите файл книги", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }
        if (selection != request) return;
        saving.run();
        library.writeAsync(() -> {
            try {
                library.relocateBook(book, path, legacy);
            } catch (Exception ex) {
                throw new CompletionException(ex);
            }
        }).whenComplete((unused, error) -> SwingUtilities.invokeLater(() -> {
            // Leaving the reader suppresses its callback. An approved save still completes.
            if (selection != request) return;
            if (error == null) recovered.run();
            else failed.accept(error.getCause() == null ? error : error.getCause());
        }));
    }

    void dismiss() {
        request++;
    }
}
