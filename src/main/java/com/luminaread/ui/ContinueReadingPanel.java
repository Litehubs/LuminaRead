package com.luminaread.ui;

import com.luminaread.model.Book;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.event.ItemEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

final class ContinueReadingPanel extends JPanel {
    private static final int PAGE_SIZE = 6;

    record Entry(String id, String title, String detail) {}

    private final JPanel header = new JPanel();
    private final JRadioButton allFilter = new JRadioButton("Все", true);
    private final JPanel content = new SmoothScrollUtil.ResponsiveListPanel(null);
    private final JScrollPane scroll;
    private final Section books;
    private final Section manga;
    private final Section ranobe;
    private final List<Section> sections;
    private final Runnable openLibrary;

    private ThemePalette theme = ThemePalette.byId(null);
    private JButton emptyAction;

    ContinueReadingPanel(Consumer<String> openBook, Consumer<String> openManga, Consumer<String> openRanobe,
                         Runnable openLibrary) {
        super(new BorderLayout());
        books = new Section("Книги", openBook);
        manga = new Section("Манга", openManga);
        ranobe = new Section("Ранобэ", openRanobe);
        sections = List.of(books, manga, ranobe);
        this.openLibrary = openLibrary;
        setOpaque(false);

        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setOpaque(false);
        header.setBorder(BorderFactory.createEmptyBorder(24, 28, 12, 28));
        header.add(label("Продолжить чтение", 24, true));
        header.add(Box.createVerticalStrut(12));
        JPanel filterBar = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        filterBar.setOpaque(false);
        filterBar.setAlignmentX(Component.LEFT_ALIGNMENT);
        filterBar.getAccessibleContext().setAccessibleName("Фильтр по типу материала");
        ButtonGroup filters = new ButtonGroup();
        addFilter(filterBar, filters, allFilter);
        for (Section section : sections) {
            filterBar.add(Box.createHorizontalStrut(12));
            addFilter(filterBar, filters, section.filter);
        }
        header.add(filterBar);
        add(header, BorderLayout.NORTH);

        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setOpaque(false);
        content.setBorder(BorderFactory.createEmptyBorder(0, 28, 24, 28));
        scroll = SmoothScrollUtil.enhanceAndReturn(new JScrollPane(content));
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getAccessibleContext().setAccessibleName("Список для продолжения чтения");
        add(scroll);
        showResults();
    }

    private void addFilter(JPanel bar, ButtonGroup group, JRadioButton filter) {
        ModernUiFactory.styleRadioButton(filter, theme);
        group.add(filter);
        bar.add(filter);
        filter.addItemListener(event -> {
            if (event.getStateChange() == ItemEvent.SELECTED) showResults();
        });
    }

    void refresh(List<Book> library, List<Entry> manga, List<Entry> ranobe) {
        books.setEntries(library.stream()
                .filter(book -> book.getLastOpenedTimestamp() > 0)
                .sorted(Comparator.comparingLong(Book::getLastOpenedTimestamp).reversed())
                .map(book -> new Entry(book.getId(), book.getTitle(), bookDetail(book)))
                .toList());
        this.manga.setEntries(manga);
        this.ranobe.setEntries(ranobe);
        showResults();
    }

    private static String bookDetail(Book book) {
        String position = book.isPdfPageView() && book.getPdfPage() >= 0
                ? "Страница PDF " + (book.getPdfPage() + 1) : book.getFormat();
        String progress = "Прочитано " + Math.round(book.getProgressPercent()) + "%";
        return position == null || position.isBlank() ? progress : position + " · " + progress;
    }

    void applyTheme(ThemePalette theme) {
        this.theme = theme;
        ModernUiFactory.styleScrollPane(scroll, theme);
        restyle(header);
        restyle(content);
    }

