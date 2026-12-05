package com.luminaread.ui;

import com.luminaread.model.Chapter;
import com.luminaread.model.ReaderSettings;
import com.luminaread.model.ranobe.RanobeChapter;
import com.luminaread.model.ranobe.RanobeChapterContent;
import com.luminaread.model.ranobe.RanobeItem;
import com.luminaread.parser.PaginationEngine;
import com.luminaread.service.IRanobeService;
import com.luminaread.service.ITtsService;
import com.luminaread.service.MediaCacheService;
import com.luminaread.service.TtsService;
import com.luminaread.service.YandexAuthService;
import com.luminaread.service.catalog.CatalogPreferences;
import com.luminaread.service.catalog.ChapterUpdates;
import com.luminaread.service.offline.ChapterStore;
import com.luminaread.service.offline.ChapterStore.Entry;
import com.luminaread.util.WrapLayout;
import com.luminaread.service.ranobe.RanobeCoverLoader;
import com.luminaread.util.LatestRequest;
import com.luminaread.util.HtmlSanitizer;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.text.DefaultCaret;
import java.awt.*;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

public class RanobePanel extends JPanel {
    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(RanobePanel.class.getName());

    public static final int MODE_SCROLL = 0;
    public static final int MODE_PAGED = 1;
    private static final int ON_DEVICE = 3;

    private final IRanobeService ranobeService;
    private final java.util.function.Function<String, Image> coverLoader;
    private final YandexAuthService yandexService = YandexAuthService.getInstance();
    private final AtomicInteger loadToken = new AtomicInteger(0);
    private final PanelWorkers workers = new PanelWorkers(4);
    private volatile boolean disposed;
    private final Consumer<YandexAuthService.Account> authListener = account -> {
        if (!disposed) updateAuthButtonState(account);
    };
    private final LatestSwingRequest<List<RanobeItem>> searchRequests = new LatestSwingRequest<>();
    private final LatestSwingRequest<List<Entry>> offlineListRequest = new LatestSwingRequest<>();
    private final LatestSwingRequest<Entry> downloadRequest = new LatestSwingRequest<>();
    private final LatestSwingRequest<Optional<RanobeOfflineChapters.Selection>> offlineResume = new LatestSwingRequest<>();
    private final RanobeOfflineChapters offline;
    private final javax.swing.Timer offlinePositionSave = new javax.swing.Timer(650, event -> saveOfflinePosition());
    private final LatestRequest detailRequests = new LatestRequest();
    private final LatestSwingRequest<RanobeChapterContent> chapterRequest = new LatestSwingRequest<>();
    private final Consumer<Boolean> onToggleSidebar;
    private final ITtsService speech;
    private final IntSupplier speechRate;
    private long speechVersion;
    private boolean speaking;

    private final MotionCardPanel mainContainer = new MotionCardPanel("READER");

    private final Map<String, RanobeItem> favoriteRanobe = new LinkedHashMap<>();
    private final Map<String, RanobeItem> historyRanobe = new LinkedHashMap<>();
    private final Map<String, String> lastReadChapterMap = new LinkedHashMap<>();
    private final Map<String, String> readerPrefs = new LinkedHashMap<>();

    private int readingMode = MODE_SCROLL;
    private String fontFamily = "Georgia";
    private int fontSize = 19;
    private double lineHeight = 1.6;
    private int textBlockWidth = 840;
    private boolean justifyText = false;
    private ThemePalette readerTheme = ThemePalette.byId("AMOLED_DARK");
    private double dimmerOpacity = 0.0;
    private int autoScrollSpeed = 40;
    private boolean isZenActive = false;

    private final JTextField searchField = new JTextField();
    private final JButton searchButton = new JButton("🔍 Найти ранобэ");
    private final FavoriteUpdates updates = new FavoriteUpdates(false, language -> chapterChecks());
    private final JButton clearHistoryButton = new JButton("Очистить историю");
    private final JComboBox<String> categoryTabs = new JComboBox<>(new String[]{
            "🔥 Популярное сейчас", "⭐ Избранное ранобэ", "🕒 История чтения", "На устройстве"
    });
    private final SmoothScrollUtil.ResponsiveListPanel gridContainer = new SmoothScrollUtil.ResponsiveListPanel(new GridLayout(0, 2, 14, 14));
    private final JLabel statusLabel = new JLabel("Готово к поиску ранобэ и новелл");
    private final JButton authBtn = new JButton("🟡 Войти через Яндекс ID");

    private RanobeItem currentRanobe;
    private long resumeVersion;
    private final JLabel detailTitle = ModernUiFactory.plainTextLabel("");
    private final JLabel detailBadges = new JLabel();
    private final JTextArea detailDesc = new JTextArea();
    private final CoverLabel detailCover = new CoverLabel("");
    private final JButton favToggleBtn = new JButton("☆ В избранное ранобэ");
    private final DefaultListModel<RanobeChapter> chapterListModel = new DefaultListModel<>();
    private final JList<RanobeChapter> chapterJList = new JList<>(chapterListModel);
    private final JLabel chapterStatus = new JLabel(" ");
    private final JTextField chapterSearchField = new JTextField();
    private final JButton sortOrderBtn = new JButton("Порядок: 1 → N");
    private final RanobeChapterList chapters = new RanobeChapterList();
    private final JButton downloadButton = new JButton("Скачать текст главы");
    private final JLabel downloadStatus = ModernUiFactory.plainTextLabel(" ");
    private boolean downloading;
    private List<Entry> offlineChapters = List.of();
    private int offlineScroll;
    private boolean restoringScroll;
    private long scrollRestoreVersion;

    private RanobeChapter currentChapter;
    private RanobeChapterContent currentContent;
    private int currentChapterIndex = 0;
    private int currentPageIndex = 0;
    private List<String> currentPages = Collections.emptyList();

    private final JEditorPane textEditorPane = new JEditorPane();
    private final JScrollPane readerScrollPane;
    private final JLabel readerTitleLabel = new JLabel("Чтение");
    private final JButton btnModeScroll = new JButton("📜 Лента (Свиток)");
    private final JButton btnModePaged = new JButton("📖 Постранично");
    private final JButton prevPageBtn = new JButton("◀");
    private final JLabel pageCounterLabel = new JLabel("Стр. 1 / 1");
    private final JButton nextPageBtn = new JButton("▶");
    private final JButton autoScrollBtn = new JButton("▶ Автоскролл");
    private final JButton textSettingsBtn = new JButton("Настройки чтения");
    private final JButton speechBtn = new JButton("Озвучить текст");
    private final JButton zenBtn = new JButton("⛶ Дзен");
    private final JLabel progressPctLabel = new JLabel("0%");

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

