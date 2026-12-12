package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.model.DownloadTask;
import com.luminaread.model.OnlineBookItem;
import com.luminaread.service.LibraryStorageService;
import com.luminaread.service.OnlineCatalogService;
import com.luminaread.util.WrapLayout;
import com.luminaread.service.OnlineCatalogService.SearchResult;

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
import javax.swing.SwingUtilities;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class OnlineCatalogPanel extends JPanel {
    private static final String SEARCH_PROMPT = "Введите название книги или имя автора.";

    private final LibraryStorageService storageService;
    private final OnlineCatalogService catalogService;
    private final Consumer<Book> onBookDownloadedAndOpen;

    private final JTextField searchQueryField;
    private final JComboBox<String> sourceCombo;
    private final JComboBox<String> langCombo;
    private final JTextField customUrlField;
    private final JPanel resultsListPanel;
    private final JScrollPane resultsScroll;
    private final JLabel statusLabel;
    private final JLabel queryLabel = new JLabel("Книга или автор:");
    private final JLabel urlLabel = new JLabel("Адрес каталога или файла:");
    private final JButton searchBtn = new JButton("Найти книги");
    private final JButton openOpdsBtn = new JButton("Открыть OPDS");
    private final JButton directDownloadBtn = new JButton("Скачать файл");
    private final JProgressBar searchProgressBar;
    private final JProgressBar downloadProgressBar;
    private final JLabel downloadStatusLabel = ModernUiFactory.plainTextLabel("");
    private final DownloadJobs downloadJobs;
    private final Runnable downloadListener = this::refreshDownloadProgress;
    private DownloadTask currentDownload;
    private boolean disposed;
    private long catalogGeneration;
    private final LatestSwingRequest<SearchResult> catalogRequests = new LatestSwingRequest<>();

    private ThemePalette currentTheme;

    public OnlineCatalogPanel(LibraryStorageService storageService,
                              OnlineCatalogService catalogService,
                              Consumer<Book> onBookDownloadedAndOpen) {
        this.storageService = storageService;
        this.catalogService = catalogService;
        this.downloadJobs = new DownloadJobs(catalogService, storageService);
        this.onBookDownloadedAndOpen = onBookDownloadedAndOpen;
        this.currentTheme = ThemePalette.byId(storageService.getSettings().getThemeId());

        setLayout(new BorderLayout(0, 0));
        setOpaque(false);

        JPanel topSearchPanel = new JPanel();
        topSearchPanel.setLayout(new BoxLayout(topSearchPanel, BoxLayout.Y_AXIS));
        topSearchPanel.setBorder(BorderFactory.createEmptyBorder(14, 0, 12, 0));
        topSearchPanel.setOpaque(false);

        JPanel row1 = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 4));
        row1.setBorder(BorderFactory.createEmptyBorder(0, 22, 0, 22));
        row1.setOpaque(false);

        searchQueryField = new JTextField(16);
        searchQueryField.addActionListener(e -> executeCatalogSearch());

        sourceCombo = new JComboBox<>(new String[]{
                "Все источники",
                "Флибуста",
                "Либрусек",
                "Project Gutenberg",
                "Open Library",
                "Standard Ebooks"
        });
        sourceCombo.getAccessibleContext().setAccessibleName("Источник книг");

        langCombo = new JComboBox<>(new String[]{
                "Все языки", "Русский (ru)", "English (en)", "Deutsch (de)", "Français (fr)"
        });
        langCombo.getAccessibleContext().setAccessibleName("Язык книг");

        searchBtn.addActionListener(e -> executeCatalogSearch());

        queryLabel.setLabelFor(searchQueryField);
        JPanel query = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        query.setOpaque(false);
        query.add(queryLabel);
        query.add(searchQueryField);
        query.add(searchBtn);
        JPanel sources = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        sources.setOpaque(false);
        sources.add(sourceCombo);
        sources.add(langCombo);
        row1.add(query);
        row1.add(sources);

        JPanel row2 = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 4));
        row2.setBorder(BorderFactory.createEmptyBorder(0, 22, 0, 22));
        row2.setOpaque(false);

        customUrlField = new JTextField("http://flibusta.is/opds", 25);

        openOpdsBtn.addActionListener(e -> executeCustomOpdsBrowse());
        directDownloadBtn.addActionListener(e -> executeDirectUrlDownload());

        urlLabel.setLabelFor(customUrlField);
        row2.add(urlLabel);
        row2.add(customUrlField);
        row2.add(openOpdsBtn);
        row2.add(directDownloadBtn);

        topSearchPanel.add(row1);
        topSearchPanel.add(row2);
        add(topSearchPanel, BorderLayout.NORTH);

        resultsListPanel = new SmoothScrollUtil.ResponsiveListPanel(null);
        resultsListPanel.setLayout(new BoxLayout(resultsListPanel, BoxLayout.Y_AXIS));
        resultsListPanel.setOpaque(false);
        resultsListPanel.setBorder(BorderFactory.createEmptyBorder(14, 22, 22, 22));

        resultsScroll = SmoothScrollUtil.enhanceAndReturn(new JScrollPane(resultsListPanel));
        resultsScroll.setHorizontalScrollBarPolicy(javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        resultsScroll.setBorder(BorderFactory.createEmptyBorder());
        resultsScroll.setOpaque(false);
        resultsScroll.getViewport().setOpaque(false);
        resultsScroll.getVerticalScrollBar().setUnitIncrement(42);
        add(resultsScroll, BorderLayout.CENTER);

        JPanel footer = new JPanel();
        footer.setLayout(new BoxLayout(footer, BoxLayout.Y_AXIS));
        footer.setOpaque(false);
        footer.setBorder(BorderFactory.createEmptyBorder(10, 22, 10, 22));

        statusLabel = ModernUiFactory.plainTextLabel(SEARCH_PROMPT);
        statusLabel.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        searchProgressBar = progressBar("Ход поиска книг");
        footer.add(statusRow(statusLabel, searchProgressBar));

        downloadProgressBar = progressBar("Ход скачивания книги");
        downloadStatusLabel.setFont(ModernUiFactory.uiFont(Font.PLAIN, 12));
        downloadStatusLabel.setVisible(false);
        footer.add(statusRow(downloadStatusLabel, downloadProgressBar));
        add(footer, BorderLayout.SOUTH);

        catalogService.addDownloadListener(downloadListener);
        applyTheme(currentTheme);
    }

    private static JPanel statusRow(JLabel label, JProgressBar progress) {
        JPanel row = new JPanel(new BorderLayout(14, 2));
        row.setOpaque(false);
        row.add(label, BorderLayout.CENTER);
        row.add(progress, BorderLayout.EAST);
        return row;
    }

    private static JProgressBar progressBar(String name) {
        JProgressBar bar = new JProgressBar(0, 100);
        bar.getAccessibleContext().setAccessibleName(name);
        bar.setStringPainted(true);
        bar.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        bar.setPreferredSize(new Dimension(180, 22));
        bar.setVisible(false);
        return bar;
    }

    private void executeCatalogSearch() {
        String query = searchQueryField.getText().trim();
        if (query.isBlank()) {
            catalogGeneration++;
            catalogRequests.cancel();
            hideCatalogProgress();
            renderBookCards(null);
            statusLabel.setText(SEARCH_PROMPT);
            return;
        }
        String sourceCode = switch (sourceCombo.getSelectedIndex()) {
            case 1 -> "FLIBUSTA";
            case 2 -> "LIBRUSEC";
            case 3 -> "GUTENBERG";
            case 4 -> "OPENLIBRARY";
            case 5 -> "STANDARD_EBOOKS";
            default -> "ALL";
        };
        String langCode = switch (langCombo.getSelectedIndex()) {
            case 1 -> "ru";
            case 2 -> "en";
            case 3 -> "de";
            case 4 -> "fr";
            default -> "ALL";
        };

        statusLabel.setText("Идет параллельный поиск по онлайн-библиотекам...");
        searchProgressBar.setIndeterminate(true);
        searchProgressBar.setString("Поиск...");
        searchProgressBar.setVisible(true);
        renderBookCards(null);

        long generation = catalogGeneration + 1;
        startCatalogLoad(() -> catalogService.searchBooksDetailed(query, sourceCode, langCode, result ->
                SwingUtilities.invokeLater(() -> {
                    if (!disposed && catalogGeneration == generation) renderSearchResults(result);
                })));
    }

    private void executeCustomOpdsBrowse() {
        String opdsUrl = customUrlField.getText().trim();
        if (opdsUrl.isEmpty()) return;
        storageService.getSettings().addCustomOpdsCatalog(opdsUrl);
        UiPersistenceErrors.defer(this, storageService, "Не удалось сохранить каталог в настройках.", storageService::saveState);

        statusLabel.setText("Загрузка OPDS-каталога: " + opdsUrl + " ...");
        searchProgressBar.setIndeterminate(true);
        searchProgressBar.setString("Загрузка OPDS...");
        searchProgressBar.setVisible(true);

        String term = searchQueryField.getText().trim();
        startCatalogLoad(() -> new SearchResult(catalogService.browseCustomOpds(opdsUrl, term), List.of()));
    }

    private void startCatalogLoad(java.util.function.Supplier<SearchResult> request) {
        if (disposed) return;
        catalogGeneration++;
        catalogRequests.start(request::get, result -> {
            hideCatalogProgress();
            renderSearchResults(result);
        }, error -> {
            java.util.logging.Logger.getLogger(OnlineCatalogPanel.class.getName())
                    .log(java.util.logging.Level.WARNING, "Ошибка загрузки каталога", error);
            hideCatalogProgress();
            renderBookCards(null);
            statusLabel.setText("Не удалось загрузить каталог. Проверьте адрес и подключение.");
        });
    }

    private void hideCatalogProgress() {
        searchProgressBar.setIndeterminate(false);
        searchProgressBar.setVisible(false);
    }

    private void executeDirectUrlDownload() {
        String url = customUrlField.getText().trim();
        if (url.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Вставьте прямую ссылку на файл книги (.fb2, .epub, .pdf, .txt).");
            return;
        }
        if (disposed) return;
        downloadAndImportBook(catalogService.createDirectLibraryDownload("Скачанная книга", null, url));
    }

    private void renderSearchResults(SearchResult result) {
        List<OnlineBookItem> items = result.books();
        renderBookCards(items);
        String status = items.isEmpty() ? "Книги не найдены." : "Найдено книг для скачивания: " + items.size();
        if (!result.unavailableSources().isEmpty()) {
            status += " · Не удалось загрузить: " + String.join(", ", result.unavailableSources());
        }
        statusLabel.setText(status);
    }

    private void renderBookCards(List<OnlineBookItem> items) {
        resultsListPanel.removeAll();
        if (items != null && items.isEmpty()) {
            JLabel empty = new JLabel("По вашему запросу ничего не найдено");
            empty.setFont(ModernUiFactory.uiFont(Font.BOLD, 18));
            empty.setForeground(currentTheme.getTextPrimary());
            empty.setBorder(BorderFactory.createEmptyBorder(24, 0, 24, 0));
            resultsListPanel.add(empty);
        } else if (items != null) {
            for (OnlineBookItem item : items) {
                resultsListPanel.add(new OnlineBookCard(item));
                resultsListPanel.add(Box.createVerticalStrut(12));
            }
        }
        resultsListPanel.revalidate();
        resultsListPanel.repaint();
    }

    private final class OnlineBookCard extends BookCard {
        private final JLabel title;
        private final JLabel metadata;
        private final JLabel summary;
        private final JPanel downloads = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 4));

        private OnlineBookCard(OnlineBookItem item) {
            super(12, currentTheme.getTextSecondary());
            setLayout(new BorderLayout(12, 8));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));

            JPanel text = new JPanel();
            text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
            text.setOpaque(false);

            title = ModernUiFactory.plainTextLabel(item.getTitle());
            title.setFont(ModernUiFactory.uiFont(Font.BOLD, 15));
            title.setAlignmentX(Component.LEFT_ALIGNMENT);

            metadata = ModernUiFactory.plainTextLabel(item.getAuthor() + "  •  Источник: " + item.getSourceName()
                    + "  •  Язык: " + item.getLanguage());
            metadata.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
            metadata.setAlignmentX(Component.LEFT_ALIGNMENT);

            text.add(title);
            text.add(Box.createVerticalStrut(4));
            text.add(metadata);

            if (item.getSummary().isBlank()) {
                summary = null;
            } else {
                String shortSummary = item.getSummary().length() > 280
                        ? item.getSummary().substring(0, 280) + "..." : item.getSummary();
                summary = new JLabel("<html><p style='width:620px;'>"
                        + com.luminaread.util.HtmlSanitizer.escapeHtml(shortSummary) + "</p></html>");
                summary.setFont(ModernUiFactory.uiFont(Font.PLAIN, 12));
                summary.setAlignmentX(Component.LEFT_ALIGNMENT);
                text.add(Box.createVerticalStrut(6));
                text.add(summary);
            }

            applyTheme(currentTheme);
            downloads.setOpaque(false);
            for (Map.Entry<String, String> download : item.getDownloadLinks().entrySet()) {
                String format = download.getKey();
                String url = download.getValue();
                JButton button = ModernUiFactory.createPrimaryButton("Скачать " + format, currentTheme);
                button.getAccessibleContext().setAccessibleName(button.getText() + " — " + item.getTitle());
                button.addActionListener(e -> {
                    if (disposed) return;
                    downloadAndImportBook(catalogService.createLibraryDownload(
                            item.getTitle(), format, url, item.getLocalOrigin()));
                });
                downloads.add(button);
            }

            add(text, BorderLayout.CENTER);
            add(downloads, BorderLayout.SOUTH);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, getPreferredSize().height));
        }

        private void applyTheme(ThemePalette theme) {
            setBackground(theme.getCardBackground());
            setCardBorder(theme.getBorder());
            setHoverColor(theme.getTextSecondary());
            title.setForeground(theme.getTextPrimary());
            metadata.setForeground(theme.getTextSecondary());
            if (summary != null) summary.setForeground(theme.getTextSecondary());
            for (Component component : downloads.getComponents()) {
                if (component instanceof JButton button) ModernUiFactory.stylePrimaryButton(button, theme);
            }
        }
    }

    private void downloadAndImportBook(DownloadTask task) {
        currentDownload = task;
        refreshDownloadProgress();
        downloadJobs.start(task, imported -> {
            if (task != currentDownload) return;
            refreshDownloadProgress();
            if (isShowing() && JOptionPane.showConfirmDialog(this,
                    "Открыть скачанную книгу «" + imported.getTitle() + "»?",
                    "Книга добавлена в библиотеку", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
                Book book = storageService.findBook(imported.getId());
                if (!disposed && book != null) onBookDownloadedAndOpen.accept(book);
            }
        }, error -> refreshDownloadProgress());
    }

    private void refreshDownloadProgress() {
        if (disposed || currentDownload == null) return;
        DownloadTask task = currentDownload;
        downloadStatusLabel.setText(task.getTitle() + " · " + task.getFormattedProgressDetails());
        downloadStatusLabel.setVisible(true);
        boolean unknownTotal = task.getStatus() == DownloadTask.Status.DOWNLOADING && task.getTotalBytes() < 0;
        downloadProgressBar.setIndeterminate(unknownTotal);
        downloadProgressBar.setValue(task.getProgressPercent());
        downloadProgressBar.setString(unknownTotal ? "Скачивание…" : task.getProgressPercent() + "%");
        downloadProgressBar.setVisible(task.getStatus() != DownloadTask.Status.FAILED);
    }

    void recoverDownloads(Runnable onRecovered) {
        downloadJobs.recover(onRecovered,
                error -> UiPersistenceErrors.show(this, "Не удалось восстановить очередь загрузок.", error));
    }

    void disposeResources() {
        if (disposed) return;
        disposed = true;
        catalogRequests.cancel();
        catalogService.removeDownloadListener(downloadListener);
        downloadJobs.close();
    }

    public void applyTheme(ThemePalette theme) {
        this.currentTheme = theme;
        queryLabel.setForeground(theme.getTextPrimary());
        urlLabel.setForeground(theme.getTextPrimary());
        statusLabel.setForeground(theme.getTextPrimary());
        downloadStatusLabel.setForeground(theme.getTextSecondary());
        ModernUiFactory.styleTextField(searchQueryField, theme);
        ModernUiFactory.styleTextField(customUrlField, theme);
        ModernUiFactory.styleComboBox(sourceCombo, theme);
        ModernUiFactory.styleComboBox(langCombo, theme);
        ModernUiFactory.stylePrimaryButton(searchBtn, theme);
        ModernUiFactory.styleFlatButton(openOpdsBtn, theme);
        ModernUiFactory.styleFlatButton(directDownloadBtn, theme);
        ModernUiFactory.styleProgressBar(searchProgressBar, theme);
        ModernUiFactory.styleProgressBar(downloadProgressBar, theme);
        ModernUiFactory.styleScrollPane(resultsScroll, theme);
        for (Component result : resultsListPanel.getComponents()) {
            if (result instanceof OnlineBookCard card) card.applyTheme(theme);
            else if (result instanceof JLabel empty) empty.setForeground(theme.getTextPrimary());
        }
    }
}