    private void restyle(Component component) {
        if (component instanceof BookCard card) {
            styleCard(card);
        } else if (component instanceof JLabel label) {
            styleLabel(label);
        } else if (component instanceof JRadioButton filter) {
            ModernUiFactory.styleRadioButton(filter, theme);
        } else if (component instanceof JButton button) {
            if (button == emptyAction) ModernUiFactory.stylePrimaryButton(button, theme);
            else ModernUiFactory.styleFlatButton(button, theme);
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) restyle(child);
        }
    }

    private void focusFilter() {
        for (Section section : sections) {
            if (section.filter.isSelected()) {
                section.filter.requestFocusInWindow();
                return;
            }
        }
        allFilter.requestFocusInWindow();
    }

    void focusBook(String id) {
        if (includes(books)) {
            for (int index = 0; index < books.entries.size(); index++) {
                if (books.entries.get(index).id().equals(id)) {
                    books.focusEntry(index);
                    return;
                }
            }
        }
        focusFilter();
    }

    private boolean includes(Section section) {
        return allFilter.isSelected() || section.filter.isSelected();
    }

    private void showResults() {
        content.removeAll();
        emptyAction = null;

        for (Section section : sections) {
            if (!includes(section) || section.entries.isEmpty()) continue;
            section.rebuild();
            content.add(section);
            content.add(Box.createVerticalStrut(16));
        }

        if (content.getComponentCount() == 0) content.add(emptyState());
        content.add(Box.createVerticalGlue());
        content.revalidate();
        content.repaint();
        SmoothScrollUtil.resetScroll(scroll, 0);
    }

    private JPanel emptyState() {
        BookCard card = surface();
        JPanel message = new JPanel(new BorderLayout(0, 5));
        message.setOpaque(false);
        String title = allFilter.isSelected() ? "Пока нет сохранённых позиций"
                : "В этом разделе пока нет сохранённых позиций";
        message.add(label(title, 16, true), BorderLayout.NORTH);
        if (allFilter.isSelected()) {
            message.add(label("Начните читать книгу, мангу или ранобэ, чтобы вернуться к ним здесь.", 13, false));
        }
        card.add(message);

        if (includes(books)) {
            emptyAction = ModernUiFactory.createPrimaryButton("Открыть библиотеку", theme);
            emptyAction.addActionListener(event -> openLibrary.run());
            card.add(emptyAction, BorderLayout.EAST);
        }
        fitHeight(card);
        return card;
    }

    private BookCard surface() {
        BookCard card = new BookCard(16, theme.getTextSecondary());
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setBorder(BorderFactory.createEmptyBorder(11, 15, 11, 15));
        styleCard(card);
        return card;
    }

    private void styleCard(BookCard card) {
        card.setBackground(theme.getCardBackground());
        card.setCardBorder(theme.getBorder());
        card.setHoverColor(theme.getTextSecondary());
    }

    private JPanel card(Entry entry, JButton action) {
        BookCard card = surface();
        JPanel description = new JPanel(new BorderLayout(0, 4));
        description.setOpaque(false);
        description.add(label(entry.title(), 15, true), BorderLayout.NORTH);
        description.add(label(entry.detail(), 13, false), BorderLayout.CENTER);
        card.add(description, BorderLayout.CENTER);
        card.add(action, BorderLayout.EAST);
        fitHeight(card);
        return card;
    }

    private static void fitHeight(JPanel panel) {
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, panel.getPreferredSize().height));
    }

    private JLabel label(String text, int size, boolean bold) {
        JLabel label = ModernUiFactory.plainTextLabel(text);
        label.setFont(ModernUiFactory.uiFont(bold ? Font.BOLD : Font.PLAIN, size));
        styleLabel(label);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private void styleLabel(JLabel label) {
        label.setForeground(label.getFont().isBold() ? theme.getTextPrimary() : theme.getTextSecondary());
    }

    private final class Section extends JPanel {
        private final String title;
        private final JRadioButton filter;
        private final Consumer<String> open;
        private final JPanel cards = new JPanel();
        private final List<JButton> actions = new ArrayList<>(PAGE_SIZE);
        private List<Entry> entries = List.of();
        private int start;
        private JButton previous;
        private JButton next;
        private JLabel range;

        Section(String title, Consumer<String> open) {
            this.title = title;
            filter = new JRadioButton(title);
            this.open = open;
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setOpaque(false);
            cards.setLayout(new BoxLayout(cards, BoxLayout.Y_AXIS));
            cards.setAlignmentX(Component.LEFT_ALIGNMENT);
            cards.setOpaque(false);
        }

        void setEntries(List<Entry> entries) {
            this.entries = List.copyOf(entries);
            int lastEntry = Math.max(0, entries.size() - 1);
            start = Math.min(start, lastEntry / PAGE_SIZE * PAGE_SIZE);
        }

        void rebuild() {
            removeAll();
            JPanel heading = new JPanel(new BorderLayout(12, 0));
            heading.setOpaque(false);
            heading.setAlignmentX(Component.LEFT_ALIGNMENT);
            heading.add(label(title, 16, true), BorderLayout.WEST);

            previous = ModernUiFactory.createFlatButton("Назад", theme);
            previous.getAccessibleContext().setAccessibleName("Предыдущие записи раздела «" + title + "»");
            previous.addActionListener(event -> turnPage(-PAGE_SIZE, previous, next));
            next = ModernUiFactory.createFlatButton("Далее", theme);
            next.getAccessibleContext().setAccessibleName("Следующие записи раздела «" + title + "»");
            next.addActionListener(event -> turnPage(PAGE_SIZE, next, previous));
            range = label("", 13, false);

            if (entries.size() > PAGE_SIZE) {
                JPanel pagination = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
                pagination.setOpaque(false);
                pagination.add(previous);
                pagination.add(range);
                pagination.add(next);
                heading.add(pagination, BorderLayout.EAST);
            }
            fitHeight(heading);
            add(heading);
            add(Box.createVerticalStrut(8));
            add(cards);
            renderPage();
        }

        private void turnPage(int offset, JButton pressed, JButton other) {
            boolean retainFocus = pressed.isFocusOwner();
            start += offset;
            renderPage();
            if (retainFocus && !pressed.isEnabled()) other.requestFocusInWindow();
        }

        void focusEntry(int index) {
            int pageStart = index / PAGE_SIZE * PAGE_SIZE;
            if (start != pageStart) {
                start = pageStart;
                renderPage();
            }
            JButton action = actions.get(index - start);
            scroll.validate();
            action.scrollRectToVisible(new Rectangle(0, 0, action.getWidth(), action.getHeight()));
            action.requestFocusInWindow();
        }

        private void renderPage() {
            cards.removeAll();
            actions.clear();
            int end = start + Math.min(PAGE_SIZE, entries.size() - start);
            for (int index = start; index < end; index++) {
                Entry entry = entries.get(index);
                JButton action = ModernUiFactory.createFlatButton("Продолжить", theme);
                action.getAccessibleContext().setAccessibleName("Продолжить чтение: " + entry.title());
                action.getAccessibleContext().setAccessibleDescription(entry.detail());
                action.addActionListener(event -> open.accept(entry.id()));
                if (index > start) cards.add(Box.createVerticalStrut(8));
                cards.add(card(entry, action));
                actions.add(action);
            }
            range.setText((start + 1) + "–" + end + " из " + entries.size());
            previous.setEnabled(start > 0);
            next.setEnabled(end < entries.size());
            cards.revalidate();
            cards.repaint();
        }
    }
}