    RanobePanel(Consumer<Boolean> onToggleSidebar, IRanobeService ranobeService, boolean initialSearch) {
        this(onToggleSidebar, ranobeService, initialSearch,
                new RanobeCoverLoader(MediaCacheService.getInstance())::load);
    }

    RanobePanel(Consumer<Boolean> onToggleSidebar, IRanobeService ranobeService, boolean initialSearch,
                ITtsService speech, IntSupplier speechRate) {
        this(onToggleSidebar, ranobeService, initialSearch,
                new RanobeCoverLoader(MediaCacheService.getInstance())::load,
                ChapterStore.forProfile("ranobe"), speech, speechRate);
    }

    RanobePanel(Consumer<Boolean> onToggleSidebar, IRanobeService ranobeService, boolean initialSearch,
                java.util.function.Function<String, Image> coverLoader) {
        this(onToggleSidebar, ranobeService, initialSearch, coverLoader, ChapterStore.forProfile("ranobe"));
    }

    RanobePanel(Consumer<Boolean> onToggleSidebar, IRanobeService ranobeService, boolean initialSearch,
                java.util.function.Function<String, Image> coverLoader, ChapterStore chapterStore) {
        this(onToggleSidebar, ranobeService, initialSearch, coverLoader, chapterStore,
                new TtsService(), new ReaderSettings()::getTtsRateWpm);
    }

    RanobePanel(Consumer<Boolean> onToggleSidebar, IRanobeService ranobeService, boolean initialSearch,
                java.util.function.Function<String, Image> coverLoader, ChapterStore chapterStore,
                ITtsService speech, IntSupplier speechRate) {
        this.onToggleSidebar = onToggleSidebar;
        this.ranobeService = Objects.requireNonNull(ranobeService);
        this.coverLoader = Objects.requireNonNull(coverLoader);
        this.speech = Objects.requireNonNull(speech);
        this.speechRate = Objects.requireNonNull(speechRate);
        offline = new RanobeOfflineChapters(chapterStore, ranobeService);
        offlinePositionSave.setRepeats(false);
        setLayout(new BorderLayout());
        setOpaque(false);
        mainContainer.setOpaque(false);

        var preferences = ranobeService.preferences();
        loadPreferences(preferences);
        preferenceWriter = new CatalogPreferenceWriter(preferences,
                error -> UiPersistenceErrors.show(this, "Не удалось сохранить настройки чтения ранобэ.", error));

        exploreView = buildExploreView();
        mainContainer.addCard("EXPLORE", exploreView);
        mainContainer.addCard("DETAILS", buildDetailsView());

        readerScrollPane = buildReaderScrollPane();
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
        stopSpeech();
        updates.cancel();
        saveOfflinePosition();
        cancelDownload();
        offlineResume.cancel();
        resumeVersion++;
        if (chapterRequest.cancel()) {
            loadToken.incrementAndGet();
            mainContainer.showCardImmediately(isReadingOffline() ? "EXPLORE" : "DETAILS");
        }
        mainContainer.cancelTransition();
    }

    public void disposeResources() {
        if (disposed) return;
        disposed = true;
        cancelViewTransition();
        yandexService.removeListener(authListener);
        searchRequests.cancel();
        offlineListRequest.cancel();
        detailRequests.invalidate();
        loadToken.incrementAndGet();
        workers.close();
        preferenceWriter.close();
        if (autoScroll != null) autoScroll.stop();
    }

    CompletableFuture<Void> flushPreferences() {
        saveOfflinePosition();
        return preferenceWriter.flush();
    }

    private void loadPreferences(CatalogPreferences preferences) {
        ranobeService.loadRanobeState(favoriteRanobe, historyRanobe, lastReadChapterMap, readerPrefs, RanobeItem::new);
        preferences.load(readerPrefs);
        readingMode = ReaderPreferenceValues.integer(readerPrefs, "readingMode", readingMode, MODE_SCROLL, MODE_PAGED);
        fontFamily = readerPrefs.getOrDefault("fontFamily", fontFamily);
        fontSize = ReaderPreferenceValues.integer(readerPrefs, "fontSize", fontSize, 12, 36);
        lineHeight = ReaderPreferenceValues.finiteDouble(readerPrefs, "lineHeight", lineHeight);
        textBlockWidth = ReaderPreferenceValues.integer(readerPrefs, "textBlockWidth", textBlockWidth, 500, 1600);
        justifyText = ReaderPreferenceValues.bool(readerPrefs, "justifyText", justifyText);
        String themeId = readerPrefs.getOrDefault("themePresetId", readerTheme.getId());
        readerTheme = ThemePalette.PRESETS.getOrDefault(switch (themeId) {
            case "NIGHT_AMOLED" -> "AMOLED_DARK";
            case "NORD" -> "NORD_TWILIGHT";
            case "SEPIA" -> "WARM_SEPIA";
            case "MINT" -> "FOREST_SAGE";
            default -> themeId;
        }, readerTheme);
        dimmerOpacity = ReaderPreferenceValues.integer(readerPrefs, "dimmerPercent", (int) (dimmerOpacity * 100), 0, 70) / 100.0;
        autoScrollSpeed = ReaderPreferenceValues.integer(readerPrefs, "autoScrollSpeed", autoScrollSpeed, 10, 180);
    }

    private void savePreferences() {
        preferenceWriter.submit(Map.of(
                "readingMode", String.valueOf(readingMode),
                "fontFamily", fontFamily,
                "fontSize", String.valueOf(fontSize),
                "lineHeight", String.valueOf(lineHeight),
                "textBlockWidth", String.valueOf(textBlockWidth),
                "justifyText", String.valueOf(justifyText),
                "themePresetId", readerTheme.getId(),
                "dimmerPercent", String.valueOf((int) Math.round(dimmerOpacity * 100)),
                "autoScrollSpeed", String.valueOf(autoScrollSpeed)));
    }

    private void saveListState() {
        try {
            persistListState();
        } catch (java.io.UncheckedIOException | SecurityException ex) {
            UiPersistenceErrors.show(this, "Не удалось сохранить настройки и прогресс ранобэ.", ex);
        }
    }

    private void persistListState() {
        ranobeService.saveRanobeState(favoriteRanobe, historyRanobe, lastReadChapterMap, readerPrefs);
    }

