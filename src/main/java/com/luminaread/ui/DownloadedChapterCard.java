package com.luminaread.ui;

import com.luminaread.service.offline.ChapterStore;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;

final class DownloadedChapterCard extends BookCard {
    private final JLabel title;
    private final JLabel chapter;
    private final JButton read = new JButton("Читать");
    private final JButton remove = new JButton("Удалить");

    DownloadedChapterCard(ChapterStore.Entry entry, ThemePalette theme, Runnable open, Runnable delete) {
        super(8, theme.getTextSecondary());
        setBorder(new EmptyBorder(10, 12, 10, 12));
        title = ModernUiFactory.plainTextLabel(entry.title());
        title.setFont(ModernUiFactory.uiFont(Font.BOLD, 14));
        chapter = ModernUiFactory.plainTextLabel(entry.label() + " · " + formatBytes(entry.bytes()));
        chapter.setFont(ModernUiFactory.uiFont(Font.PLAIN, 12));
        JPanel details = new JPanel(new GridLayout(2, 1, 0, 3));
        details.setOpaque(false);
        details.add(title);
        details.add(chapter);

        String selection = entry.title() + " · " + entry.label();
        read.getAccessibleContext().setAccessibleName("Читать на устройстве — " + selection);
        remove.getAccessibleContext().setAccessibleName("Удалить с устройства — " + selection);
        read.addActionListener(event -> open.run());
        remove.addActionListener(event -> delete.run());
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        actions.setOpaque(false);
        actions.add(read);
        actions.add(remove);

        add(details, BorderLayout.CENTER);
        add(actions, BorderLayout.EAST);
        applyTheme(theme);
    }

    void applyTheme(ThemePalette theme) {
        setBackground(theme.getCardBackground());
        setCardBorder(theme.getBorder());
        setHoverColor(theme.getTextSecondary());
        title.setForeground(theme.getTextPrimary());
        chapter.setForeground(theme.getTextSecondary());
        ModernUiFactory.stylePrimaryButton(read, theme);
        ModernUiFactory.styleFlatButton(remove, theme);
    }

    static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " Б";
        double kilobytes = bytes / 1024.0;
        if (kilobytes < 1024) return String.format("%.1f КБ", kilobytes);
        double megabytes = kilobytes / 1024;
        if (megabytes < 1024) return String.format("%.1f МБ", megabytes);
        return String.format("%.1f ГБ", megabytes / 1024);
    }
}
