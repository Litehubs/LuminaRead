package com.luminaread.ui;

import com.luminaread.util.WrapLayout;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

final class CatalogExploreView extends JPanel {
    private final JLabel heading;
    private final JPanel filters;
    private final JTextField searchField;
    private final JButton searchButton;
    private final FavoriteUpdates actions;
    private final JScrollPane scroll;
    private final JPanel results;
    private final JLabel status;

    CatalogExploreView(String title, JButton authButton, JPanel filters, JTextField searchField,
                       JButton searchButton, FavoriteUpdates actions, JPanel results, JLabel status) {
        super(new BorderLayout(0, 14));
        this.filters = filters;
        this.searchField = searchField;
        this.searchButton = searchButton;
        this.actions = actions;
        this.results = results;
        this.status = status;
        setOpaque(false);
        setBorder(new EmptyBorder(18, 22, 18, 22));

        heading = new JLabel(title);
        heading.setFont(ModernUiFactory.uiFont(Font.BOLD, 24));
        JPanel headingRow = row();
        headingRow.add(heading, BorderLayout.CENTER);
        headingRow.add(authButton, BorderLayout.EAST);

        JPanel searchRow = row();
        searchRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        searchRow.add(searchField, BorderLayout.CENTER);
        searchRow.add(searchButton, BorderLayout.EAST);

        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setOpaque(false);
        header.add(headingRow);
        header.add(Box.createVerticalStrut(8));
        header.add(filters);
        header.add(Box.createVerticalStrut(8));
        header.add(searchRow);
        header.add(actions);

        results.setOpaque(false);
        scroll = new JScrollPane(results);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        SmoothScrollUtil.enhance(scroll);

        status.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        add(header, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);
    }

    void applyTheme(ThemePalette theme) {
        heading.setForeground(theme.getTextPrimary());
        status.setForeground(theme.getTextSecondary());
        ModernUiFactory.stylePrimaryButton(searchButton, theme);
        ModernUiFactory.styleTextField(searchField, theme);
        ModernUiFactory.styleScrollPane(scroll, theme);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        for (Component component : filters.getComponents()) {
            if (component instanceof JComboBox<?> combo) ModernUiFactory.styleComboBox(combo, theme);
            else if (component instanceof JButton button) ModernUiFactory.styleFlatButton(button, theme);
            else if (component instanceof JLabel label) label.setForeground(theme.getTextSecondary());
        }
        actions.applyTheme(theme);
        for (Component component : results.getComponents()) {
            if (component instanceof CatalogCard card) card.applyTheme(theme);
        }
    }

    static JPanel filters(JComboBox<String> category, JComboBox<String> source, JButton clearHistory, int onDeviceIndex) {
        JPanel filters = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 3));
        filters.setOpaque(false);
        filters.setAlignmentX(Component.LEFT_ALIGNMENT);
        addFilter(filters, "Раздел:", category);
        JButton onDevice = new JButton("На устройстве");
        onDevice.setEnabled(category.getSelectedIndex() != onDeviceIndex);
        onDevice.addActionListener(event -> category.setSelectedIndex(onDeviceIndex));
        category.addActionListener(event -> onDevice.setEnabled(category.getSelectedIndex() != onDeviceIndex));
        filters.add(onDevice);
        if (source != null) {
            addFilter(filters, "Источник:", source);
        }
        filters.add(clearHistory);
        return filters;
    }

    private static void addFilter(JPanel filters, String caption, JComboBox<String> combo) {
        JLabel label = new JLabel(caption);
        label.setLabelFor(combo);
        filters.add(label);
        filters.add(combo);
    }

    private static JPanel row() {
        JPanel panel = new JPanel(new BorderLayout(10, 0));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        return panel;
    }
}