    private void clearHistory() {
        if (historyRanobe.isEmpty() || !CatalogListControls.confirmClear(this)) return;
        CatalogListControls.edit(this, historyRanobe, historyRanobe::clear, this::persistListState,
                this::onCategoryChanged);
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
        categoryTabs.addActionListener(e -> onCategoryChanged());
        clearHistoryButton.setVisible(false);
        clearHistoryButton.addActionListener(e -> clearHistory());

        searchField.setToolTipText("Поиск новелл и ранобэ по названию");
        searchField.getAccessibleContext().setAccessibleName("Поиск ранобэ и новелл");
        searchField.addActionListener(e -> startSearchFromField());
        searchButton.addActionListener(e -> startSearchFromField());

        JPanel filters = CatalogExploreView.filters(categoryTabs, null, clearHistoryButton, ON_DEVICE);
        return new CatalogExploreView("Ранобэ и новеллы",
                authBtn, filters, searchField, searchButton, updates, gridContainer, statusLabel);
    }

    private List<ChapterUpdates.Title> chapterChecks() {
        return favoriteRanobe.values().stream().map(item -> {
            ChapterProgress saved = ChapterProgress.read(item.id, lastReadChapterMap, readerPrefs);
            ChapterUpdates.Progress progress = saved == null ? null : saved.updatePosition();
            return new ChapterUpdates.Title(item.getDisplayTitle(), "RanobeLib",
                    () -> ChapterUpdates.ranobe(ranobeService.fetchChapters(item.id), progress));
        }).toList();
    }

    private void startSearchFromField() {
        if (categoryTabs.getSelectedIndex() == 0) performSearch(searchField.getText());
        else categoryTabs.setSelectedIndex(0);
    }

    private void onCategoryChanged() {
        searchRequests.cancel();
        offlineListRequest.cancel();
        offlineResume.cancel();
        int idx = categoryTabs.getSelectedIndex();
        searchField.setEnabled(idx != ON_DEVICE);
        searchButton.setEnabled(idx != ON_DEVICE);
        updates.showInFavorites(idx == 1, !favoriteRanobe.isEmpty());
        clearHistoryButton.setVisible(idx == 2 && !historyRanobe.isEmpty());
        if (idx == 0) {
            performSearch(searchField.getText());
        } else if (idx == 1) {
            renderRanobeItems(new ArrayList<>(favoriteRanobe.values()), "Избранное ранобэ (" + favoriteRanobe.size() + ")");
        } else if (idx == 2) {
            renderRanobeItems(new ArrayList<>(historyRanobe.values()), "История чтения (" + historyRanobe.size() + ")");
        } else if (idx == ON_DEVICE) {
            loadOfflineEntries(null);
        }
    }

    private void loadOfflineEntries(Entry remove) {
        gridContainer.removeAll();
        gridContainer.revalidate();
        gridContainer.repaint();
        statusLabel.setText(remove == null ? "Чтение списка скачанных глав…" : "Удаление скачанной главы…");
        offlineListRequest.start(() -> {
            if (remove != null) offline.remove(remove);
            return offline.list();
        }, this::renderOfflineEntries, error -> {
            LOG.log(java.util.logging.Level.WARNING, "Ошибка доступа к скачанным главам ранобэ", error);
            statusLabel.setText(remove == null ? "Не удалось прочитать список скачанных глав."
                    : "Не удалось удалить скачанную главу или обновить список.");
            if (remove != null) {
                offlineListRequest.start(offline::list, entries -> {
                    renderOfflineEntries(entries);
                    if (entries.stream().anyMatch(entry -> entry.key().equals(remove.key()))) {
                        statusLabel.setText("Не удалось удалить скачанную главу.");
                    }
                }, ignored -> {});
            }
        });
    }

    private void renderOfflineEntries(List<Entry> entries) {
        gridContainer.removeAll();
        for (Entry entry : entries) {
            gridContainer.add(new DownloadedChapterCard(entry, currentTheme,
                    () -> showOfflineChapter(entry, RanobeOfflineChapters.forTitle(entries, entry.key().titleId()),
                            historyRanobe.getOrDefault(entry.key().titleId(), RanobeOfflineChapters.title(entry))),
                    () -> loadOfflineEntries(entry)));
        }
        long bytes = entries.stream().mapToLong(Entry::bytes).sum();
        statusLabel.setText(entries.isEmpty() ? "Скачанных глав нет. Текст главы можно скачать из каталога."
                : "Скачано глав: " + entries.size() + " • " + DownloadedChapterCard.formatBytes(bytes) + " • Только текст");
        gridContainer.revalidate();
        gridContainer.repaint();
    }

    private void performSearch(String query) {
        if (disposed) return;
        searchStarted = true;
        statusLabel.setText("⏳ Поиск ранобэ и новелл в RanobeLib...");
        gridContainer.removeAll();
        gridContainer.revalidate();
        gridContainer.repaint();

        searchRequests.start(() -> List.copyOf(ranobeService.searchRanobe(query)),
                items -> renderRanobeItems(items, "Найдено тайтлов ранобэ: " + items.size()), error -> {
                    LOG.log(java.util.logging.Level.WARNING, "Ошибка поиска ранобэ", error);
                    statusLabel.setText("Не удалось выполнить поиск ранобэ. Проверьте соединение и повторите попытку.");
                });
    }

    private void renderRanobeItems(List<RanobeItem> items, String statusMsg) {
        gridContainer.removeAll();
        for (RanobeItem item : items) {
            gridContainer.add(createRanobeCard(item));
        }
        statusLabel.setText(statusMsg);
        gridContainer.revalidate();
        gridContainer.repaint();
    }

    private JPanel createRanobeCard(RanobeItem item) {
        int section = categoryTabs.getSelectedIndex();
        Map<String, RanobeItem> savedList = section == 1 ? favoriteRanobe : section == 2 ? historyRanobe : null;
        String removeLabel = section == 1 ? "Убрать из избранного" : "Убрать из истории";
        Runnable remove = savedList == null ? null : () -> CatalogListControls.edit(this, savedList,
                () -> savedList.remove(item.id), this::persistListState, this::onCategoryChanged);
        String lastRead = lastReadChapterMap.getOrDefault(item.id, "");
        String badge = "RanobeLib • " + item.rating + (lastRead.isEmpty() ? "" : " • Читаете: " + lastRead);
        return CatalogCard.create(item.getDisplayTitle(), badge, item.description, 130,
                "Открыть ранобэ 📜", currentTheme, cover -> {
                    if (item.coverUrl == null || item.coverUrl.isEmpty()) return;
                    workers.execute(() -> {
                        Image image = coverLoader.apply(item.coverUrl);
                        if (image == null) return;
                        ImageIcon icon = new ImageIcon(image.getScaledInstance(92, 132, Image.SCALE_SMOOTH));
                        SwingUtilities.invokeLater(() -> {
                            if (!disposed) cover.setCover(icon);
                        });
                    });
                }, () -> showRanobeDetails(item), removeLabel, remove);
    }

