package com.luminaread.ui;

import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.function.IntConsumer;

final class PdfFindBar extends JPanel {
    private static final int MAX_QUERY_LENGTH = 200;

    private final JTextField field = new JTextField(16);
    private final JLabel label = new JLabel("Поиск");
    private final JButton previous;
    private final JButton next;
    private final JButton close;
    private final JLabel status = ModernUiFactory.plainTextLabel("");

    PdfFindBar(ThemePalette theme, IntConsumer onStep, Runnable onQueryChanged, Runnable onClose) {
        super(new FlowLayout(FlowLayout.LEFT, 4, 0));
        setOpaque(false);

        label.setLabelFor(field);
        field.getAccessibleContext().setAccessibleName("Поиск по тексту PDF");
        status.getAccessibleContext().setAccessibleName("Состояние поиска в PDF");
        limitQueryLength((AbstractDocument) field.getDocument());
        previous = button("↑", "Предыдущее совпадение в PDF", "Shift+Enter", theme, () -> onStep.accept(-1));
        next = button("↓", "Следующее совпадение в PDF", "Enter", theme, () -> onStep.accept(1));
        close = button("×", "Закрыть поиск по тексту PDF", "Esc", theme, onClose);
        setNavigationEnabled(false);

        field.addActionListener(event -> onStep.accept(1));
        field.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), "previousMatch");
        field.getActionMap().put("previousMatch", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                onStep.accept(-1);
            }
        });
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "closeFind");
        getActionMap().put("closeFind", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                onClose.run();
            }
        });
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { onQueryChanged.run(); }
            @Override public void removeUpdate(DocumentEvent event) { onQueryChanged.run(); }
            @Override public void changedUpdate(DocumentEvent event) { onQueryChanged.run(); }
        });

        add(label);
        add(field);
        add(previous);
        add(next);
        add(close);
        add(status);
        applyTheme(theme);
    }

    String query() { return field.getText(); }

    void clearQuery() { field.setText(""); }

    void focusField() {
        field.requestFocusInWindow();
        field.selectAll();
    }

    void setNavigationEnabled(boolean enabled) {
        previous.setEnabled(enabled);
        next.setEnabled(enabled);
    }

    void setStatus(String text) {
        status.setText(text);
        status.getAccessibleContext().setAccessibleDescription(text);
    }

    void applyTheme(ThemePalette theme) {
        ModernUiFactory.styleTextField(field, theme);
        label.setForeground(theme.getTextSecondary());
        status.setForeground(theme.getTextPrimary());
        ModernUiFactory.styleFlatButton(previous, theme);
        ModernUiFactory.styleFlatButton(next, theme);
        ModernUiFactory.styleFlatButton(close, theme);
    }

    private static JButton button(String text, String name, String shortcut, ThemePalette theme, Runnable action) {
        JButton button = ModernUiFactory.createFlatButton(text, theme);
        button.setToolTipText(name + " — " + shortcut);
        button.getAccessibleContext().setAccessibleName(name);
        button.addActionListener(event -> action.run());
        return button;
    }

    private static void limitQueryLength(AbstractDocument document) {
        document.setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass filter, int offset, String text, AttributeSet attributes)
                    throws BadLocationException {
                replace(filter, offset, 0, text, attributes);
            }

            @Override
            public void replace(FilterBypass filter, int offset, int length, String text, AttributeSet attributes)
                    throws BadLocationException {
                int remaining = MAX_QUERY_LENGTH - filter.getDocument().getLength() + length;
                if (text != null && text.length() > remaining) {
                    if (remaining > 0 && Character.isSurrogatePair(text.charAt(remaining - 1), text.charAt(remaining))) {
                        remaining--;
                    }
                    text = text.substring(0, remaining);
                }
                filter.replace(offset, length, text, attributes);
            }
        });
    }
}
