package com.luminaread.ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.function.Consumer;

/** A catalog entry; loading its cover and opening it belong to the caller. */
final class CatalogCard extends BookCard {
    private final CoverLabel cover = new CoverLabel("Обложка");
    private final JLabel title;
    private final JLabel badge;
    private final JTextArea description;
    private final JButton openButton;
    private final JButton removeButton;

    static JPanel create(String titleText, String badgeText, String description, int descriptionLimit,
                         String actionText, ThemePalette theme, Consumer<CoverLabel> loadCover, Runnable open,
                         String removeLabel, Runnable remove) {
        return new CatalogCard(titleText, badgeText, description, descriptionLimit, actionText, theme,
                loadCover, open, removeLabel, remove);
    }

    private CatalogCard(String titleText, String badgeText, String excerpt, int descriptionLimit,
                        String actionText, ThemePalette theme, Consumer<CoverLabel> loadCover, Runnable open,
                        String removeLabel, Runnable remove) {
        super(12, theme.getTextSecondary());
        setBorder(new EmptyBorder(10, 10, 10, 10));
        cover.setPreferredSize(new Dimension(92, 132));

        title = ModernUiFactory.plainTextLabel(titleText);
        title.setFont(ModernUiFactory.uiFont(Font.BOLD, 14));
        badge = ModernUiFactory.plainTextLabel(badgeText);
        badge.setFont(ModernUiFactory.uiFont(Font.PLAIN, 12));
        String text = excerpt != null ? excerpt : "";
        description = new JTextArea(text.length() > descriptionLimit ? text.substring(0, descriptionLimit) + "..." : text);
        description.setLineWrap(true);
        description.setWrapStyleWord(true);
        description.setEditable(false);
        description.setOpaque(false);
        description.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        description.getAccessibleContext().setAccessibleName("Описание «" + titleText + "»");
        openButton = new JButton(actionText);
        openButton.getAccessibleContext().setAccessibleName(actionText + " — " + titleText);
        openButton.addActionListener(e -> open.run());
        JPanel header = new JPanel(new GridLayout(2, 1));
        header.setOpaque(false);
        header.add(title);
        header.add(badge);
        JPanel right = new JPanel(new BorderLayout(0, 6));
        right.setOpaque(false);
        right.add(header, BorderLayout.NORTH);
        right.add(description, BorderLayout.CENTER);
        if (remove == null) {
            removeButton = null;
            right.add(openButton, BorderLayout.SOUTH);
        } else {
            JPanel actions = new JPanel(new BorderLayout(6, 0));
            actions.setOpaque(false);
            removeButton = new JButton(removeLabel);
            removeButton.getAccessibleContext().setAccessibleName(removeLabel + " — " + titleText);
            removeButton.addActionListener(e -> remove.run());
            actions.add(openButton, BorderLayout.CENTER);
            actions.add(removeButton, BorderLayout.EAST);
            right.add(actions, BorderLayout.SOUTH);
        }
        add(cover, BorderLayout.WEST);
        add(right, BorderLayout.CENTER);
        applyTheme(theme);
        loadCover.accept(cover);
    }

    void applyTheme(ThemePalette theme) {
        setBackground(theme.getCardBackground());
        setCardBorder(theme.getBorder());
        setHoverColor(theme.getTextSecondary());
        cover.setBackground(theme.getSurface());
        cover.setForeground(theme.getTextSecondary());
        title.setForeground(theme.getTextPrimary());
        badge.setForeground(theme.getTextSecondary());
        description.setForeground(theme.getTextPrimary());
        description.setCaretColor(theme.getTextPrimary());
        description.setSelectionColor(theme.getAccent());
        description.setSelectedTextColor(theme.getTextOnAccent());
        description.setBorder(FocusCue.border(null, theme.getTextPrimary()));
        ModernUiFactory.stylePrimaryButton(openButton, theme);
        if (removeButton != null) ModernUiFactory.styleFlatButton(removeButton, theme);
    }
}
