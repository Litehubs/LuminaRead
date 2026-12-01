package com.luminaread.ui;

import javax.swing.JComboBox;
import java.util.Arrays;

final class BookFontPicker extends JComboBox<String> {
    private static final String[] FAMILIES = {
            "Georgia", "Palatino", "Times New Roman", "Arial", "Helvetica Neue",
            "Verdana", "Trebuchet MS", "Tahoma", "Monospaced"
    };

    BookFontPicker(String currentFamily) {
        super(FAMILIES);
        if (currentFamily != null && !currentFamily.isBlank()) {
            if (!Arrays.asList(FAMILIES).contains(currentFamily)) addItem(currentFamily);
            setSelectedItem(currentFamily);
        }
        setPrototypeDisplayValue("Times New Roman");
    }
}
