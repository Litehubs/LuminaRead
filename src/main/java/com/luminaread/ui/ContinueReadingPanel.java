package com.luminaread.ui;

import com.luminaread.model.Book;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

final class ContinueReadingPanel extends JPanel {
    static final int LIMIT = 6;

    record Entry(String id, String title, String detail) {}

    private final JPanel content = new SmoothScrollUtil.ResponsiveListPanel(null);
    private final JScrollPane scroll;
    private final Consumer<String> openBook;
    private final Consumer<String> openManga;
    private final Consumer<String> openRanobe;

    private List<Entry> books = List.of();
    private List<Entry> manga = List.of();
    private List<Entry> ranobe = List.of();
    private ThemePalette theme = ThemePalette.byId(null);
    private JButton firstAction;

    ContinueReadingPanel(Consumer<String> openBook, Consumer<String> openManga, Consumer<String> openRanobe) {
        super(new BorderLayout());
        this.openBook = openBook;
        this.openManga = openManga;
        this.openRanobe = openRanobe;
        setOpaque(false);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setOpaque(false);
        content.setBorder(BorderFactory.createEmptyBorder(24, 28, 24, 28));
        scroll = SmoothScrollUtil.enhanceAndReturn(new JScrollPane(content));
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getAccessibleContext().setAccessibleName("Список для продолжения чтения");
        add(scroll);
    }

    void refresh(List<Book> library, List<Entry> manga, List<Entry> ranobe) {
        books = library.stream()
                .filter(book -> book.getLastOpenedTimestamp() > 0)
                .sorted(Comparator.comparingLong(Book::getLastOpenedTimestamp).reversed())
                .limit(LIMIT)
                .map(book -> new Entry(book.getId(), book.getTitle(),
                        String.format("Прочитано %.0f%%", book.getProgressPercent())))
                .toList();
        this.manga = manga;
        this.ranobe = ranobe;
        rebuild();
        SmoothScrollUtil.resetScroll(scroll, 0);
    }

    void applyTheme(ThemePalette theme) {
        this.theme = theme;
        ModernUiFactory.styleScrollPane(scroll, theme);
        rebuild();
    }

    void focusFirst() {
        if (firstAction != null) firstAction.requestFocusInWindow();
    }

    private void rebuild() {
        content.removeAll();
        firstAction = null;
        content.add(label("Продолжить чтение", 24, true));
        content.add(Box.createVerticalStrut(16));

        if (books.isEmpty() && manga.isEmpty() && ranobe.isEmpty()) {
            content.add(label("Здесь появятся книги, манга и ранобэ после того, как вы начнёте читать.", 14, false));
        } else {
            addSection("Книги", books, openBook);
            addSection("Манга", manga, openManga);
            addSection("Ранобэ", ranobe, openRanobe);
        }

        content.add(Box.createVerticalGlue());
        content.revalidate();
        content.repaint();
    }

    private void addSection(String title, List<Entry> entries, Consumer<String> open) {
        if (entries.isEmpty()) return;
        content.add(label(title, 16, true));
        content.add(Box.createVerticalStrut(8));
        for (Entry entry : entries) {
            content.add(card(entry, open));
            content.add(Box.createVerticalStrut(8));
        }
        content.add(Box.createVerticalStrut(12));
    }

    private JPanel card(Entry entry, Consumer<String> open) {
        BookCard card = new BookCard(16, theme.getTextSecondary());
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setBackground(theme.getCardBackground());
        card.setCardBorder(theme.getBorder());
        card.setBorder(BorderFactory.createEmptyBorder(11, 15, 11, 15));

        JPanel description = new JPanel(new BorderLayout(0, 4));
        description.setOpaque(false);
        description.add(label(entry.title(), 15, true), BorderLayout.NORTH);
        description.add(label(entry.detail(), 13, false), BorderLayout.CENTER);
        card.add(description, BorderLayout.CENTER);

        JButton action = ModernUiFactory.createFlatButton("Продолжить", theme);
        action.setFocusPainted(true);
        action.getAccessibleContext().setAccessibleName("Продолжить чтение: " + entry.title());
        action.addActionListener(event -> open.accept(entry.id()));
        card.add(action, BorderLayout.EAST);
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, card.getPreferredSize().height));
        if (firstAction == null) firstAction = action;
        return card;
    }

    private JLabel label(String text, int size, boolean bold) {
        JLabel label = ModernUiFactory.plainTextLabel(text);
        label.setFont(ModernUiFactory.uiFont(bold ? Font.BOLD : Font.PLAIN, size));
        label.setForeground(bold ? theme.getTextPrimary() : theme.getTextSecondary());
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }
}
