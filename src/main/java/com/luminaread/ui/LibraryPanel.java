package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.service.BookImport;
import com.luminaread.service.LibraryStorageService;
import com.luminaread.util.WrapLayout;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public class LibraryPanel extends JPanel {
    private final BookImportDialog bookImport;
    private final CollectionPicker collectionFilter;
    private final CollectionDialogs collections;
    private final LibraryStorageService storageService;
    private final BiConsumer<Book, Component> onOpenBook;

    private String activeShelfFilter = "ALL";
    private String activeSortMode = "RECENT";

    private final Map<String, JButton> shelfFilters = new LinkedHashMap<>();
    private final JTextField searchField;
    private final JLabel searchLabel = new JLabel("Поиск:");
    private final JComboBox<String> sortCombo;
    private final JButton addFileBtn = new JButton("Открыть файл");
    private final JButton importFolderBtn = new JButton("Импорт папки");
    private final JButton onlineBtn = new JButton("Скачать книги");
    private final JButton manageCollections;
    private static final int PAGE_SIZE = 12;
    private static final int TWO_COLUMN_WIDTH = 1120;
    private final JPanel pageBar = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 4));
    private final JButton previousPage = new JButton("Назад");
    private final JButton nextPage = new JButton("Дальше");
    private final JLabel pageLabel = new JLabel();
    private List<Book> results = List.of();
    private int page;
    private final JPanel cardsGridPanel;
    private final JScrollPane gridScrollPane;
    private ThemePalette currentTheme;

    public LibraryPanel(LibraryStorageService storageService,
                        Consumer<Book> onOpenBook,
                        Runnable onNavigateToOnlineCatalog) {
        this(storageService, (book, origin) -> onOpenBook.accept(book), onNavigateToOnlineCatalog);
    }

    LibraryPanel(LibraryStorageService storageService, BiConsumer<Book, Component> onOpenBook,
                 Runnable onNavigateToOnlineCatalog) {
        this.storageService = storageService;
        this.collectionFilter = new CollectionPicker(this::refreshResults);
        collectionFilter.getAccessibleContext().setAccessibleName("Фильтр по коллекции");
        this.collections = new CollectionDialogs(this, storageService, this::refreshBooksGrid, () -> currentTheme);
        this.onOpenBook = onOpenBook;
        this.bookImport = new BookImportDialog(this, new BookImport(storageService::importBookFile),
                this::refreshBooksGrid, book -> onOpenBook.accept(book, null), () -> currentTheme);
        this.currentTheme = ThemePalette.byId(storageService.getSettings().getThemeId());

        setLayout(new BorderLayout(0, 0));
        setOpaque(false);

        JPanel topToolbar = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 6));
        topToolbar.setOpaque(false);
        topToolbar.setBorder(BorderFactory.createEmptyBorder(12, 14, 2, 14));

        JPanel leftActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        leftActions.setOpaque(false);

        addFileBtn.addActionListener(e -> promptImportFiles());
        importFolderBtn.addActionListener(e -> bookImport.chooseFolder());
        onlineBtn.addActionListener(e -> onNavigateToOnlineCatalog.run());

        leftActions.add(addFileBtn);
        leftActions.add(importFolderBtn);
        leftActions.add(onlineBtn);

        JPanel rightSearch = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        rightSearch.setOpaque(false);

        searchField = new JTextField(15);
        searchField.setToolTipText("Поиск по названию, автору, серии или формату");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { refreshResults(); }
            @Override public void removeUpdate(DocumentEvent e) { refreshResults(); }
            @Override public void changedUpdate(DocumentEvent e) { refreshResults(); }
        });

        sortCombo = new JComboBox<>(new String[]{
                "Недавние", "По названию", "По автору", "По прогрессу"
        });
        sortCombo.getAccessibleContext().setAccessibleName("Сортировка книг");
        sortCombo.addActionListener(e -> {
            int idx = sortCombo.getSelectedIndex();
            activeSortMode = switch (idx) {
                case 1 -> "TITLE";
                case 2 -> "AUTHOR";
                case 3 -> "PROGRESS";
                default -> "RECENT";
            };
            refreshResults();
        });

        searchLabel.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        searchLabel.setLabelFor(searchField);
        rightSearch.add(searchLabel);
        rightSearch.add(searchField);
        rightSearch.add(sortCombo);

        topToolbar.add(leftActions);
        topToolbar.add(rightSearch);

        JPanel filterBar = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 6));
        filterBar.setOpaque(false);
        filterBar.setBorder(BorderFactory.createEmptyBorder(0, 22, 8, 22));
        addShelfFilterButton(filterBar, "Все книги", "ALL");
        addShelfFilterButton(filterBar, "Читаю сейчас", "READING");
        addShelfFilterButton(filterBar, "Избранное", "FAVORITES");
        addShelfFilterButton(filterBar, "Прочитано", "FINISHED");
        filterBar.add(collectionFilter);
        manageCollections = ModernUiFactory.createFlatButton("Коллекции…", currentTheme);
        manageCollections.getAccessibleContext().setAccessibleName("Коллекции: управление коллекциями");
        manageCollections.addActionListener(event -> collections.manage(collectionFilter.selectedId()));
        filterBar.add(manageCollections);

        JPanel headerContainer = new JPanel(new BorderLayout());
        headerContainer.setOpaque(false);
        headerContainer.add(topToolbar, BorderLayout.NORTH);
        headerContainer.add(filterBar, BorderLayout.SOUTH);
        add(headerContainer, BorderLayout.NORTH);

        cardsGridPanel = new JPanel(new GridLayout(0, 1, 14, 14));
        cardsGridPanel.setBorder(BorderFactory.createEmptyBorder(14, 22, 24, 22));
        cardsGridPanel.setOpaque(false);

        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.add(cardsGridPanel, BorderLayout.NORTH);

        gridScrollPane = SmoothScrollUtil.enhanceAndReturn(new JScrollPane(wrapper));
        gridScrollPane.setBorder(BorderFactory.createEmptyBorder());
        gridScrollPane.setOpaque(false);
        gridScrollPane.getViewport().setOpaque(false);
        gridScrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        gridScrollPane.getVerticalScrollBar().setUnitIncrement(42);
        gridScrollPane.getViewport().addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) {
                if (cardsGridPanel.getLayout() instanceof GridLayout grid) {
                    int columns = columnCount(cardsGridPanel.getComponentCount());
                    if (grid.getColumns() != columns) {
                        grid.setColumns(columns);
                        cardsGridPanel.revalidate();
                    }
                }
            }
        });
        add(gridScrollPane, BorderLayout.CENTER);

        previousPage.getAccessibleContext().setAccessibleName("Назад: предыдущая страница полки");
        nextPage.getAccessibleContext().setAccessibleName("Дальше: следующая страница полки");
        previousPage.addActionListener(e -> turnPageFromButton(page - 1, previousPage, nextPage));
        nextPage.addActionListener(e -> turnPageFromButton(page + 1, nextPage, previousPage));
        pageBar.setOpaque(false);
        pageBar.add(previousPage);
        pageBar.add(pageLabel);
        pageBar.add(nextPage);
        add(pageBar, BorderLayout.SOUTH);
        applyTheme(currentTheme);
    }

    private final java.util.Map<String, JButton> readButtons = new java.util.HashMap<>();
    private final javax.swing.Timer arrivalTimer = new javax.swing.Timer(16, event -> updateArrival());
    private boolean animateResults;
    private long arrivalStarted;

    void setAnimationsEnabled(boolean enabled) {
        animateResults = enabled;
        if (!enabled) endArrival();
    }

    void focusBook(String id) {
        if (id != null && !readButtons.containsKey(id)) {
            for (int i = 0; i < results.size(); i++) {
                if (id.equals(results.get(i).getId())) {
                    turnPage(i / PAGE_SIZE);
                    break;
                }
            }
        }
        JButton button = readButtons.get(id);
        if (button != null) {
            gridScrollPane.validate();
            button.scrollRectToVisible(new java.awt.Rectangle(0, 0, button.getWidth(), button.getHeight()));
            button.requestFocusInWindow();
        } else {
            searchField.requestFocusInWindow();
        }
    }

    private void refreshResults() {
        page = 0;
        refreshBooksGrid();
        gridScrollPane.getVerticalScrollBar().setValue(0);
        if (animateResults && isShowing()) {
            arrivalStarted = System.nanoTime();
            updateArrival();
            arrivalTimer.restart();
        }
    }

    private void updateArrival() {
        if (!isShowing()) {
            endArrival();
            return;
        }
        float strength = Math.max(0, 1 - (System.nanoTime() - arrivalStarted) / 170_000_000f);
        setArrival(strength);
        if (strength == 0) arrivalTimer.stop();
    }

    private void endArrival() {
        arrivalTimer.stop();
        setArrival(0);
    }

    private void setArrival(float strength) {
        java.awt.Rectangle visible = cardsGridPanel.getVisibleRect();
        for (Component component : cardsGridPanel.getComponents()) {
            if (component instanceof BookCard card && (strength == 0 || card.getBounds().intersects(visible))) {
                card.setArrival(strength);
            }
        }
    }

    @Override public void removeNotify() {
        endArrival();
        super.removeNotify();
    }

    private void addShelfFilterButton(JPanel filterBar, String label, String code) {
        JButton button = ModernUiFactory.createFlatButton(label, currentTheme);
        button.addActionListener(e -> {
            activeShelfFilter = code;
            styleShelfFilters();
            refreshResults();
        });
        shelfFilters.put(code, button);
        filterBar.add(button);
    }

    private void styleShelfFilters() {
        shelfFilters.forEach((code, button) -> {
            boolean active = code.equals(activeShelfFilter);
            button.setSelected(active);
            button.setFont(ModernUiFactory.uiFont(active ? Font.BOLD : Font.PLAIN, 13));
            if (active) ModernUiFactory.stylePrimaryButton(button, currentTheme);
            else ModernUiFactory.styleFlatButton(button, currentTheme);
        });
    }

    public void refreshBooksGrid() {
        collectionFilter.refresh(storageService.getCollections());
        results = storageService.getFilteredBooks(activeShelfFilter, searchField.getText(), activeSortMode,
                collectionFilter.selectedId());
        page = Math.min(page, lastPage());
        renderPage();
    }

    private int lastPage() {
        return Math.max(0, results.size() - 1) / PAGE_SIZE;
    }

    private void turnPage(int target) {
        page = Math.max(0, Math.min(target, lastPage()));
        renderPage();
        gridScrollPane.getVerticalScrollBar().setValue(0);
    }

    private void turnPageFromButton(int target, JButton source, JButton other) {
        boolean hadFocus = source.isFocusOwner();
        turnPage(target);
        if (hadFocus && !source.isEnabled()) other.requestFocusInWindow();
    }

    private int columnCount(int bookCount) {
        return bookCount > 1 && gridScrollPane.getViewport().getWidth() >= TWO_COLUMN_WIDTH ? 2 : 1;
    }

    private void renderPage() {
        endArrival();
        readButtons.clear();
        cardsGridPanel.removeAll();
        int start = page * PAGE_SIZE;
        List<Book> books = results.subList(start, Math.min(start + PAGE_SIZE, results.size()));
        previousPage.setEnabled(page > 0);
        nextPage.setEnabled(page < lastPage());
        pageLabel.setText((page + 1) + " / " + (lastPage() + 1));
        pageLabel.getAccessibleContext().setAccessibleName("Страница полки " + (page + 1) + " из " + (lastPage() + 1));
        pageBar.setVisible(results.size() > PAGE_SIZE);

        if (books.isEmpty()) {
            cardsGridPanel.setLayout(new BorderLayout());
            String message = searchField.getText().isBlank() ? "На этой полке пока нет книг" : "Книги не найдены";
            JLabel emptyLbl = new JLabel(message, SwingConstants.CENTER);
            emptyLbl.setBorder(BorderFactory.createEmptyBorder(44, 0, 44, 0));
            emptyLbl.setFont(ModernUiFactory.uiFont(Font.BOLD, 18));
            emptyLbl.setForeground(currentTheme.getTextPrimary());
            cardsGridPanel.add(emptyLbl, BorderLayout.CENTER);
        } else {
            cardsGridPanel.setLayout(new GridLayout(0, columnCount(books.size()), 16, 16));
            for (Book book : books) {
                cardsGridPanel.add(createBookCard(book));
            }
        }
        cardsGridPanel.revalidate();
        cardsGridPanel.repaint();
    }

    private JPanel createBookCard(Book book) {
        BookCard card = new BookCard(16, currentTheme.getTextSecondary());
        card.setBackground(currentTheme.getCardBackground());
        card.setCardBorder(currentTheme.getBorder());
        card.setBorder(BorderFactory.createEmptyBorder(15, 17, 15, 17));

        JLabel coverLabel = new JLabel(ModernUiFactory.getOrCreateBookCoverIcon(book, 92, 134));
        coverLabel.setVerticalAlignment(SwingConstants.TOP);
        card.add(coverLabel, BorderLayout.WEST);

        JPanel infoPanel = new JPanel();
        infoPanel.setLayout(new BoxLayout(infoPanel, BoxLayout.Y_AXIS));
        infoPanel.setOpaque(false);

        JLabel titleLbl = ModernUiFactory.plainTextLabel(book.getTitle());
        titleLbl.setFont(ModernUiFactory.uiFont(Font.BOLD, 15));
        titleLbl.setForeground(currentTheme.getTextPrimary());
        titleLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel authorLbl = ModernUiFactory.plainTextLabel(book.getAuthor()
                + (book.getSeries().isEmpty() ? "" : " • " + book.getSeries()));
        authorLbl.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        authorLbl.setForeground(currentTheme.getTextSecondary());
        authorLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        String metaStr = String.format("Формат: %s  |  Слов: %,d  |  Прочитано: %.0f%%",
                book.getFormat(), book.getTotalWords(), book.getProgressPercent());
        JLabel metaLbl = ModernUiFactory.plainTextLabel(metaStr);
        metaLbl.setFont(ModernUiFactory.uiFont(Font.PLAIN, 12));
        metaLbl.setForeground(currentTheme.getTextSecondary());
        metaLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        JProgressBar progressBar = new JProgressBar(0, 100);
        ModernUiFactory.styleProgressBar(progressBar, currentTheme);
        progressBar.setValue((int) Math.round(book.getProgressPercent()));
        progressBar.setStringPainted(true);
        progressBar.getAccessibleContext().setAccessibleName("Прогресс чтения: «" + book.getTitle() + "»");
        progressBar.setFont(ModernUiFactory.uiFont(Font.PLAIN, 11));
        progressBar.setPreferredSize(new Dimension(240, 18));
        progressBar.setMaximumSize(new Dimension(320, 18));
        progressBar.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel actionsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        actionsRow.setOpaque(false);
        actionsRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        JButton readBtn = ModernUiFactory.createPrimaryButton(
                book.getProgressPercent() > 0.5 ? "Продолжить чтение" : "Читать", currentTheme);
        readBtn.getAccessibleContext().setAccessibleName(readBtn.getText() + ": «" + book.getTitle() + "»");
        readButtons.put(book.getId(), readBtn);
        readBtn.addActionListener(e -> onOpenBook.accept(book, coverLabel));

        JButton favBtn = ModernUiFactory.createFlatButton(
                book.isFavorite() ? "В избранном" : "В избранное", currentTheme);
        favBtn.getAccessibleContext().setAccessibleName(favBtn.getText() + ": «" + book.getTitle() + "»");
        favBtn.getAccessibleContext().setAccessibleDescription(book.isFavorite() ? "Убрать из избранного" : "Добавить в избранное");
        favBtn.addActionListener(e -> {
            UiPersistenceErrors.defer(this, storageService, "Не удалось сохранить изменение избранного.",
                    () -> storageService.toggleFavorite(book.getId()), this::refreshBooksGrid);
        });

        JButton infoBtn = ModernUiFactory.createFlatButton("О книге", currentTheme);
        infoBtn.getAccessibleContext().setAccessibleName("О книге «" + book.getTitle() + "»");
        infoBtn.addActionListener(e -> showBookDetailsDialog(book));

        JButton delBtn = ModernUiFactory.createFlatButton("Удалить", currentTheme);
        delBtn.getAccessibleContext().setAccessibleName("Удалить книгу «" + book.getTitle() + "» из библиотеки");
        delBtn.addActionListener(e -> {
            int ans = JOptionPane.showConfirmDialog(this,
                    "Убрать книгу «" + book.getTitle() + "» из библиотеки?",
                    "Удаление книги", JOptionPane.YES_NO_OPTION);
            if (ans == JOptionPane.YES_OPTION) {
                UiPersistenceErrors.defer(this, storageService, "Не удалось удалить книгу из библиотеки.",
                        () -> storageService.removeBook(book, false), this::refreshBooksGrid);
            }
        });

        actionsRow.add(readBtn);
        actionsRow.add(favBtn);
        actionsRow.add(infoBtn);
        actionsRow.add(delBtn);

        infoPanel.add(titleLbl);
        infoPanel.add(Box.createVerticalStrut(4));
        infoPanel.add(authorLbl);
        infoPanel.add(Box.createVerticalStrut(6));
        infoPanel.add(metaLbl);
        infoPanel.add(Box.createVerticalStrut(8));
        infoPanel.add(progressBar);
        infoPanel.add(Box.createVerticalStrut(10));
        infoPanel.add(actionsRow);

        card.add(infoPanel, BorderLayout.CENTER);
        return card;
    }

    private void showBookDetailsDialog(Book book) {
        String desc = book.getDescription().isBlank() ? "Аннотация отсутствует." : book.getDescription();
        long mins = book.getTotalReadingSeconds() / 60;
        String message = String.format(
                "Название: %s\nАвтор: %s\nСерия: %s\nФормат: %s\nЯзык: %s\nОбъем: %,d слов\nВремя чтения: %d мин.\nПуть к файлу: %s\n\nАннотация:\n%s",
                book.getTitle(),
                book.getAuthor(),
                book.getSeries().isEmpty() ? "—" : book.getSeries(),
                book.getFormat(),
                book.getLanguage(),
                book.getTotalWords(),
                mins,
                book.getFilePath(),
                desc
        );
        Object[] options = {"Коллекции…", "Закрыть"};
        var details = new javax.swing.JTextArea(message, 12, 54);
        details.setBackground(currentTheme.getCardBackground());
        details.setForeground(currentTheme.getTextPrimary());
        details.setCaretColor(currentTheme.getTextPrimary());
        details.setSelectionColor(currentTheme.getAccent());
        details.setSelectedTextColor(currentTheme.getTextOnAccent());
        details.setBorder(FocusCue.border(currentTheme.getControlBorder(), currentTheme.getTextPrimary()));
        details.getAccessibleContext().setAccessibleName("Информация о книге «" + book.getTitle() + "»");
        details.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        details.setEditable(false);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        details.setCaretPosition(0);
        var scroll = new JScrollPane(details);
        ModernUiFactory.styleScrollPane(scroll, currentTheme);
        int choice = JOptionPane.showOptionDialog(this, scroll, "Информация о книге",
                JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null, options, options[1]);
        if (choice == 0) collections.editMembership(book);
    }

    public void promptImportFiles() {
        bookImport.chooseFiles();
    }

    public void importFiles(File[] files) {
        bookImport.importFiles(files);
    }

    boolean focusImport() {
        return bookImport.focus();
    }

    public void applyTheme(ThemePalette theme) {
        this.currentTheme = theme;
        searchLabel.setForeground(theme.getTextPrimary());
        pageLabel.setForeground(theme.getTextPrimary());
        ModernUiFactory.styleTextField(searchField, theme);
        ModernUiFactory.styleComboBox(sortCombo, theme);
        ModernUiFactory.styleComboBox(collectionFilter, theme);
        ModernUiFactory.stylePrimaryButton(addFileBtn, theme);
        ModernUiFactory.styleFlatButton(importFolderBtn, theme);
        ModernUiFactory.styleFlatButton(onlineBtn, theme);
        ModernUiFactory.styleFlatButton(previousPage, theme);
        ModernUiFactory.styleFlatButton(nextPage, theme);
        ModernUiFactory.styleFlatButton(manageCollections, theme);
        ModernUiFactory.styleScrollPane(gridScrollPane, theme);
        bookImport.applyTheme(theme);
        styleShelfFilters();
        refreshBooksGrid();
    }
}
