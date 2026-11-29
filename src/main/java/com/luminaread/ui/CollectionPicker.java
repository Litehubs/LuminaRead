package com.luminaread.ui;

import com.luminaread.model.BookCollection;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JComboBox;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

final class CollectionPicker extends JComboBox<CollectionPicker.Option> {
    record Option(String id, String name) {
        @Override public String toString() { return name; }
    }

    private boolean refreshing;
    private List<Option> options = List.of();

    CollectionPicker(Runnable selected) {
        setPrototypeDisplayValue(new Option(null, "Без фильтра по коллекции"));
        ModernUiFactory.applyReadableComboColors(this);
        addActionListener(event -> {
            if (!refreshing) selected.run();
        });
    }

    String selectedId() {
        return getSelectedItem() instanceof Option option ? option.id() : null;
    }

    void refresh(List<BookCollection> collections) {
        String current = selectedId();
        var all = new Option(null, "Все коллекции");
        var next = new ArrayList<Option>();
        next.add(all);
        var selection = all;
        for (BookCollection collection : collections) {
            var option = new Option(collection.id(), collection.name());
            next.add(option);
            if (Objects.equals(current, option.id())) selection = option;
        }
        if (options.equals(next)) return;
        var model = new DefaultComboBoxModel<>(next.toArray(Option[]::new));
        model.setSelectedItem(selection);
        refreshing = true;
        try {
            setModel(model);
            options = next;
        } finally {
            refreshing = false;
        }
    }
}
