package com.luminaread.ui;

import javax.swing.BorderFactory;
import javax.swing.JFileChooser;
import javax.swing.JTable;
import javax.swing.SwingConstants;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import java.awt.Component;
import java.awt.Container;
import java.util.HashMap;
import java.util.Map;

final class FileDialogs {
    private static final String AQUA_CHOOSER = "com.apple.laf.AquaFileChooserUI";

    private FileDialogs() {}

    static JFileChooser create() {
        var chooser = new JFileChooser();
        if (isAqua(chooser)) {
            fixHeaders(chooser, chooser);
        }
        return chooser;
    }

    static boolean isAqua(JFileChooser chooser) {
        return chooser.getUI() != null && AQUA_CHOOSER.equals(chooser.getUI().getClass().getName());
    }

    private static void fixHeaders(JFileChooser chooser, Container parent) {
        for (Component component : parent.getComponents()) {
            if (component instanceof JTable table && table.getTableHeader() != null) {
                table.getTableHeader().setDefaultRenderer(new FileHeader(chooser));
            } else if (component instanceof Container group) {
                fixHeaders(chooser, group);
            }
        }
    }

    // Aqua's chooser header border repaints the label as well as drawing the border.
    // A regular renderer leaves the table's existing sorting and keyboard handling in place.
    static final class FileHeader extends DefaultTableCellRenderer {
        private final Map<Integer, Boolean> ascending = new HashMap<>();
        private int sortedColumn;

        FileHeader(JFileChooser chooser) {
            // Aqua exposes its selected sort column and direction as chooser property events.
            chooser.addPropertyChangeListener("sortByChanged", event -> {
                if (event.getNewValue() instanceof Integer column) sortedColumn = column;
            });
            chooser.addPropertyChangeListener("sortAscendingChanged", event -> {
                if (event.getNewValue() instanceof Boolean forward) ascending.put(sortedColumn, forward);
            });
        }

        @Override public Component getTableCellRendererComponent(JTable table, Object value,
                                                                  boolean selected, boolean focused,
                                                                  int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, focused, row, column);
            JTableHeader header = table.getTableHeader();
            setFont(header.getFont());
            setHorizontalAlignment(SwingConstants.LEADING);
            setBackground(table.getBackground());
            setForeground(table.getForeground());
            var line = UiColors.mix(table.getBackground(), table.getForeground(), 0.22);
            int modelColumn = table.convertColumnIndexToModel(column);
            int leading = modelColumn == 0 ? 24 : 9;
            if (modelColumn == sortedColumn) {
                setText(getText() + (ascending.getOrDefault(modelColumn, true) ? " ↑" : " ↓"));
            }
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, line),
                    BorderFactory.createEmptyBorder(4, leading, 4, 9)));
            return this;
        }
    }
}
