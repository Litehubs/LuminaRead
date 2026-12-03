package com.luminaread.ui;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingConstants;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;

final class TitleDetailsCard extends BookCard {
    private final JPanel coverColumn = new JPanel();
    private final JLabel cover;
    private final JLabel title;
    private final JLabel badges;
    private final JTextArea description;
    private final JScrollPane scroll;

    TitleDetailsCard(JLabel cover, JLabel title, JLabel badges, JTextArea description, ThemePalette theme) {
        super(18, theme.getTextSecondary());
        this.cover = cover;
        this.title = title;
        this.badges = badges;
        this.description = description;
        setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));

        cover.setPreferredSize(new Dimension(145, 205));
        cover.setHorizontalAlignment(SwingConstants.CENTER);
        cover.setOpaque(true);
        cover.setAlignmentX(Component.LEFT_ALIGNMENT);
        coverColumn.setLayout(new BoxLayout(coverColumn, BoxLayout.Y_AXIS));
        coverColumn.setOpaque(false);
        coverColumn.add(cover);

        title.putClientProperty("html.disable", Boolean.TRUE);
        badges.putClientProperty("html.disable", Boolean.TRUE);
        title.setFont(ModernUiFactory.uiFont(Font.BOLD, 20));
        badges.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        JPanel heading = new JPanel(new GridLayout(2, 1, 0, 4));
        heading.setOpaque(false);
        heading.add(title);
        heading.add(badges);

        description.setEditable(false);
        description.setLineWrap(true);
        description.setWrapStyleWord(true);
        description.setOpaque(false);
        description.setFont(ModernUiFactory.uiFont(Font.PLAIN, 14));
        description.getAccessibleContext().setAccessibleName("Описание произведения");
        scroll = new JScrollPane(description);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        SmoothScrollUtil.enhance(scroll);

        JPanel metadata = new JPanel(new BorderLayout(0, 8));
        metadata.setOpaque(false);
        metadata.add(heading, BorderLayout.NORTH);
        metadata.add(scroll, BorderLayout.CENTER);
        add(coverColumn, BorderLayout.WEST);
        add(metadata, BorderLayout.CENTER);
    }

    void applyTheme(ThemePalette theme) {
        setBackground(theme.getCardBackground());
        setCardBorder(theme.getBorder());
        setHoverColor(theme.getTextSecondary());
        cover.setBackground(theme.getSurface());
        cover.setForeground(theme.getTextSecondary());
        title.setForeground(theme.getTextPrimary());
        badges.setForeground(theme.getTextSecondary());
        description.setForeground(theme.getTextPrimary());
        description.setCaretColor(theme.getTextPrimary());
        description.setSelectionColor(theme.getAccent());
        description.setSelectedTextColor(theme.getTextOnAccent());
        description.setBorder(FocusCue.border(null, theme.getTextPrimary()));
        ModernUiFactory.styleScrollPane(scroll, theme);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        for (Component component : coverColumn.getComponents()) {
            if (component instanceof JComboBox<?> combo) ModernUiFactory.styleComboBox(combo, theme);
            else if (component instanceof JButton button) ModernUiFactory.styleFlatButton(button, theme);
            else if (component instanceof JLabel label) label.setForeground(theme.getTextSecondary());
        }
    }

    void addCoverControl(Component control) {
        coverColumn.add(control);
    }
}
