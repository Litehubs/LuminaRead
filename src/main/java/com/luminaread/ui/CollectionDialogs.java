package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.model.BookCollection;
import com.luminaread.service.LibraryStorageService;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

final class CollectionDialogs {
    private final Component owner;
    private final LibraryStorageService library;
    private final Runnable changed;
    private final Supplier<ThemePalette> theme;

    CollectionDialogs(Component owner, LibraryStorageService library, Runnable changed, Supplier<ThemePalette> theme) {
        this.owner = owner;
        this.library = library;
        this.changed = changed;
        this.theme = theme;
    }

    void manage(String selectedId) {
        var selected = library.getCollections().stream().filter(c -> c.id().equals(selectedId)).findFirst();
        if (selected.isEmpty()) {
            create();
            return;
        }
        BookCollection collection = selected.get();
        Object[] actions = {"Создать", "Переименовать", "Удалить", "Закрыть"};
        int action = JOptionPane.showOptionDialog(owner, ModernUiFactory.plainTextLabel(collection.name()),
                "Коллекции", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, actions, actions[3]);
        switch (action) {
            case 0 -> create();
            case 1 -> {
                String name = name("Переименовать коллекцию", collection.name());
                if (name != null) write(() -> library.renameCollection(collection.id(), name));
            }
            case 2 -> remove(collection);
            default -> { }
        }
    }

    private void create() {
        String name = name("Новая коллекция", "");
        if (name != null) write(() -> library.createCollection(name));
    }

    private void remove(BookCollection collection) {
        int answer = JOptionPane.showConfirmDialog(owner,
                "Удалить список? Книги и заметки сохранятся в библиотеке.",
                "Удалить коллекцию", JOptionPane.YES_NO_OPTION);
        if (answer == JOptionPane.YES_OPTION) write(() -> library.removeCollection(collection.id()));
    }

    void editMembership(Book book) {
        var collections = library.getCollections();
        if (collections.isEmpty()) {
            String name = name("Создать коллекцию для книги", "");
            if (name != null) write(() -> library.createCollectionForBook(name, book.getId()));
            return;
        }
        var palette = theme.get();
        var list = new JPanel();
        list.setBackground(palette.getSurface());
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        var options = new LinkedHashMap<String, JCheckBox>();
        for (BookCollection collection : collections) {
            var check = new JCheckBox();
            check.putClientProperty("html.disable", true);
            check.setText(collection.name());
            ModernUiFactory.styleCheckBox(check, palette);
            check.setSelected(collection.bookIds().contains(book.getId()));
            options.put(collection.id(), check);
            list.add(check);
        }
        var scroll = new JScrollPane(list);
        scroll.getViewport().setBackground(palette.getSurface());
        scroll.setBorder(BorderFactory.createLineBorder(palette.getControlBorder()));
        ModernUiFactory.styleScrollPane(scroll, palette);
        scroll.setPreferredSize(new Dimension(340, Math.min(250, list.getPreferredSize().height + 14)));
        if (JOptionPane.showConfirmDialog(owner, scroll, "Коллекции книги", JOptionPane.OK_CANCEL_OPTION)
                == JOptionPane.OK_OPTION) {
            Set<String> selected = options.entrySet().stream().filter(option -> option.getValue().isSelected())
                    .map(java.util.Map.Entry::getKey).collect(Collectors.toUnmodifiableSet());
            write(() -> library.setBookCollections(book.getId(), selected));
        }
    }

    private String name(String title, String previous) {
        var palette = theme.get();
        var field = new JTextField(previous, 24);
        ModernUiFactory.styleTextField(field, palette);
        field.getAccessibleContext().setAccessibleName("Название коллекции");
        var panel = new JPanel(new BorderLayout());
        panel.setBackground(palette.getSurface());
        panel.setBorder(BorderFactory.createEmptyBorder(5, 6, 5, 6));
        panel.add(field);
        SwingUtilities.invokeLater(field::requestFocusInWindow);
        return JOptionPane.showConfirmDialog(owner, panel, title, JOptionPane.OK_CANCEL_OPTION)
                == JOptionPane.OK_OPTION ? field.getText() : null;
    }

    private void write(Runnable operation) {
        library.writeAsync(operation).whenComplete((unused, error) -> SwingUtilities.invokeLater(() -> {
            if (error == null) {
                changed.run();
            } else if (error.getCause() instanceof IllegalArgumentException invalid) {
                if (owner.isShowing()) {
                    JOptionPane.showMessageDialog(owner, invalid.getMessage(), "Коллекции", JOptionPane.WARNING_MESSAGE);
                }
            } else {
                UiPersistenceErrors.show(owner, "Не удалось сохранить коллекции.", error);
            }
        }));
    }
}