    private JPanel buildDetailsView() {
        JPanel panel = new JPanel(new BorderLayout(16, 16));
        panel.setOpaque(false);
        panel.setBorder(new EmptyBorder(18, 22, 18, 22));

        detailsToolbar = new JPanel(new BorderLayout());
        detailsToolbar.setOpaque(false);
        JButton backBtn = new JButton("← Назад в каталог ранобэ");
        backBtn.addActionListener(e -> returnFromDetails(categoryTabs.getSelectedIndex()));

        favToggleBtn.addActionListener(e -> {
            if (currentRanobe == null) return;
            if (favoriteRanobe.containsKey(currentRanobe.id)) {
                favoriteRanobe.remove(currentRanobe.id);
                favToggleBtn.setText("☆ В избранное ранобэ");
            } else {
                favoriteRanobe.put(currentRanobe.id, currentRanobe);
                favToggleBtn.setText("★ В избранном ранобэ");
            }
            saveListState();
        });

        detailsToolbar.add(backBtn, BorderLayout.WEST);
        detailsToolbar.add(favToggleBtn, BorderLayout.EAST);

        infoCard = new TitleDetailsCard(detailCover, detailTitle, detailBadges, detailDesc, currentTheme);

        infoCard.addCoverControl(Box.createVerticalStrut(10));
        sortOrderBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        sortOrderBtn.setMaximumSize(new Dimension(150, 28));
        sortOrderBtn.addActionListener(e -> toggleChapterSortOrder());
        infoCard.addCoverControl(sortOrderBtn);

        readerTitleLabel.putClientProperty("html.disable", Boolean.TRUE);
        JPanel filter = new JPanel(new BorderLayout(8, 0));
        filter.setOpaque(false);
        chapterSearchField.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        chapterSearchField.setToolTipText("Фильтр глав по номеру или названию");
        chapterSearchField.addActionListener(e -> filterChapters(chapterSearchField.getText()));
        JLabel filterLabel = new JLabel("Поиск главы:");
        filterLabel.setLabelFor(chapterSearchField);
        filter.add(filterLabel, BorderLayout.WEST);
        filter.add(chapterSearchField, BorderLayout.CENTER);
        updateDownloadControls(" ");
        downloadButton.addActionListener(e -> {
            if (downloading) cancelDownload();
            else downloadSelectedChapter();
        });
        chapterJList.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !downloading) updateDownloadControls(" ");
        });

        JPanel body = new JPanel(new BorderLayout(0, 12));
        body.setOpaque(false);
        body.add(infoCard, BorderLayout.NORTH);
        chapterBrowser = new TitleChapterBrowser(chapterJList, chapterStatus, filter, this::openChapterAtIndex,
                downloadButton, downloadStatus, () -> returnFromDetails(ON_DEVICE));
        body.add(chapterBrowser, BorderLayout.CENTER);

        panel.add(detailsToolbar, BorderLayout.NORTH);
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    private void returnFromDetails(int category) {
        detailRequests.invalidate();
        cancelDownload();
        loadToken.incrementAndGet();
        if (category != categoryTabs.getSelectedIndex()) categoryTabs.setSelectedIndex(category);
        else if (category == 0) openCatalog();
        else onCategoryChanged();
        mainContainer.showCard("EXPLORE", this::showSidebar);
    }

    List<ContinueReadingPanel.Entry> recentReading() {
        var recent = new ArrayList<>(historyRanobe.values());
        Collections.reverse(recent);
        return recent.stream().filter(item -> !lastReadChapterMap.getOrDefault(item.id, "").isBlank())
                .map(item -> new ContinueReadingPanel.Entry(item.id, item.rusTitle.isBlank() ? item.title : item.rusTitle,
                        lastReadChapterMap.get(item.id)))
                .toList();
    }

    boolean resumeReading(String id) {
        RanobeItem item = historyRanobe.get(id);
        ChapterProgress progress = ChapterProgress.read(id, lastReadChapterMap, readerPrefs);
        if (disposed || item == null || progress == null) return false;
        long version = ++resumeVersion;
        offlineResume.start(() -> offline.resume(id, progress), saved -> {
            if (version != resumeVersion) return;
            if (saved.isPresent()) {
                var selection = saved.get();
                categoryTabs.setSelectedIndex(ON_DEVICE);
                showOfflineChapter(selection.entry(), selection.chapters(), item);
            } else {
                showRanobeDetails(item, progress);
            }
        }, error -> {
            LOG.log(java.util.logging.Level.WARNING, "Ошибка поиска скачанной главы ранобэ", error);
            if (version == resumeVersion) showRanobeDetails(item, progress);
        });
        return true;
    }

    private void showOfflineChapter(Entry entry, List<Entry> entries, RanobeItem item) {
        if (disposed) return;
        saveOfflinePosition();
        stopAutoScroll();
        detailRequests.invalidate();
        currentContent = null;
        currentRanobe = item;
        offlineChapters = entries;
        chapters.setChapters(entries.stream().map(RanobeOfflineChapters::chapter).toList());
        filterChapters("");
        int index = chapters.visible().indexOf(RanobeOfflineChapters.chapter(entry));
        openChapterAtIndex(index);
    }

    private boolean isReadingOffline() {
        return !offlineChapters.isEmpty();
    }

    private void showRanobeDetails(RanobeItem item) {
        showRanobeDetails(item, null);
    }

    private void showRanobeDetails(RanobeItem item, ChapterProgress resume) {
        if (disposed) return;
        saveOfflinePosition();
        offlineChapters = List.of();
        offlineResume.cancel();
        updates.cancel();
        cancelDownload();
        long version = resumeVersion;
        final long request = detailRequests.next();
        chapterRequest.cancel();
        loadToken.incrementAndGet();
        currentContent = null;
        currentPages = Collections.emptyList();
        this.currentRanobe = item;
        if (resume == null && (historyRanobe.containsKey(item.id) || lastReadChapterMap.getOrDefault(item.id, "").isBlank())) {
            historyRanobe.put(item.id, item);
            saveListState();
        }

        detailTitle.setText(item.getDisplayTitle());
        detailBadges.setText("RanobeLib   |   Рейтинг: " + item.rating + "   |   Статус: " + item.status);
        detailDesc.setText(item.description);
        favToggleBtn.setText(favoriteRanobe.containsKey(item.id) ? "★ В избранном ранобэ" : "☆ В избранное ранобэ");

        detailCover.showPlaceholder("Загрузка...");
        chapterSearchField.setText("");
        chapters.clear();
        chapterListModel.clear();
        updateDownloadControls(" ");
        chapterStatus.setText("Загрузка глав...");
        mainContainer.showCard("DETAILS");

        workers.execute(() -> {
            ImageIcon icon = null;
            try {
                var image = coverLoader.apply(item.coverUrl);
                if (image != null) icon = new ImageIcon(image.getScaledInstance(145, 205, Image.SCALE_SMOOTH));
            } catch (RuntimeException ex) {
                LOG.log(java.util.logging.Level.WARNING, "Не удалось загрузить обложку", ex);
            }
            ImageIcon loadedIcon = icon;
            SwingUtilities.invokeLater(() -> {
                if (!detailRequests.isCurrent(request)) return;
                if (loadedIcon == null) detailCover.showPlaceholder("Обложка недоступна");
                else detailCover.setCover(loadedIcon);
            });
        });

        workers.submit(() -> detailRequests.isCurrent(request),
                () -> List.<RanobeChapter>copyOf(ranobeService.fetchChapters(item.id)), loaded -> {
                    chapters.setChapters(loaded);
                    filterChapters("");
                    chapterStatus.setText(loaded.isEmpty() ? "Главы не найдены" : " ");
                    if (resume != null && version == resumeVersion) {
                        int target = chapters.savedChapterIndex(resume);
                        if (target < 0) {
                            chapterStatus.setText("Сохранённую главу не удалось определить. Выберите главу из списка.");
                        } else {
                            openChapterAtIndex(target);
                        }
                    }
                }, error -> showChapterListError("ранобэ", error));

        workers.submit(() -> detailRequests.isCurrent(request), () -> ranobeService.fetchRanobeDetails(item), full -> {
            if (full != null && item.id.equals(full.id)) {
                currentRanobe = full;
                detailDesc.setText(full.description + (full.genres.isEmpty() ? "" : "\n\nЖанры: " + full.getGenresString())
                        + (full.authors.isEmpty() ? "" : "\nАвтор: " + full.getAuthorsString()));
                detailDesc.setCaretPosition(0);
            }
        }, error -> LOG.log(java.util.logging.Level.WARNING, "Не удалось загрузить описание ранобэ", error));
    }

    private void downloadSelectedChapter() {
        RanobeChapter chapter = chapterJList.getSelectedValue();
        RanobeItem title = currentRanobe;
        if (disposed || chapter == null || !chapter.availableOffline || title == null || isReadingOffline()) return;
        downloading = true;
        updateDownloadControls("Скачивание текста главы…");
        downloadRequest.start(() -> offline.download(title, chapter), entry -> {
            downloading = false;
            updateDownloadControls("Текст главы скачан • " + DownloadedChapterCard.formatBytes(entry.bytes()));
        }, error -> {
            downloading = false;
            LOG.log(java.util.logging.Level.WARNING, "Ошибка скачивания главы ранобэ", error);
            updateDownloadControls("Не удалось скачать текст главы. Возможно, он ограничен источником.");
        });
    }

    private void updateDownloadControls(String feedback) {
        RanobeChapter selected = chapterJList.getSelectedValue();
        boolean restricted = selected != null && !selected.availableOffline;
        String hint = restricted && !downloading ? "Источник не разрешает скачивать выбранную главу." : null;
        downloadButton.setText(downloading ? "Отменить скачивание" : "Скачать текст главы");
        downloadButton.setEnabled(!disposed && (downloading || selected != null && !restricted && !isReadingOffline()));
        downloadButton.setToolTipText(hint);
        downloadStatus.setText(hint != null && feedback.isBlank() ? hint : feedback);
    }

    private void cancelDownload() {
        if (!downloadRequest.cancel()) return;
        downloading = false;
        updateDownloadControls("Скачивание отменено.");
    }

    private void toggleChapterSortOrder() {
        chapters.toggleOrder();
        sortOrderBtn.setText(chapters.isAscending() ? "Порядок: 1 → N" : "Порядок: N → 1");
        chapterListModel.clear();
        for (RanobeChapter ch : chapters.visible()) {
            chapterListModel.addElement(ch);
        }
        if (!chapters.visible().isEmpty()) chapterJList.setSelectedIndex(0);
    }

    private void filterChapters(String q) {
        chapters.filter(q);
        chapterListModel.clear();
        for (RanobeChapter ch : chapters.visible()) {
            chapterListModel.addElement(ch);
        }
        if (!chapters.visible().isEmpty()) {

            ChapterProgress saved = currentRanobe == null ? null
                    : ChapterProgress.read(currentRanobe.id, lastReadChapterMap, readerPrefs);
            int selectIdx = Math.max(0, chapters.savedChapterIndex(saved));
            chapterJList.setSelectedIndex(selectIdx);
            chapterJList.ensureIndexIsVisible(selectIdx);
        }
    }

    private JScrollPane buildReaderScrollPane() {
        textEditorPane.setEditable(false);
        textEditorPane.setEditorKit(new ReaderHtmlKit());
        textEditorPane.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        if (textEditorPane.getCaret() instanceof DefaultCaret) {
            ((DefaultCaret) textEditorPane.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        }
        textEditorPane.setFocusable(false);

        JScrollPane sp = SmoothScrollUtil.enhanceAndReturn(new JScrollPane(textEditorPane));
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.getVerticalScrollBar().setUnitIncrement(48);

        sp.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
            private int lastW = -1;
            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                int newW = sp.getViewport().getWidth();

                if (lastW != -1 && Math.abs(newW - lastW) > 30) {
                    lastW = newW;
                    if (currentContent != null) {
                        renderChapterText();
                    }
                } else if (lastW == -1 && newW > 0) {
                    lastW = newW;
                }
            }
        });

        sp.getVerticalScrollBar().addAdjustmentListener(e -> {
            if (readingMode == MODE_SCROLL) {
                int extent = sp.getViewport().getHeight();
                int max = sp.getVerticalScrollBar().getMaximum() - extent;
                if (max > 0) {
                    int pct = Math.min(100, Math.max(0, (int) Math.round((double) e.getValue() * 100 / max)));
                    progressPctLabel.setText(pct + "%");
                    if (isReadingOffline() && currentContent != null && !restoringScroll) {
                        offlineScroll = (int) Math.round((double) e.getValue() * RanobeOfflinePosition.SCROLL_SCALE / max);
                        offlinePositionSave.restart();
                    }
                }
            }
        });

        return sp;
    }

    private JPanel buildReaderView() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(readerTheme.getBackground());

        readerToolbar = new JPanel(new BorderLayout(0, 7));
        readerToolbar.setBorder(new EmptyBorder(10, 0, 8, 0));
        JPanel controls = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 4));
        controls.setOpaque(false);
        controls.setBorder(new EmptyBorder(0, 8, 0, 8));

        JButton backBtn = new JButton("← К главам");
        backBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        backBtn.addActionListener(e -> {
            stopAutoScroll();
            stopSpeech();
            chapterRequest.cancel();
            loadToken.incrementAndGet();
            saveOfflinePosition();
            if (isReadingOffline()) {
                currentContent = null;
                onCategoryChanged();
                mainContainer.showCard("EXPLORE", this::showSidebar);
            } else {
                mainContainer.showCard("DETAILS", this::showSidebar);
            }
        });

        textSettingsBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        textSettingsBtn.setToolTipText("Настройки шрифта, размера, полей и темы чтения");
        textSettingsBtn.addActionListener(e -> showTextSettingsDialog());
        speechBtn.setEnabled(false);
        speechBtn.setToolTipText("Озвучить выделение или текст главы");
        speechBtn.addActionListener(e -> toggleSpeech());

        zenBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        zenBtn.setToolTipText("Дзен-режим: скрыть боковую панель приложения для чтения (F11)");
        zenBtn.addActionListener(e -> toggleZenMode());

        controls.add(backBtn);
        controls.add(textSettingsBtn);
        controls.add(speechBtn);
        controls.add(zenBtn);

        readerTitleLabel.setFont(ModernUiFactory.uiFont(Font.BOLD, 13));
        readerTitleLabel.setHorizontalAlignment(SwingConstants.LEADING);
        readerTitleLabel.setBorder(new EmptyBorder(0, 14, 0, 14));


        btnModeScroll.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        btnModePaged.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        btnModeScroll.addActionListener(e -> setReadingMode(MODE_SCROLL));
        btnModePaged.addActionListener(e -> setReadingMode(MODE_PAGED));
        updateModeButtonsVisual();

        prevPageBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        nextPageBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        prevPageBtn.getAccessibleContext().setAccessibleName("Предыдущая страница");
        nextPageBtn.getAccessibleContext().setAccessibleName("Следующая страница");
        pageCounterLabel.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        prevPageBtn.addActionListener(e -> navigatePage(-1));
        nextPageBtn.addActionListener(e -> navigatePage(1));

        autoScrollBtn.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));
        autoScrollBtn.addActionListener(e -> toggleAutoScroll());

        controls.add(btnModeScroll);
        controls.add(btnModePaged);
        controls.add(Box.createHorizontalStrut(6));
        controls.add(prevPageBtn);
        controls.add(pageCounterLabel);
        controls.add(nextPageBtn);
        controls.add(autoScrollBtn);

        readerToolbar.add(readerTitleLabel, BorderLayout.NORTH);
        readerToolbar.add(controls, BorderLayout.CENTER);

        panel.add(readerToolbar, BorderLayout.NORTH);
        panel.add(readerScrollPane, BorderLayout.CENTER);

        readerFooter = new JPanel(new BorderLayout());
        readerFooter.setBorder(new EmptyBorder(6, 16, 6, 16));

        JPanel chNav = new JPanel(new FlowLayout(FlowLayout.CENTER, 14, 0));
        chNav.setOpaque(false);
        JButton prevChBtn = new JButton("⏮ Предыдущая глава");
        JButton nextChBtn = new JButton("Следующая глава ⏭");
        prevChBtn.addActionListener(e -> navigateChapter(-1));
        nextChBtn.addActionListener(e -> navigateChapter(1));
        chNav.add(prevChBtn);
        chNav.add(nextChBtn);

        progressPctLabel.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));

        readerFooter.add(progressPctLabel, BorderLayout.WEST);
        readerFooter.add(chNav, BorderLayout.CENTER);

        panel.add(readerFooter, BorderLayout.SOUTH);

        panel.setFocusable(true);
        panel.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                int code = e.getKeyCode();
                if (code == KeyEvent.VK_RIGHT || code == KeyEvent.VK_D) {
                    if (readingMode == MODE_PAGED) navigatePage(1);
                    else scrollByScreen(1);
                } else if (code == KeyEvent.VK_LEFT || code == KeyEvent.VK_A) {
                    if (readingMode == MODE_PAGED) navigatePage(-1);
                    else scrollByScreen(-1);
                } else if (code == KeyEvent.VK_SPACE) {
                    if (readingMode == MODE_PAGED) navigatePage(1);
                    else scrollByScreen(1);
                } else if (code == KeyEvent.VK_DOWN || code == KeyEvent.VK_S) {
                    if (readingMode == MODE_PAGED) navigatePage(1);
                    else scrollBySmoothDelta(160);
                } else if (code == KeyEvent.VK_UP || code == KeyEvent.VK_W) {
                    if (readingMode == MODE_PAGED) navigatePage(-1);
                    else scrollBySmoothDelta(-160);
                } else if (code == KeyEvent.VK_PAGE_DOWN) {
                    if (readingMode == MODE_PAGED) navigatePage(1);
                    else scrollByScreen(1);
                } else if (code == KeyEvent.VK_PAGE_UP) {
                    if (readingMode == MODE_PAGED) navigatePage(-1);
                    else scrollByScreen(-1);
                } else if (code == KeyEvent.VK_F11) {
                    toggleZenMode();
                } else if (code == KeyEvent.VK_T) {
                    showTextSettingsDialog();
                }
            }
        });

        return panel;
    }

    private void updateModeButtonsVisual() {
        boolean isScroll = (readingMode == MODE_SCROLL);
        CatalogToolbar.styleMode(btnModeScroll, isScroll, currentTheme);
        CatalogToolbar.styleMode(btnModePaged, !isScroll, currentTheme);

        prevPageBtn.setVisible(!isScroll);
        pageCounterLabel.setVisible(!isScroll);
        nextPageBtn.setVisible(!isScroll);
        autoScrollBtn.setVisible(isScroll);
    }

    private void setReadingMode(int mode) {
        this.readingMode = mode;
        savePreferences();
        updateModeButtonsVisual();
        if (mode != MODE_SCROLL) stopAutoScroll();
        renderChapterText();
        saveOfflinePosition();
    }

    private void toggleZenMode() {
        isZenActive = !isZenActive;
        zenBtn.setText(isZenActive ? "◨ Меню" : "⛶ Дзен");
        if (onToggleSidebar != null) {
            onToggleSidebar.accept(!isZenActive);
        }
    }

    private void scrollByScreen(int dir) {
        int delta = (int) (readerScrollPane.getViewport().getHeight() * 0.75) * dir;
        SmoothScrollUtil.smoothScrollBy(readerScrollPane, delta);
    }

    private void scrollBySmoothDelta(int delta) {
        SmoothScrollUtil.smoothScrollBy(readerScrollPane, delta);
    }

    private void toggleAutoScroll() {
        if (autoScroll != null && autoScroll.isRunning()) {
            stopAutoScroll();
        } else {
            startAutoScroll();
        }
    }

    private void startAutoScroll() {
        if (readingMode != MODE_SCROLL) return;
        stopAutoScroll();
        autoScrollBtn.setText("⏸ Пауза");
        CatalogToolbar.styleMode(autoScrollBtn, true, currentTheme);
        if (autoScroll == null) {
            autoScroll = new AutoScrollController(readerScrollPane, () -> autoScrollSpeed, 16,
                    true, position -> SmoothScrollUtil.syncTarget(readerScrollPane, position), () -> {
                        stopAutoScroll();
                        navigateChapter(1);
                    });
        }
        autoScroll.start();
    }

    void stopAutoScroll() {
        if (autoScroll != null) autoScroll.stop();
        autoScrollBtn.setText("▶ Автоскролл");
        CatalogToolbar.styleMode(autoScrollBtn, false, currentTheme);
    }

    private void showChapterListError(String titleType, Throwable error) {
        LOG.log(java.util.logging.Level.WARNING, "Ошибка загрузки списка глав", error);
        chapterStatus.setText("Не удалось загрузить главы. Попробуйте открыть " + titleType + " снова.");
    }

    private void openChapterAtIndex(int idx) {
        if (idx < 0 || idx >= chapters.visible().size()) return;
        stopSpeech();
        speechBtn.setEnabled(false);
        saveOfflinePosition();
        currentChapterIndex = idx;
        currentContent = null;
        currentPages = Collections.emptyList();
        currentPageIndex = 0;
        loadToken.incrementAndGet();
        chapterJList.setSelectedIndex(idx);
        chapterJList.ensureIndexIsVisible(idx);

        stopAutoScroll();
        currentChapter = chapters.visible().get(idx);
        final RanobeChapter requestedChapter = currentChapter;
        final RanobeItem requestedTitle = currentRanobe;
        final String requestedTitleId = requestedTitle == null ? null : requestedTitle.id;
        final boolean local = isReadingOffline();
        final Entry saved = offlineChapters.stream().filter(entry -> entry.key().chapterId().equals(requestedChapter.id))
                .findFirst().orElse(null);

        readerTitleLabel.setText(currentChapter.toString() + " — загрузка...");
        showChapterStatus("<h2>Загрузка главы "
                + com.luminaread.util.HtmlSanitizer.escapeHtml(requestedChapter.number) + "…</h2>");
        mainContainer.showCard("READER");

        chapterRequest.start(() -> {
            if (local) {
                if (saved == null) throw new java.io.IOException("Глава отсутствует на устройстве");
                return offline.read(saved);
            }
            var loaded = ranobeService.fetchChapterContent(requestedChapter, requestedTitleId);
            if (loaded == null) throw new IllegalStateException("Пустой ответ источника");
            return loaded;
        }, loaded -> {
            currentContent = loaded;
            speechBtn.setEnabled(!loaded.plainTextContent.isBlank() || !loaded.rawHtmlContent.isBlank());
            if (requestedTitleId != null) {
                historyRanobe.remove(requestedTitleId);
                historyRanobe.put(requestedTitleId, requestedTitle);
                if (local) {
                    var position = RanobeOfflinePosition.read(readerPrefs, requestedTitleId, requestedChapter.id, readingMode);
                    currentPageIndex = position.page();
                    offlineScroll = position.scroll();
                    restoringScroll = true;
                }
                ChapterProgress.remember(requestedTitleId, requestedChapter.id, requestedChapter.volume, requestedChapter.number,
                        lastReadChapterMap, readerPrefs);
                saveListState();
            }
            readerTitleLabel.setText(requestedChapter + (local ? " — на устройстве" : ""));
            renderChapterText();
        }, error -> {
            LOG.log(java.util.logging.Level.WARNING, "Ошибка загрузки главы ранобэ", error);
            readerTitleLabel.setText(requestedChapter.toString());
            showChapterStatus(local ? "<h2>Не удалось открыть скачанную главу</h2>"
                    : "<h2>Не удалось загрузить главу</h2><p>Возможно, глава платная или доступна только на сайте.</p>");
        });
    }

    private void navigateChapter(int dir) {
        if (chapters.visible().isEmpty()) return;
        int nextCh = currentChapterIndex + dir;
        if (nextCh >= 0 && nextCh < chapters.visible().size()) {
            openChapterAtIndex(nextCh);
        }
    }

    private void navigatePage(int dir) {
        if (currentPages == null || currentPages.isEmpty()) return;
        int nextP = currentPageIndex + dir;
        if (nextP >= 0 && nextP < currentPages.size()) {
            currentPageIndex = nextP;
            displayPage();
            if (isReadingOffline()) offlinePositionSave.restart();
        } else if (nextP >= currentPages.size()) {

            navigateChapter(1);
        } else if (nextP < 0) {

            navigateChapter(-1);
        }
    }

    private void resetScrollPosition() {
        int token = loadToken.get();
        long version = ++scrollRestoreVersion;
        boolean restore = isReadingOffline() && currentContent != null && readingMode == MODE_SCROLL;
        SmoothScrollUtil.resetScroll(readerScrollPane, restore ? offlineScrollOffset() : 0);
        SwingUtilities.invokeLater(() -> {
            if (!disposed && token == loadToken.get() && version == scrollRestoreVersion) {
                SmoothScrollUtil.resetScroll(readerScrollPane, restore ? offlineScrollOffset() : 0);
                restoringScroll = false;
            }
        });
    }

    private int offlineScrollOffset() {
        JScrollBar scrollbar = readerScrollPane.getVerticalScrollBar();
        return (int) Math.round((double) offlineScroll * (scrollbar.getMaximum() - scrollbar.getVisibleAmount())
                / RanobeOfflinePosition.SCROLL_SCALE);
    }

    private void saveOfflinePosition() {
        offlinePositionSave.stop();
        if (isReadingOffline() && currentContent != null && currentRanobe != null && currentChapter != null
                && new RanobeOfflinePosition(readingMode, currentPageIndex, offlineScroll)
                        .remember(readerPrefs, currentRanobe.id, currentChapter.id)) {
            saveListState();
        }
    }

    private void renderChapterText() {
        if (currentContent == null) return;
        restoringScroll = isReadingOffline() && readingMode == MODE_SCROLL;

        Color bg = readerTheme.getBackground();
        readerScrollPane.getViewport().setBackground(bg);
        textEditorPane.setBackground(bg);

        if (readingMode == MODE_PAGED) {

            int vpH = (readerScrollPane != null && readerScrollPane.getViewport().getHeight() > 0)
                    ? readerScrollPane.getViewport().getHeight() : 800;
            int vpW = (readerScrollPane != null && readerScrollPane.getViewport().getWidth() > 0)
                    ? readerScrollPane.getViewport().getWidth() : 900;
            int effW = Math.min(vpW, textBlockWidth);

            double lineH = fontSize * lineHeight * 1.33;
            int linesFit = Math.max(8, (int) Math.floor((vpH - 70) / lineH));
            int charsPerLine = Math.max(30, (int) Math.floor(effW / (fontSize * 0.62)));
            int charsPerPage = Math.max(500, Math.min(2600, linesFit * charsPerLine));

            Chapter fakeChapter = new Chapter(0, currentContent.title, currentContent.rawHtmlContent, currentContent.plainTextContent);
            currentPages = PaginationEngine.paginateChapter(fakeChapter, charsPerPage, false);
            currentPageIndex = Math.max(0, Math.min(currentPages.size() - 1, currentPageIndex));
            displayPage();
        } else {

            currentPages = Collections.singletonList(currentContent.rawHtmlContent);
            currentPageIndex = 0;
            displayScroll();
        }
    }

    private void displayPage() {
        if (currentPages.isEmpty()) return;
        String htmlPage = currentPages.get(currentPageIndex);
        setEditorHtmlContent(htmlPage);
        pageCounterLabel.setText("Стр. " + (currentPageIndex + 1) + " / " + currentPages.size());
        progressPctLabel.setText(Math.round(((double) (currentPageIndex + 1) * 100 / currentPages.size())) + "%");
        resetScrollPosition();
    }

    private void displayScroll() {
        if (currentContent == null) return;
        setEditorHtmlContent(currentContent.rawHtmlContent);
        pageCounterLabel.setText("Лента");
        progressPctLabel.setText("0%");
        resetScrollPosition();
    }

    private void setEditorHtmlContent(String bodyInnerHtml) {
        RanobeReaderRenderer.render(textEditorPane, readerScrollPane, bodyInnerHtml,
                readerTheme.getBackground(), readerTheme.getTextPrimary(), readerTheme.getAccentText(),
                fontFamily, fontSize, lineHeight, textBlockWidth, justifyText);
    }

    private void toggleSpeech() {
        if (speaking) {
            stopSpeech();
            return;
        }
        if (currentContent == null) return;
        String text = textEditorPane.getSelectedText();
        if (text == null || text.isBlank()) {
            text = currentContent.plainTextContent;
            if (text.isBlank()) text = HtmlSanitizer.htmlToPlainText(currentContent.rawHtmlContent);
        }
        if (text.isBlank()) {
            JOptionPane.showMessageDialog(this, "В этой главе нет текста для озвучивания.");
            return;
        }
        long version = ++speechVersion;
        setSpeaking(true);
        speech.speakText(text, speechRate.getAsInt(), 0, () -> SwingUtilities.invokeLater(() -> {
            if (speechVersion == version) setSpeaking(false);
        }));
    }

    private void stopSpeech() {
        if (!speaking) return;
        speechVersion++;
        setSpeaking(false);
        speech.stop();
    }

    private void setSpeaking(boolean active) {
        speaking = active;
        speechBtn.setText(active ? "Остановить озвучку" : "Озвучить текст");
    }

    private void showChapterStatus(String body) {
        Color text = readerTheme.getTextPrimary();
        RanobeReaderRenderer.render(textEditorPane, readerScrollPane, body, readerTheme.getBackground(), text, text,
                ModernUiFactory.uiFont(Font.PLAIN, 14).getFamily(), 14, 1.4, textBlockWidth, false);
        resetScrollPosition();
    }

    private void showTextSettingsDialog() {
        Window parent = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = new JDialog(parent instanceof Frame ? (Frame) parent : null,
                "Настройки текста ранобэ", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setLayout(new BorderLayout());
        dialog.setResizable(false);
        var state = new RanobeSettingsView.State(readingMode, fontSize, fontFamily, textBlockWidth, autoScrollSpeed,
                readerTheme);
        var actions = new RanobeSettingsView.Actions(this::setReadingMode,
                value -> { fontSize = value; renderChapterText(); savePreferences(); },
                value -> { fontFamily = value; renderChapterText(); savePreferences(); },
                value -> { textBlockWidth = value; renderChapterText(); savePreferences(); },
                value -> { readerTheme = value; renderChapterText(); savePreferences(); },
                value -> { autoScrollSpeed = value; savePreferences(); });
        dialog.add(RanobeSettingsView.create(state, actions, dialog::dispose, currentTheme));
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    public void showAuthDialog() {
        AuthDialog.show(this, currentTheme);
    }

    public void applyTheme(ThemePalette theme) {
        if (theme == null) return;
        this.currentTheme = theme;
        exploreView.applyTheme(theme);
        for (Component component : gridContainer.getComponents()) {
            if (component instanceof DownloadedChapterCard card) card.applyTheme(theme);
        }
        infoCard.applyTheme(theme);
        chapterBrowser.applyTheme(theme);
        CatalogToolbar.apply(detailsToolbar, theme);
        CatalogToolbar.apply(readerToolbar, theme);
        CatalogToolbar.apply(readerFooter, theme);
        ModernUiFactory.styleScrollPane(readerScrollPane, theme);
        updateAuthButtonState(yandexService.account());
        ModernUiFactory.stylePrimaryButton(textSettingsBtn, theme);
        updateModeButtonsVisual();
        CatalogToolbar.styleMode(autoScrollBtn, autoScroll != null && autoScroll.isRunning(), theme);
        revalidate();
        repaint();
    }
}
