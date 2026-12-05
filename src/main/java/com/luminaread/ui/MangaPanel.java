package com.luminaread.ui;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.manga.MangaItem;
import com.luminaread.model.manga.MangaSearchResult;
import com.luminaread.service.IMangaService;
import com.luminaread.service.YandexAuthService;
import com.luminaread.service.catalog.CatalogPreferences;
import com.luminaread.service.catalog.ChapterUpdates;
import com.luminaread.service.offline.ChapterStore;
import com.luminaread.util.WrapLayout;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class MangaPanel extends JPanel {
    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(MangaPanel.class.getName());

    public static final int ALIGN_LEFT = 0;
    public static final int ALIGN_CENTER = 1;
    public static final int ALIGN_FIT_WIDTH = 2;

    public static final int MODE_SCROLL = 0;
    public static final int MODE_PAGED = 1;

    private static final int ON_DEVICE = 3;
    private static final String OFFLINE_PAGE = "offlinePage:";

    private enum SourceFilter {
        ALL("Все источники"), MANGALIB("MangaLib", "RU"), REMANGA("Remanga", "RU"), MANGADEX("MangaDex", "EN/RU");

        private final String label;
        private final String source;

        SourceFilter(String label) {
            this.label = label;
            this.source = "";
        }

        SourceFilter(String source, String languages) {
            this.label = source + " (" + languages + ")";
            this.source = source;
        }

        boolean matches(String value) {
            return this == ALL || source.equals(value) || value.startsWith(source + " (");
        }

        @Override public String toString() { return label; }
    }

    private final IMangaService mangaService;
    private final ChapterStore offlineStore;
    private final YandexAuthService yandexService = YandexAuthService.getInstance();
    private final MangaPageLoader pageLoader;
    private final AtomicInteger currentLoadToken = new AtomicInteger(0);
    private final AtomicInteger catalogRenderToken = new AtomicInteger();
    private final AtomicInteger downloadToken = new AtomicInteger();
    private final PanelWorkers workers = new PanelWorkers(6);
    private volatile boolean disposed;
    private final Consumer<YandexAuthService.Account> authListener = account -> {
        if (!disposed) updateAuthButtonState(account);
    };
    private final LatestSwingRequest<MangaSearchResult> mangaSearch = new LatestSwingRequest<>();
    private final LatestSwingRequest<ImageIcon> detailCoverRequest = new LatestSwingRequest<>();
    private final LatestSwingRequest<List<MangaChapter>> detailChaptersRequest = new LatestSwingRequest<>();
    private final LatestSwingRequest<String> detailDescriptionRequest = new LatestSwingRequest<>();
    private final LatestSwingRequest<List<String>> pageUrlsRequest = new LatestSwingRequest<>();
    private final LatestSwingRequest<List<ChapterStore.Entry>> offlineListRequest = new LatestSwingRequest<>();
    private final LatestSwingRequest<ChapterStore.Entry> downloadRequest = new LatestSwingRequest<>();
    private final LatestSwingRequest<List<ChapterStore.Entry>> offlineResumeRequest = new LatestSwingRequest<>();
    private final Consumer<Boolean> onToggleSidebar;

    private final MotionCardPanel mainContainer = new MotionCardPanel("READER");

    private final Map<String, MangaItem> favoriteManga = new LinkedHashMap<>();
    private final Map<String, MangaItem> historyManga = new LinkedHashMap<>();
    private final Map<String, String> lastReadChapterMap = new LinkedHashMap<>();
    private final Map<String, String> readerPrefs = new LinkedHashMap<>();

    private int readingMode = MODE_SCROLL;
    private int alignmentMode = ALIGN_CENTER;
    private int zoomWidth = 860;
    private int pageGap = 0;
    private double dimmerOpacity = 0.0;
    private Color readerBgColor = new Color(14, 15, 20);
    private boolean autoHideSidebar = false;
    private int autoScrollSpeed = 45;

    private final JTextField searchField = new JTextField();
    private final Map<Integer, ComboBoxModel<SourceFilter>> sectionSources = new HashMap<>();
    private final JComboBox<SourceFilter> sourceSelector = new JComboBox<>(sourceModel(0));
    private final FavoriteUpdates updates = new FavoriteUpdates(true, this::chapterChecks);
    private final JButton clearHistoryButton = new JButton("Очистить историю");
    private final JComboBox<String> categoryTabs = new JComboBox<>(new String[]{
            "🔥 Популярное сейчас", "⭐ Избранная манга", "🕒 История чтения манги", "На устройстве"
    });
    private final GridLayout catalogGrid = new GridLayout(0, 2, 14, 14);
    private final GridLayout offlineGrid = new GridLayout(0, 1, 0, 8);
    private final SmoothScrollUtil.ResponsiveListPanel gridContainer = new SmoothScrollUtil.ResponsiveListPanel(catalogGrid);
    private final JLabel statusLabel = new JLabel("Готово к поиску манги и манхвы");
    private final JButton authBtn = new JButton("🟡 Войти через Яндекс ID");

    private MangaItem currentManga;
    private long resumeVersion;
    private final JLabel detailTitle = ModernUiFactory.plainTextLabel("");
    private final JLabel detailBadges = new JLabel();
    private final JTextArea detailDesc = new JTextArea();
    private final CoverLabel detailCover = new CoverLabel("");
    private final JButton favToggleBtn = new JButton("☆ В избранное манги");
    private final DefaultListModel<MangaChapter> chapterListModel = new DefaultListModel<>();
    private final JList<MangaChapter> chapterJList = new JList<>(chapterListModel);
    private final JLabel chapterStatus = new JLabel(" ");
    private final JComboBox<String> languageCombo = new JComboBox<>();
    private final JButton sortOrderBtn = new JButton("Порядок: 1 → N");
    private final MangaChapterList chapters = new MangaChapterList();
    private final JButton downloadButton = new JButton("Скачать выбранную главу");
    private final JLabel downloadStatus = ModernUiFactory.plainTextLabel(" ");
    private boolean downloading;
    private boolean updatingLanguage = false;

    private final MangaReaderCanvas readerCanvasPanel = new MangaReaderCanvas();
    private JScrollPane readerScrollPane;
    private final JLabel readerTitleLabel = new JLabel("Чтение");

    private final JButton btnModeScroll = new JButton("📜 Лента");
    private final JButton btnModePaged = new JButton("📖 Постранично");

    private final JButton prevPageBtn = new JButton("◀");
    private final JLabel pageCounterLabel = new JLabel("Стр. 1 / 1");
    private final JButton nextPageBtn = new JButton("▶");

    private final JButton autoScrollBtn = new JButton("▶ Автоскролл");
    private final JLabel scrollProgressLabel = new JLabel("0%");

    private final JButton settingsPopupBtn = new JButton("⚙️ Настройки");
    private final JButton zenToggleBtn = new JButton("⛶ Дзен");
    private final JButton prevChapterBtn = new JButton("⏮");
    private final JButton nextChapterBtn = new JButton("⏭");

    private boolean chapterLoading;
    private List<String> currentPages = new ArrayList<>();
    private List<ChapterStore.Entry> readerDownloads = List.of();
    private ChapterStore.Entry currentDownload;
    private MangaPageScroll pageScroll;
    private int offlineScrollOffset;
    private final Timer offlineProgressSave = new Timer(350, event -> saveListState());
    private int currentChapterIndex = 0;
    private int currentPageIndex = 0;
    private boolean isZenActive = false;
    private AutoScrollController autoScroll;
    private boolean searchStarted;
    private final CatalogPreferenceWriter preferenceWriter;

    private ThemePalette currentTheme = ThemePalette.byId(null);
    private final CatalogExploreView exploreView;
    private JPanel detailsToolbar;
    private TitleDetailsCard infoCard;
    private TitleChapterBrowser chapterBrowser;
    private JPanel readerToolbar;
    private JPanel readerFooter;

    MangaPanel(Consumer<Boolean> onToggleSidebar, IMangaService mangaService, boolean initialSearch) {
        this(onToggleSidebar, mangaService, initialSearch, ChapterStore.forProfile("manga"));
    }

    MangaPanel(Consumer<Boolean> onToggleSidebar, IMangaService mangaService, boolean initialSearch, ChapterStore offlineStore) {
        this.onToggleSidebar = onToggleSidebar;
        this.mangaService = Objects.requireNonNull(mangaService);
        this.offlineStore = Objects.requireNonNull(offlineStore);
        this.pageLoader = new MangaPageLoader(workers, mangaService::loadMangaPageCached,
                token -> !disposed && token == currentLoadToken.get());
        offlineProgressSave.setRepeats(false);
        setLayout(new BorderLayout());
        setOpaque(false);
        mainContainer.setOpaque(false);

        var preferences = mangaService.preferences();
        loadPreferences(preferences);
        preferenceWriter = new CatalogPreferenceWriter(preferences,
                error -> UiPersistenceErrors.show(this, "Не удалось сохранить настройки чтения манги.", error));

        exploreView = buildExploreView();
        mainContainer.addCard("EXPLORE", exploreView);
        mainContainer.addCard("DETAILS", buildDetailsView());
        mainContainer.addCard("READER", buildReaderView());

        add(mainContainer, BorderLayout.CENTER);

        applyTheme(currentTheme);
        yandexService.addListener(authListener);
        updateAuthButtonState(yandexService.account());

        if (initialSearch) openCatalog();
    }

    void openCatalog() {
        if (!searchStarted && categoryTabs.getSelectedIndex() == 0) performSearch("");
    }

    void useTransitionSurface(MotionSurface surface) {
        mainContainer.useTransitionSurface(surface);
    }

    private void showSidebar() {
        if (onToggleSidebar != null) onToggleSidebar.accept(true);
    }

    void setAnimationsEnabled(boolean enabled) {
        mainContainer.setAnimationsEnabled(enabled);
    }

    void cancelViewTransition() {
        updates.cancel();
        resumeVersion++;
        offlineResumeRequest.cancel();
        if (pageUrlsRequest.cancel()) {
            currentLoadToken.incrementAndGet();
            chapterLoading = false;
            mainContainer.showCardImmediately("DETAILS");
        }
        mainContainer.cancelTransition();
    }

    public void disposeResources() {
        if (disposed) return;
        flushOfflinePage();
        closePageScroll();
        disposed = true;
        cancelViewTransition();
        yandexService.removeListener(authListener);
        mangaSearch.cancel();
        offlineListRequest.cancel();
        cancelDownload();
        cancelDetailRequests();
        currentLoadToken.incrementAndGet();
        workers.close();
        preferenceWriter.close();
        if (autoScroll != null) autoScroll.stop();
    }

    CompletableFuture<Void> flushPreferences() {
        flushOfflinePage();
        return preferenceWriter.flush();
    }

    private void loadPreferences(CatalogPreferences preferences) {
        mangaService.loadMangaState(favoriteManga, historyManga, lastReadChapterMap, readerPrefs);
        preferences.load(readerPrefs);
        readingMode = ReaderPreferenceValues.integer(readerPrefs, "readingMode", readingMode, MODE_SCROLL, MODE_PAGED);
        alignmentMode = ReaderPreferenceValues.integer(readerPrefs, "alignmentMode", alignmentMode, ALIGN_LEFT, ALIGN_FIT_WIDTH);
        zoomWidth = ReaderPreferenceValues.integer(readerPrefs, "zoomWidth", zoomWidth, 500, 1800);
        pageGap = ReaderPreferenceValues.integer(readerPrefs, "pageGap", pageGap, 0, 40);
        dimmerOpacity = ReaderPreferenceValues.integer(readerPrefs, "dimmerPercent", (int) (dimmerOpacity * 100), 0, 70) / 100.0;
        try { if (readerPrefs.containsKey("bgColor")) readerBgColor = new Color(Integer.parseInt(readerPrefs.get("bgColor"), 16)); }
        catch (NumberFormatException ex) { /* Keep the default color. */ }
        autoHideSidebar = ReaderPreferenceValues.bool(readerPrefs, "autoHideSidebar", autoHideSidebar);
        autoScrollSpeed = ReaderPreferenceValues.integer(readerPrefs, "autoScrollSpeed", autoScrollSpeed, 10, 180);
    }

    private void savePreferences() {
        preferenceWriter.submit(Map.of(
                "readingMode", String.valueOf(readingMode),
                "alignmentMode", String.valueOf(alignmentMode),
                "zoomWidth", String.valueOf(zoomWidth),
                "pageGap", String.valueOf(pageGap),
                "dimmerPercent", String.valueOf((int) Math.round(dimmerOpacity * 100)),
                "bgColor", String.format("%06x", readerBgColor.getRGB() & 0xFFFFFF),
                "autoHideSidebar", String.valueOf(autoHideSidebar),
                "autoScrollSpeed", String.valueOf(autoScrollSpeed)));
    }

    private void saveListState() {
        try {
            persistListState();
        } catch (java.io.UncheckedIOException | SecurityException ex) {
            UiPersistenceErrors.show(this, "Не удалось сохранить настройки и прогресс манги.", ex);
        }
    }

    private void persistListState() {
        mangaService.saveMangaState(favoriteManga, historyManga, lastReadChapterMap, readerPrefs);
    }

    private void clearHistory() {
        if (historyManga.isEmpty() || !CatalogListControls.confirmClear(this)) return;
        CatalogListControls.edit(this, historyManga, historyManga::clear, this::persistListState,
                this::refreshCatalog);
    }

    private void updateAuthButtonState(YandexAuthService.Account account) {
        if (account.status() == YandexAuthService.Status.VERIFIED) {
            authBtn.setText("🟡 " + account.profile().title());
            ModernUiFactory.stylePrimaryButton(authBtn, currentTheme);
        } else {
            authBtn.setText(account.status() == YandexAuthService.Status.SAVED
                    ? "🟡 Войти снова" : "🟡 Войти через Яндекс ID");
            ModernUiFactory.styleFlatButton(authBtn, currentTheme);
        }
    }

    private CatalogExploreView buildExploreView() {
        authBtn.addActionListener(e -> showAuthDialog());
        categoryTabs.addActionListener(e -> refreshCatalog());
        sourceSelector.addActionListener(e -> refreshCatalog());
        clearHistoryButton.setVisible(false);
        clearHistoryButton.addActionListener(e -> clearHistory());

        searchField.setToolTipText("Поиск манги, манхвы и маньхуа");
        searchField.getAccessibleContext().setAccessibleName("Поиск манги и манхвы");
        searchField.addActionListener(e -> startSearchFromField());
        JButton find = new JButton("🔍 Найти мангу / манхву");
        find.addActionListener(e -> startSearchFromField());

        JPanel filters = CatalogExploreView.filters(categoryTabs, sourceSelector, clearHistoryButton);
        return new CatalogExploreView("Манга и манхва",
                authBtn, filters, searchField, find, updates, gridContainer, statusLabel);
    }

    private List<ChapterUpdates.Title> chapterChecks(String language) {
        return favoriteManga.values().stream().map(item -> {
            ChapterProgress saved = ChapterProgress.read(item.id, lastReadChapterMap, readerPrefs);
            ChapterUpdates.Progress progress = saved == null ? null : saved.updatePosition();
            return new ChapterUpdates.Title(item.getDisplayTitle() + " · " + item.source, item.source,
                    () -> ChapterUpdates.manga(mangaService.fetchChapters(item), language, progress));
        }).toList();
    }

    private void startSearchFromField() {
        if (categoryTabs.getSelectedIndex() == 0) performSearch(searchField.getText());
        else categoryTabs.setSelectedIndex(0);
    }

    private ComboBoxModel<SourceFilter> sourceModel(int section) {
        return sectionSources.computeIfAbsent(section, ignored -> new DefaultComboBoxModel<>(SourceFilter.values()));
    }

    private SourceFilter selectedSource() {
        SourceFilter source = (SourceFilter) sourceSelector.getSelectedItem();
        return source == null ? SourceFilter.ALL : source;
    }

    private void refreshCatalog() {
        mangaSearch.cancel();
        offlineListRequest.cancel();
        catalogRenderToken.incrementAndGet();
        int idx = categoryTabs.getSelectedIndex();
        var sourceModel = sourceModel(idx);
        if (sourceSelector.getModel() != sourceModel) sourceSelector.setModel(sourceModel);
        updates.showInFavorites(idx == 1, !favoriteManga.isEmpty());
        clearHistoryButton.setVisible(idx == 2 && !historyManga.isEmpty());
        if (idx == 0) {
            performSearch(searchField.getText());
        } else if (idx == 1) {
            renderSavedManga(favoriteManga, "Избранная манга");
        } else if (idx == 2) {
            renderSavedManga(historyManga, "История чтения манги");
        } else if (idx == ON_DEVICE) {
            refreshDownloadedChapters();
        }
    }

    private void renderSavedManga(Map<String, MangaItem> saved, String label) {
        SourceFilter source = selectedSource();
        var visible = saved.values().stream().filter(item -> source.matches(item.source)).toList();
        renderMangaItems(visible, label + " (" + visible.size() + ")");
    }

    private void refreshDownloadedChapters() {
        gridContainer.removeAll();
        gridContainer.setLayout(offlineGrid);
        gridContainer.revalidate();
        gridContainer.repaint();
        statusLabel.setText("Загрузка списка скачанных глав…");
        offlineListRequest.start(offlineStore::list, this::renderDownloadedChapters, error -> {
            LOG.log(java.util.logging.Level.WARNING, "Не удалось прочитать список скачанных глав манги", error);
            statusLabel.setText("Не удалось прочитать скачанные главы на устройстве.");
        });
    }

    private void renderDownloadedChapters(List<ChapterStore.Entry> entries) {
        if (disposed || categoryTabs.getSelectedIndex() != ON_DEVICE) return;
        gridContainer.removeAll();
        SourceFilter source = selectedSource();
        var visible = entries.stream().filter(entry -> source.matches(entry.metadata()
                .getOrDefault("source", entry.metadata().getOrDefault("chapterSource", "")))).toList();
        for (var entry : visible) {
            gridContainer.add(new DownloadedChapterCard(entry, currentTheme,
                    () -> readDownload(entries, entry), () -> removeDownload(entry)));
        }
        long bytes = visible.stream().mapToLong(ChapterStore.Entry::bytes).sum();
        if (entries.isEmpty()) statusLabel.setText("На устройстве пока нет скачанных глав.");
        else if (visible.isEmpty()) statusLabel.setText("Для выбранного источника нет скачанных глав.");
        else statusLabel.setText("Глав на устройстве: " + visible.size() + " · " + DownloadedChapterCard.formatBytes(bytes));
        gridContainer.revalidate();
        gridContainer.repaint();
    }

    private void removeDownload(ChapterStore.Entry entry) {
        workers.submit(() -> !disposed, () -> {
            offlineStore.remove(entry.key());
            return null;
        }, ignored -> {
            if (categoryTabs.getSelectedIndex() == ON_DEVICE) refreshDownloadedChapters();
        }, error -> {
            LOG.log(java.util.logging.Level.WARNING, "Не удалось удалить скачанную главу манги", error);
            if (categoryTabs.getSelectedIndex() == ON_DEVICE) statusLabel.setText("Не удалось удалить скачанную главу.");
        });
    }

    private JPanel buildDetailsView() {
        JPanel panel = new JPanel(new BorderLayout(16, 16));
        panel.setOpaque(false);
        panel.setBorder(new EmptyBorder(18, 22, 18, 22));

        detailsToolbar = new JPanel(new BorderLayout());
        detailsToolbar.setOpaque(false);
        JButton backBtn = new JButton("← Назад в каталог манги");
        backBtn.addActionListener(e -> returnFromDetails(categoryTabs.getSelectedIndex()));

        favToggleBtn.addActionListener(e -> {
            if (currentManga == null) return;
            if (favoriteManga.containsKey(currentManga.id)) {
                favoriteManga.remove(currentManga.id);
                favToggleBtn.setText("☆ В избранное манги");
            } else {
                favoriteManga.put(currentManga.id, currentManga);
                favToggleBtn.setText("★ В избранном манги");
            }
            saveListState();
        });

        detailsToolbar.add(backBtn, BorderLayout.WEST);
        detailsToolbar.add(favToggleBtn, BorderLayout.EAST);

        infoCard = new TitleDetailsCard(detailCover, detailTitle, detailBadges, detailDesc, currentTheme);

        JLabel langLabel = new JLabel("Язык глав:");
        langLabel.setLabelFor(languageCombo);
        langLabel.setFont(ModernUiFactory.uiFont(Font.PLAIN, 12));
        langLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        infoCard.addCoverControl(Box.createVerticalStrut(10));
        infoCard.addCoverControl(langLabel);
        infoCard.addCoverControl(Box.createVerticalStrut(4));

        languageCombo.setMaximumSize(new Dimension(150, 28));
        languageCombo.setAlignmentX(Component.LEFT_ALIGNMENT);
        languageCombo.setEnabled(false);
        languageCombo.addActionListener(e -> onLanguageChanged());
        infoCard.addCoverControl(languageCombo);

        infoCard.addCoverControl(Box.createVerticalStrut(8));
        sortOrderBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        sortOrderBtn.setMaximumSize(new Dimension(150, 28));
        sortOrderBtn.addActionListener(e -> toggleChapterSortOrder());
        infoCard.addCoverControl(sortOrderBtn);

        readerTitleLabel.putClientProperty("html.disable", Boolean.TRUE);
        JPanel body = new JPanel(new BorderLayout(0, 12));
        body.setOpaque(false);
        body.add(infoCard, BorderLayout.NORTH);
        chapterBrowser = new TitleChapterBrowser(chapterJList, chapterStatus, null, this::openChapterAtIndex,
                downloadButton, downloadStatus, () -> {
                    sourceModel(ON_DEVICE).setSelectedItem(SourceFilter.ALL);
                    returnFromDetails(ON_DEVICE);
                });
        body.add(chapterBrowser, BorderLayout.CENTER);
        updateDownloadControls(" ");
        downloadButton.addActionListener(event -> {
            if (downloading) {
                cancelDownload();
                downloadStatus.setText("Скачивание отменено.");
            } else downloadSelectedChapter();
        });
        chapterJList.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !downloading) updateDownloadControls(" ");
        });

        panel.add(detailsToolbar, BorderLayout.NORTH);
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    private void returnFromDetails(int category) {
        cancelDetailRequests();
        cancelDownload();
        currentLoadToken.incrementAndGet();
        if (category != categoryTabs.getSelectedIndex()) categoryTabs.setSelectedIndex(category);
        else if (category == 0) openCatalog();
        else refreshCatalog();
        mainContainer.showCard("EXPLORE", this::showSidebar);
    }

    private void downloadSelectedChapter() {
        MangaItem item = currentManga;
        MangaChapter chapter = chapterJList.getSelectedValue();
        if (disposed || item == null || chapter == null || !chapter.availableOffline) return;
        int token = downloadToken.incrementAndGet();
        downloading = true;
        updateDownloadControls("Скачивание главы…");
        downloadRequest.start(() -> MangaOfflineChapter.download(offlineStore, mangaService, item, chapter,
                        () -> !disposed && token == downloadToken.get()), entry -> {
                    downloading = false;
                    updateDownloadControls("Глава скачана · " + DownloadedChapterCard.formatBytes(entry.bytes()));
                }, error -> {
                    downloading = false;
                    LOG.log(java.util.logging.Level.WARNING, "Не удалось скачать главу манги", error);
                    updateDownloadControls("Не удалось скачать главу. Проверьте её доступность и свободное место.");
                });
    }

    private void cancelDownload() {
        downloadToken.incrementAndGet();
        downloadRequest.cancel();
        downloading = false;
        updateDownloadControls(" ");
    }

    private void updateDownloadControls(String feedback) {
        MangaChapter selected = chapterJList.getSelectedValue();
        boolean restricted = selected != null && !selected.availableOffline;
        String hint = restricted && !downloading ? "Источник не разрешает скачивать выбранную главу." : null;
        downloadButton.setText(downloading ? "Отменить скачивание" : "Скачать выбранную главу");
        downloadButton.setEnabled(!disposed && (downloading || selected != null && !restricted));
        downloadButton.setToolTipText(hint);
        downloadStatus.setText(hint != null && feedback.isBlank() ? hint : feedback);
    }

    private void toggleChapterSortOrder() {
        chapters.toggleOrder();
        sortOrderBtn.setText(chapters.isAscending() ? "Порядок: 1 → N" : "Порядок: N → 1");
        applyLanguageFilter();
    }

    private JPanel buildReaderView() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(readerBgColor);

        readerToolbar = new JPanel(new BorderLayout(0, 7));
        readerToolbar.setBorder(new EmptyBorder(10, 0, 8, 0));
        JPanel controls = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 4));
        controls.setOpaque(false);
        controls.setBorder(new EmptyBorder(0, 8, 0, 8));

        JButton backBtn = new JButton("← К главам");
        backBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        backBtn.addActionListener(e -> leaveReader());

        settingsPopupBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        settingsPopupBtn.setToolTipText("Настройки чтения: выравнивание по центру, ширина, яркость, автоскролл (S)");
        settingsPopupBtn.addActionListener(e -> showMiniSettingsDialog());

        zenToggleBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        zenToggleBtn.setToolTipText("Дзен-режим: скрыть боковую панель приложения для чтения (F11)");
        zenToggleBtn.addActionListener(e -> toggleZenMode());

        controls.add(backBtn);
        controls.add(settingsPopupBtn);
        controls.add(zenToggleBtn);

        readerTitleLabel.setFont(ModernUiFactory.uiFont(Font.BOLD, 13));
        readerTitleLabel.setHorizontalAlignment(SwingConstants.LEADING);
        readerTitleLabel.setBorder(new EmptyBorder(0, 14, 0, 14));


        btnModeScroll.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        btnModeScroll.setToolTipText("Режим бесшовной вертикальной ленты (Webtoon с автоскроллом)");
        btnModeScroll.addActionListener(e -> setReadingMode(MODE_SCROLL));

        btnModePaged.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        btnModePaged.setToolTipText("Классический постраничный режим чтения (листание страниц)");
        btnModePaged.addActionListener(e -> setReadingMode(MODE_PAGED));

        prevPageBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        prevPageBtn.setToolTipText("Предыдущая страница (Клавиша: Влево / A)");
        prevPageBtn.getAccessibleContext().setAccessibleName("Предыдущая страница");
        prevPageBtn.addActionListener(e -> navigateReader(-1));

        pageCounterLabel.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));

        nextPageBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        nextPageBtn.setToolTipText("Следующая страница (Клавиша: Вправо / D / Пробел)");
        nextPageBtn.getAccessibleContext().setAccessibleName("Следующая страница");
        nextPageBtn.addActionListener(e -> navigateReader(1));

        autoScrollBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        autoScrollBtn.setToolTipText("Включить/остановить плавный автоскролл вниз (Пробел)");
        autoScrollBtn.addActionListener(e -> toggleAutoScroll());

        scrollProgressLabel.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));

        prevChapterBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        prevChapterBtn.setToolTipText("Предыдущая глава (Клавиша: [)");
        prevChapterBtn.getAccessibleContext().setAccessibleName("Предыдущая глава");
        prevChapterBtn.addActionListener(e -> goChapter(-1));

        nextChapterBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        nextChapterBtn.setToolTipText("Следующая глава (Клавиша: ])");
        nextChapterBtn.getAccessibleContext().setAccessibleName("Следующая глава");
        nextChapterBtn.addActionListener(e -> goChapter(1));

        controls.add(btnModeScroll);
        controls.add(btnModePaged);
        controls.add(Box.createHorizontalStrut(6));

        controls.add(autoScrollBtn);
        controls.add(scrollProgressLabel);

        controls.add(prevPageBtn);
        controls.add(pageCounterLabel);
        controls.add(nextPageBtn);

        controls.add(Box.createHorizontalStrut(6));
        controls.add(prevChapterBtn);
        controls.add(nextChapterBtn);

        readerToolbar.add(readerTitleLabel, BorderLayout.NORTH);
        readerToolbar.add(controls, BorderLayout.CENTER);

        readerCanvasPanel.setBackground(readerBgColor);

        readerScrollPane = new JScrollPane(readerCanvasPanel);
        readerScrollPane.setBorder(null);
        readerScrollPane.getViewport().setBackground(readerBgColor);
        SmoothScrollUtil.enhance(readerScrollPane);
        readerScrollPane.getVerticalScrollBar().setUnitIncrement(64);

        readerScrollPane.getVerticalScrollBar().addAdjustmentListener(e -> updateScrollProgress());

        panel.setFocusable(true);
        panel.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_RIGHT || e.getKeyCode() == KeyEvent.VK_D) {
                    if (readingMode == MODE_PAGED) navigateReader(1);
                    else scrollVertically(450);
                } else if (e.getKeyCode() == KeyEvent.VK_LEFT || e.getKeyCode() == KeyEvent.VK_A) {
                    if (readingMode == MODE_PAGED) navigateReader(-1);
                    else scrollVertically(-450);
                } else if (e.getKeyCode() == KeyEvent.VK_SPACE) {
                    if (readingMode == MODE_SCROLL) toggleAutoScroll();
                    else navigateReader(1);
                } else if (e.getKeyCode() == KeyEvent.VK_DOWN) {
                    scrollVertically(250);
                } else if (e.getKeyCode() == KeyEvent.VK_UP) {
                    scrollVertically(-250);
                } else if (e.getKeyCode() == KeyEvent.VK_PAGE_DOWN) {
                    if (readingMode == MODE_PAGED) navigateReader(1);
                    else scrollVertically(600);
                } else if (e.getKeyCode() == KeyEvent.VK_PAGE_UP) {
                    if (readingMode == MODE_PAGED) navigateReader(-1);
                    else scrollVertically(-600);
                } else if (e.getKeyCode() == KeyEvent.VK_S) {
                    showMiniSettingsDialog();
                } else if (e.getKeyCode() == KeyEvent.VK_F11) {
                    toggleZenMode();
                } else if (e.getKeyCode() == KeyEvent.VK_OPEN_BRACKET) {
                    goChapter(-1);
                } else if (e.getKeyCode() == KeyEvent.VK_CLOSE_BRACKET) {
                    goChapter(1);
                }
            }
        });

        panel.add(readerToolbar, BorderLayout.NORTH);
        panel.add(readerScrollPane, BorderLayout.CENTER);

        readerFooter = new JPanel(new FlowLayout(FlowLayout.CENTER, 20, 8));
        JButton prevChBottomBtn = new JButton("← Предыдущая глава");
        JButton nextChBottomBtn = new JButton("Следующая глава →");
        prevChBottomBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 13));
        nextChBottomBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 13));
        prevChBottomBtn.addActionListener(e -> goChapter(-1));
        nextChBottomBtn.addActionListener(e -> goChapter(1));
        readerFooter.add(prevChBottomBtn);
        readerFooter.add(nextChBottomBtn);
        panel.add(readerFooter, BorderLayout.SOUTH);

        updateModeButtonsUi();
        return panel;
    }

    private void setReadingMode(int mode) {
        if (this.readingMode != mode) {
            stopAutoScroll();
            this.readingMode = mode;
            savePreferences();
            updateModeButtonsUi();
            renderReaderPages();
        }
    }

    private void updateModeButtonsUi() {
        CatalogToolbar.styleMode(btnModeScroll, readingMode == MODE_SCROLL, currentTheme);
        CatalogToolbar.styleMode(btnModePaged, readingMode == MODE_PAGED, currentTheme);
        if (readingMode == MODE_SCROLL) {
            autoScrollBtn.setVisible(true);
            scrollProgressLabel.setVisible(true);

            prevPageBtn.setVisible(false);
            pageCounterLabel.setVisible(false);
            nextPageBtn.setVisible(false);
        } else {
            autoScrollBtn.setVisible(false);
            scrollProgressLabel.setVisible(false);

            prevPageBtn.setVisible(true);
            pageCounterLabel.setVisible(true);
            nextPageBtn.setVisible(true);
        }
        revalidate();
        repaint();
    }

    private void toggleAutoScroll() {
        if (autoScroll != null && autoScroll.isRunning()) {
            stopAutoScroll();
        } else {
            startAutoScroll();
        }
    }

    private void startAutoScroll() {
        if (readerScrollPane == null) return;
        if (autoScroll == null) {
            autoScroll = new AutoScrollController(readerScrollPane, () -> autoScrollSpeed, 30,
                    false, position -> {}, this::stopAutoScroll);
        }
        autoScrollBtn.setText("⏸ Стоп");
        CatalogToolbar.styleMode(autoScrollBtn, true, currentTheme);

        autoScroll.start();
    }

    void stopAutoScroll() {
        if (autoScroll != null) autoScroll.stop();
        autoScrollBtn.setText("▶ Автоскролл");
        CatalogToolbar.styleMode(autoScrollBtn, false, currentTheme);
    }

    private void scrollVertically(int delta) {
        if (readerScrollPane == null) return;
        JScrollBar vbar = readerScrollPane.getVerticalScrollBar();
        vbar.setValue(vbar.getValue() + delta);
    }

    private void updateScrollProgress() {
        if (readerScrollPane == null) return;
        JScrollBar vbar = readerScrollPane.getVerticalScrollBar();
        int max = vbar.getMaximum() - vbar.getVisibleAmount();
        if (max <= 0) {
            scrollProgressLabel.setText("100%");
            return;
        }
        int cur = vbar.getValue();
        int pct = Math.max(0, Math.min(100, (int) Math.round((double) cur * 100.0 / max)));
        scrollProgressLabel.setText(pct + "%");
    }

    private void toggleZenMode() {
        isZenActive = !isZenActive;
        zenToggleBtn.setText(isZenActive ? "◨ Меню" : "⛶ Дзен");
        if (onToggleSidebar != null) {
            onToggleSidebar.accept(!isZenActive);
        }
        SwingUtilities.invokeLater(this::renderReaderPages);
    }

    private void setAlignmentMode(int mode) {
        this.alignmentMode = mode;
        savePreferences();
        renderReaderPages();
    }

    private void adjustZoom(int delta) {
        alignmentMode = ALIGN_CENTER;
        zoomWidth = Math.max(500, Math.min(1800, zoomWidth + delta));
        savePreferences();
        renderReaderPages();
    }

    private void showMiniSettingsDialog() {
        Window parent = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = new JDialog(parent instanceof Frame ? (Frame) parent : null, "⚙️ Настройки чтения манги", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setLayout(new BorderLayout()); dialog.setResizable(false);
        var state = new MangaSettingsView.State(readingMode, alignmentMode, zoomWidth, pageGap, autoScrollSpeed, dimmerOpacity, autoHideSidebar);
        var actions = new MangaSettingsView.Actions(this::setReadingMode,
                value -> { alignmentMode = value; renderReaderPages(); savePreferences(); },
                (value, center) -> { zoomWidth = value; if (center || alignmentMode == ALIGN_FIT_WIDTH) alignmentMode = ALIGN_CENTER; renderReaderPages(); savePreferences(); },
                value -> { pageGap = value; renderReaderPages(); savePreferences(); },
                value -> { autoScrollSpeed = value; savePreferences(); },
                value -> { dimmerOpacity = (100 - value) / 100.0; renderReaderPages(); savePreferences(); },
                value -> { applyCanvasBackground(value); savePreferences(); },
                value -> { autoHideSidebar = value; if (onToggleSidebar != null) onToggleSidebar.accept(!value); savePreferences(); });
        dialog.add(MangaSettingsView.create(state, actions, dialog::dispose, currentTheme));
        dialog.pack(); dialog.setLocationRelativeTo(this); dialog.setVisible(true);
    }

    public void showAuthDialog() {
        AuthDialog.show(this, currentTheme);
    }

    private void navigateReader(int dir) {
        int pages = pageCount();
        if (readingMode == MODE_PAGED && pages > 0) {
            int nextP = currentPageIndex + dir;
            if (nextP >= 0 && nextP < pages) {
                currentPageIndex = nextP;
                offlineScrollOffset = 0;
                rememberOfflinePage();
                renderReaderPages();
                return;
            }
            openNeighborChapter(dir, dir < 0);
            return;
        }
        goChapter(dir);
    }

    private int pageCount() {
        return currentDownload == null ? currentPages.size() : currentDownload.parts();
    }

    private void performSearch(String query) {
        if (disposed) return;
        catalogRenderToken.incrementAndGet();
        searchStarted = true;
        statusLabel.setText("⏳ Поиск манги и манхвы в онлайн-источниках...");
        gridContainer.removeAll();
        gridContainer.setLayout(catalogGrid);
        gridContainer.revalidate();
        gridContainer.repaint();

        String source = selectedSource().toString();

        mangaSearch.start(() -> mangaService.searchMangaDetailed(query, source), result -> {
                    String message = "Найдено манги/манхвы: " + result.items().size();
                    if (!result.failedSources().isEmpty()) {
                        message += " · Не удалось загрузить: " + String.join(", ", result.failedSources());
                    }
                    renderMangaItems(result.items(), message);
                }, error -> {
                    LOG.log(java.util.logging.Level.WARNING, "Ошибка поиска манги", error);
                    statusLabel.setText("Не удалось выполнить поиск манги. Повторите попытку.");
                });
    }

    private void renderMangaItems(List<MangaItem> items, String statusMsg) {
        int token = catalogRenderToken.incrementAndGet();
        gridContainer.removeAll();
        gridContainer.setLayout(catalogGrid);
        for (MangaItem item : items) {
            gridContainer.add(createMangaCard(item, token));
        }
        statusLabel.setText(statusMsg);
        gridContainer.revalidate();
        gridContainer.repaint();
    }

    private JPanel createMangaCard(MangaItem item, int token) {
        int section = categoryTabs.getSelectedIndex();
        Map<String, MangaItem> savedList = section == 1 ? favoriteManga : section == 2 ? historyManga : null;
        String removeLabel = section == 1 ? "Убрать из избранного" : "Убрать из истории";
        Runnable remove = savedList == null ? null : () -> CatalogListControls.edit(this, savedList,
                () -> savedList.remove(item.id), this::persistListState, this::refreshCatalog);
        String lastRead = lastReadChapterMap.getOrDefault(item.id, "");
        String badge = item.source + " • " + item.rating + (lastRead.isEmpty() ? "" : " • Читаете: " + lastRead);
        return CatalogCard.create(item.getDisplayTitle(), badge, item.description, 125,
                "Открыть тайтл 📖", currentTheme, cover -> {
                    if (item.coverUrl == null || item.coverUrl.isEmpty()) return;
                    workers.execute(() -> {
                        if (disposed || token != catalogRenderToken.get()) return;
                        BufferedImage image = mangaService.loadImageCached(item.coverUrl);
                        if (image == null) return;
                        ImageIcon icon = new ImageIcon(createSmoothThumbnail(image, 92, 132));
                        SwingUtilities.invokeLater(() -> {
                            if (!disposed && token == catalogRenderToken.get()) cover.setCover(icon);
                        });
                    });
                }, () -> showMangaDetails(item), removeLabel, remove);
    }

    List<ContinueReadingPanel.Entry> recentReading() {
        var recent = new ArrayList<>(historyManga.values());
        Collections.reverse(recent);
        return recent.stream().filter(item -> !lastReadChapterMap.getOrDefault(item.id, "").isBlank())
                .map(item -> new ContinueReadingPanel.Entry(item.id, item.rusTitle.isBlank() ? item.title : item.rusTitle,
                        lastReadChapterMap.get(item.id) + " · " + item.source))
                .toList();
    }

    boolean resumeReading(String id) {
        MangaItem item = historyManga.get(id);
        ChapterProgress progress = ChapterProgress.read(id, lastReadChapterMap, readerPrefs);
        if (disposed || item == null || progress == null) return false;
        cancelDetailRequests();
        pageUrlsRequest.cancel();
        offlineResumeRequest.start(offlineStore::list, entries -> {
            var title = entries.stream().filter(entry -> entry.key().titleId().equals(id)).toList();
            var saved = progress.find(title, entry -> entry.key().chapterId(),
                    entry -> entry.metadata().getOrDefault("number", ""));
            if (saved == null) showMangaDetails(item, progress);
            else readDownload(entries, saved);
        }, error -> {
            LOG.log(java.util.logging.Level.WARNING, "Не удалось найти скачанную главу для продолжения чтения", error);
            showMangaDetails(item, progress);
        });
        return true;
    }

    private void showMangaDetails(MangaItem item) {
        showMangaDetails(item, null);
    }

    private void showMangaDetails(MangaItem item, ChapterProgress resume) {
        if (disposed) return;
        flushOfflinePage();
        closePageScroll();
        updates.cancel();
        offlineResumeRequest.cancel();
        long version = resumeVersion;
        cancelDetailRequests();
        cancelDownload();
        pageUrlsRequest.cancel();
        currentLoadToken.incrementAndGet();
        chapterLoading = false;
        currentPages = Collections.emptyList();
        currentDownload = null;
        readerDownloads = List.of();
        this.currentManga = item;
        if (resume == null && (historyManga.containsKey(item.id) || lastReadChapterMap.getOrDefault(item.id, "").isBlank())) {
            historyManga.put(item.id, item);
            saveListState();
        }

        detailTitle.setText((item.rusTitle != null && !item.rusTitle.isEmpty()) ? item.rusTitle : item.title);
        detailBadges.setText("Источник: " + item.source + "   |   Рейтинг: " + item.rating + "   |   Статус: " + item.status);
        detailDesc.setText(item.description);
        favToggleBtn.setText(favoriteManga.containsKey(item.id) ? "★ В избранном манги" : "☆ В избранное манги");

        detailCover.showPlaceholder("Загрузка...");
        chapters.clear();
        chapterListModel.clear();
        chapterStatus.setText("Загрузка глав...");
        updatingLanguage = true;
        try {
            languageCombo.removeAllItems();
            languageCombo.setEnabled(false);
        } finally {
            updatingLanguage = false;
        }
        mainContainer.showCard("DETAILS");

        detailCoverRequest.start(() -> {
            var image = mangaService.loadImageCached(item.coverUrl);
            return image == null ? null : new ImageIcon(createSmoothThumbnail(image, 145, 205));
        }, this::showDetailCover, error -> {
            LOG.log(java.util.logging.Level.WARNING, "Не удалось загрузить обложку", error);
            showDetailCover(null);
        });

        detailChaptersRequest.start(() -> List.copyOf(mangaService.fetchChapters(item)), loaded -> {
            chapters.setChapters(loaded);
            boolean resumeActive = resume != null && version == resumeVersion;
            int target = resumeActive ? chapters.selectSavedChapter(resume) : -1;
            buildLanguageSelector();
            chapterStatus.setText(loaded.isEmpty() ? "Главы не найдены" : " ");
            if (resumeActive) {
                if (target < 0) chapterStatus.setText("Сохранённую главу не удалось определить. Выберите главу из списка.");
                else openChapterAtIndex(target);
            }
        }, error -> showChapterListError("мангу", error));

        if (item.source != null && (item.source.startsWith("MangaLib") || item.source.startsWith("Remanga"))) {
            detailDescriptionRequest.start(() -> mangaService.fetchDescription(item), full -> {
                if (full != null && !full.isEmpty()) {
                    detailDesc.setText(full);
                    detailDesc.setCaretPosition(0);
                }
            }, error -> LOG.log(java.util.logging.Level.WARNING, "Не удалось загрузить описание манги", error));
        }
    }

    private void cancelDetailRequests() {
        detailCoverRequest.cancel();
        detailChaptersRequest.cancel();
        detailDescriptionRequest.cancel();
    }

    private void showDetailCover(ImageIcon icon) {
        if (icon == null) detailCover.showPlaceholder("Обложка недоступна");
        else detailCover.setCover(icon);
    }

    private void showChapterListError(String titleType, Throwable error) {
        LOG.log(java.util.logging.Level.WARNING, "Ошибка загрузки списка глав", error);
        chapterStatus.setText("Не удалось загрузить главы. Попробуйте открыть " + titleType + " снова.");
    }

    private void openChapterAtIndex(int idx) {
        openChapterAtIndex(idx, false);
    }

    private void openChapterAtIndex(int idx, boolean startAtLastPage) {
        if (idx < 0 || idx >= chapters.visible().size()) return;
        currentChapterIndex = idx;
        currentPageIndex = 0;
        currentLoadToken.incrementAndGet();
        chapterLoading = true;
        currentPages = Collections.emptyList();
        pageCounterLabel.setText("");
        chapterJList.setSelectedIndex(idx);
        chapterJList.ensureIndexIsVisible(idx);

        MangaChapter ch = chapters.visible().get(idx);
        stopAutoScroll();
        SmoothScrollUtil.resetScroll(readerScrollPane, 0);
        readerTitleLabel.setText(ch.toString() + " — загрузка страниц...");
        readerCanvasPanel.removeAll();

        JLabel loadingIndicator = new JLabel("⏳ Загрузка страниц главы " + ch.number + "...", SwingConstants.CENTER);
        loadingIndicator.setForeground(UiColors.contrastingText(readerBgColor));
        loadingIndicator.setFont(ModernUiFactory.uiFont(Font.PLAIN, 15));
        loadingIndicator.setAlignmentX(Component.CENTER_ALIGNMENT);
        readerCanvasPanel.add(Box.createVerticalStrut(80));
        readerCanvasPanel.add(loadingIndicator);
        readerCanvasPanel.revalidate();
        readerCanvasPanel.repaint();

        showReader();

        pageUrlsRequest.start(() -> mangaService.fetchPageUrls(ch), loaded -> {
            chapterLoading = false;
            readerTitleLabel.setText(ch.toString());
            currentPages = loaded == null ? Collections.emptyList() : loaded;
            if (!currentPages.isEmpty()) rememberChapter(ch);
            currentPageIndex = startAtLastPage ? Math.max(0, currentPages.size() - 1) : 0;
            renderReaderPages();
        }, error -> {
            LOG.log(java.util.logging.Level.WARNING, "Ошибка загрузки страниц главы", error);
            chapterLoading = false;
            readerTitleLabel.setText(ch.toString());
            currentPages = Collections.emptyList();
            renderReaderPages();
        });
    }

    private void goChapter(int dir) {
        openNeighborChapter(dir, false);
    }

    private void openNeighborChapter(int dir, boolean startAtLastPage) {
        int next = currentChapterIndex + dir;
        if (currentDownload == null) openChapterAtIndex(next, startAtLastPage);
        else openDownloadedChapter(next, startAtLastPage);
    }

    private void showReader() {
        mainContainer.showCard("READER", () -> {
            if (autoHideSidebar && onToggleSidebar != null) {
                onToggleSidebar.accept(false);
                isZenActive = true;
                zenToggleBtn.setText("◨ Меню");
            }
        });
    }

    private void leaveReader() {
        stopAutoScroll();
        flushOfflinePage();
        closePageScroll();
        pageUrlsRequest.cancel();
        currentLoadToken.incrementAndGet();
        chapterLoading = false;
        if (currentDownload == null) mainContainer.showCard("DETAILS", this::showSidebar);
        else {
            currentDownload = null;
            readerDownloads = List.of();
            if (categoryTabs.getSelectedIndex() != ON_DEVICE) categoryTabs.setSelectedIndex(ON_DEVICE);
            mainContainer.showCard("EXPLORE", this::showSidebar);
        }
    }

    private void readDownload(List<ChapterStore.Entry> entries, ChapterStore.Entry selected) {
        if (disposed) return;
        cancelDetailRequests();
        cancelDownload();
        pageUrlsRequest.cancel();
        mangaSearch.cancel();
        readerDownloads = MangaOfflineChapter.neighbors(entries, selected);
        String id = selected.key().titleId();
        currentManga = historyManga.get(id);
        if (currentManga == null) currentManga = favoriteManga.get(id);
        if (currentManga == null) currentManga = MangaOfflineChapter.title(selected);
        openDownloadedChapter(readerDownloads.indexOf(selected), false);
    }

    private void openDownloadedChapter(int index, boolean startAtLastPage) {
        if (index < 0 || index >= readerDownloads.size()) return;
        flushOfflinePage();
        closePageScroll();
        currentChapterIndex = index;
        currentDownload = readerDownloads.get(index);
        currentPages = Collections.emptyList();
        currentLoadToken.incrementAndGet();
        chapterLoading = false;
        stopAutoScroll();
        MangaPageScroll.Position position = startAtLastPage
                ? new MangaPageScroll.Position(currentDownload.parts() - 1, 0)
                : savedOfflinePosition(currentDownload);
        currentPageIndex = position.page();
        offlineScrollOffset = position.offset();
        rememberOfflinePage();
        rememberChapter(MangaOfflineChapter.chapter(currentDownload));
        showReader();
        renderReaderPages();
    }

    private void rememberChapter(MangaChapter chapter) {
        if (currentManga == null) return;
        historyManga.remove(currentManga.id);
        historyManga.put(currentManga.id, currentManga);
        ChapterProgress.remember(currentManga.id, chapter.id, chapter.volume, chapter.number, lastReadChapterMap, readerPrefs);
        offlineProgressSave.stop();
        saveListState();
    }

    private MangaPageScroll.Position savedOfflinePosition(ChapterStore.Entry entry) {
        String saved = readerPrefs.getOrDefault(OFFLINE_PAGE + entry.key().titleId(), "");
        String prefix = entry.key().chapterId() + "\n";
        if (!saved.startsWith(prefix)) return new MangaPageScroll.Position(0, 0);
        String[] parts = saved.substring(prefix.length()).split("\n", 2);
        int page = offlineCoordinate(parts[0], entry.parts() - 1);
        int offset = parts.length > 1
                ? offlineCoordinate(parts[1], MangaPageScroll.OFFSET_SCALE - 1) : 0;
        return new MangaPageScroll.Position(page, offset);
    }

    private static int offlineCoordinate(String value, int limit) {
        try {
            return Math.max(0, Math.min(Integer.parseInt(value), limit));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private void rememberOfflinePage() {
        if (currentDownload == null) return;
        var key = currentDownload.key();
        String position = key.chapterId() + "\n" + currentPageIndex + "\n" + offlineScrollOffset;
        if (!position.equals(readerPrefs.put(OFFLINE_PAGE + key.titleId(), position))) offlineProgressSave.restart();
    }

    private void flushOfflinePage() {
        if (!offlineProgressSave.isRunning()) return;
        offlineProgressSave.stop();
        saveListState();
    }

    private void onLanguageChanged() {
        if (updatingLanguage) return;
        if (languageCombo.getItemCount() == 0) return;
        int idx = languageCombo.getSelectedIndex();
        if (idx >= 0 && idx < chapters.languages().size()) {
            chapters.selectLanguage(chapters.languages().get(idx));
            applyLanguageFilter();
        }
    }

    private void buildLanguageSelector() {
        updatingLanguage = true;
        try {
            languageCombo.removeAllItems();
            for (String language : chapters.languages()) {
                languageCombo.addItem(switch (language) {
                    case "ru" -> "🇷🇺 Русский";
                    case "en" -> "🇬🇧 English";
                    case "" -> "Язык не указан";
                    default -> language;
                });
            }
            if (languageCombo.getItemCount() > 0) {
                languageCombo.setSelectedIndex(chapters.languages().indexOf(chapters.language()));
                languageCombo.setEnabled(true);
            } else {
                languageCombo.setEnabled(false);
            }
        } finally {
            updatingLanguage = false;
        }
        applyLanguageFilter();
    }

    private void applyLanguageFilter() {
        chapterListModel.clear();
        for (MangaChapter ch : chapters.visible()) {
            chapterListModel.addElement(ch);
        }
        if (!chapters.visible().isEmpty()) {
            chapterJList.setSelectedIndex(0);
        }
    }

    private void renderReaderPages() {
        if (disposed || chapterLoading) return;
        closePageScroll();
        readerCanvasPanel.removeAll();
        readerCanvasPanel.setBackground(readerBgColor);
        readerScrollPane.getViewport().setBackground(readerBgColor);
        final int token = currentLoadToken.incrementAndGet();
        int pages = pageCount();

        if (pages == 0) {
            JPanel errCard = new JPanel();
            errCard.setLayout(new BoxLayout(errCard, BoxLayout.Y_AXIS));
            errCard.setOpaque(false);
            errCard.setAlignmentX(Component.CENTER_ALIGNMENT);

            JLabel msg1 = new JLabel("⚠️ Не удалось загрузить страницы для этой главы.", SwingConstants.CENTER);
            msg1.setFont(ModernUiFactory.uiFont(Font.BOLD, 15));
            msg1.setForeground(UiColors.contrastingText(readerBgColor));
            msg1.setAlignmentX(Component.CENTER_ALIGNMENT);

            JLabel msg2 = new JLabel("Сервер источника занят, глава платная или доступна только на сайте.", SwingConstants.CENTER);
            msg2.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
            msg2.setForeground(UiColors.contrastingText(readerBgColor));
            msg2.setAlignmentX(Component.CENTER_ALIGNMENT);

            JButton retryBtn = new JButton("🔄 Повторить попытку загрузки главы");
            ModernUiFactory.stylePrimaryButton(retryBtn, currentTheme);
            retryBtn.setAlignmentX(Component.CENTER_ALIGNMENT);
            retryBtn.addActionListener(e -> openChapterAtIndex(currentChapterIndex));

            JButton backToChBtn = new JButton("← Выбрать другую главу");
            ModernUiFactory.styleFlatButton(backToChBtn, currentTheme);
            backToChBtn.setAlignmentX(Component.CENTER_ALIGNMENT);
            backToChBtn.addActionListener(e -> leaveReader());

            errCard.add(Box.createVerticalStrut(60));
            errCard.add(msg1);
            errCard.add(Box.createVerticalStrut(8));
            errCard.add(msg2);
            errCard.add(Box.createVerticalStrut(20));
            errCard.add(retryBtn);
            errCard.add(Box.createVerticalStrut(10));
            errCard.add(backToChBtn);

            readerCanvasPanel.add(errCard);
            readerCanvasPanel.revalidate();
            readerCanvasPanel.repaint();
            return;
        }

        int targetW = zoomWidth;
        String offline = currentDownload == null ? "" : " · На устройстве";

        if (readingMode == MODE_PAGED) {
            if (currentPageIndex < 0) currentPageIndex = 0;
            if (currentPageIndex >= pages) currentPageIndex = pages - 1;

            readerTitleLabel.setText("Страница " + (currentPageIndex + 1) + " / " + pages + offline);
            pageCounterLabel.setText("Стр. " + (currentPageIndex + 1) + " / " + pages);
            addFastPageCanvas(currentPageIndex, targetW, true, token);
        } else {
            readerTitleLabel.setText("Всего страниц: " + pages + " (Webtoon лента)" + offline);
            var local = currentDownload == null ? null : currentDownload.key();
            List<String> urls = currentPages;
            var start = local == null ? new MangaPageScroll.Position(0, 0)
                    : new MangaPageScroll.Position(currentPageIndex, offlineScrollOffset);
            pageScroll = new MangaPageScroll(readerScrollPane, pages, start,
                    (index, retry) -> createReaderPage(index, targetW, false, page -> retry.run()),
                    (index, complete) -> requestPage(local, urls, index, token, complete),
                    position -> {
                        if (local != null) {
                            currentPageIndex = position.page();
                            offlineScrollOffset = position.offset();
                            rememberOfflinePage();
                        }
                    }, index -> pageError(local, index), () -> currentTheme);
        }

        if (pageScroll == null) {
            SwingUtilities.invokeLater(() -> {
                if (!disposed && token == currentLoadToken.get()) {
                    SmoothScrollUtil.resetScroll(readerScrollPane, 0);
                    updateScrollProgress();
                }
            });
        }
        readerCanvasPanel.revalidate();
        readerCanvasPanel.repaint();
    }

    private void addFastPageCanvas(int index, int targetWidth, boolean clickToTurn, int token) {
        ChapterStore.Key local = currentDownload == null ? null : currentDownload.key();
        List<String> urls = currentPages;
        MangaPageView pagePanel = createReaderPage(index, targetWidth, clickToTurn,
                page -> loadPage(page, urls, local, index, token));
        readerCanvasPanel.add(pagePanel);
        loadPage(pagePanel, urls, local, index, token);
    }

    private MangaPageView createReaderPage(int index, int targetWidth, boolean clickToTurn,
                                          Consumer<MangaPageView> retry) {
        MangaPageView pagePanel = new MangaPageView(
                index + 1,
                targetWidth,
                alignmentMode,
                dimmerOpacity,
                pageGap,
                clickToTurn,
                () -> navigateReader(-1),
                () -> navigateReader(1),
                retry
        );
        pagePanel.setCanvasBackground(readerBgColor);
        return pagePanel;
    }

    private void closePageScroll() {
        if (pageScroll == null) return;
        pageScroll.close();
        pageScroll = null;
    }

    private void applyCanvasBackground(Color background) {
        readerBgColor = background;
        readerCanvasPanel.setBackground(background);
        readerScrollPane.getViewport().setBackground(background);
        updateCanvasText(readerCanvasPanel, background);
        readerCanvasPanel.repaint();
    }

    private static void updateCanvasText(Container parent, Color background) {
        for (Component component : parent.getComponents()) {
            if (component instanceof MangaPageView page) page.setCanvasBackground(background);
            else if (component instanceof JLabel label) label.setForeground(UiColors.contrastingText(background));
            else if (component instanceof JPanel panel) updateCanvasText(panel, background);
        }
    }

    private void loadPage(MangaPageView page, List<String> urls, ChapterStore.Key local, int index, int token) {
        requestPage(local, urls, index, token, image -> {
            if (image != null) {
                page.setImage(image);
                readerCanvasPanel.revalidate();
            } else {
                page.setError(pageError(local, index), currentTheme);
            }
        });
    }

    private Runnable requestPage(ChapterStore.Key local, List<String> urls, int index, int token,
                                 Consumer<BufferedImage> complete) {
        if (local == null) return pageLoader.load(urls.get(index), token, complete);
        return pageLoader.load(() -> MangaOfflineChapter.readPage(offlineStore, local, index), token, complete);
    }

    private static String pageError(ChapterStore.Key local, int index) {
        String message = local == null ? "Не удалось загрузить страницу " : "Не удалось открыть скачанную страницу ";
        return message + (index + 1);
    }

    private static Image createSmoothThumbnail(BufferedImage src, int targetW, int targetH) {
        BufferedImage thumb = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = thumb.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_SPEED);
        g2.drawImage(src, 0, 0, targetW, targetH, null);
        g2.dispose();
        return thumb;
    }

    public void applyTheme(ThemePalette theme) {
        if (theme == null) return;
        this.currentTheme = theme;
        exploreView.applyTheme(theme);
        infoCard.applyTheme(theme);
        chapterBrowser.applyTheme(theme);
        for (Component component : gridContainer.getComponents()) {
            if (component instanceof DownloadedChapterCard card) card.applyTheme(theme);
        }
        CatalogToolbar.apply(detailsToolbar, theme);
        CatalogToolbar.apply(readerToolbar, theme);
        CatalogToolbar.apply(readerFooter, theme);
        ModernUiFactory.styleScrollPane(readerScrollPane, theme);
        for (Component component : readerCanvasPanel.getComponents()) {
            if (component instanceof MangaPageView page) page.applyTheme(theme);
        }
        updateAuthButtonState(yandexService.account());
        ModernUiFactory.stylePrimaryButton(settingsPopupBtn, theme);
        updateModeButtonsUi();
        CatalogToolbar.styleMode(autoScrollBtn, autoScroll != null && autoScroll.isRunning(), theme);
        revalidate();
        repaint();
    }
}
