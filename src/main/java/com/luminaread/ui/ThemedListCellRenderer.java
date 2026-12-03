package com.luminaread.ui;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JList;
import javax.swing.border.Border;
import java.awt.Component;

/** Uses the foreground of the row for a focus outline that stays legible on a selection. */
class ThemedListCellRenderer extends DefaultListCellRenderer {
    private static final Border PADDING = BorderFactory.createEmptyBorder(2, 2, 2, 2);

    @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                             boolean selected, boolean focused) {
        putClientProperty("html.disable", Boolean.TRUE);
        super.getListCellRendererComponent(list, value, index, selected, false);
        setBorder(focused && FocusCue.usesKeyboard(list)
                ? BorderFactory.createLineBorder(getForeground(), 2) : PADDING);
        return this;
    }
}
