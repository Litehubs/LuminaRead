package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.model.BookContent;
import com.luminaread.model.Bookmark;
import com.luminaread.model.Chapter;
import com.luminaread.model.Highlight;
import com.luminaread.model.PdfNoteAnchor;
import com.luminaread.model.ReaderSettings;
import com.luminaread.service.BookFileMissingException;
import com.luminaread.service.DictionaryService;
import com.luminaread.service.IDictionaryService;
import com.luminaread.service.ITtsService;
import com.luminaread.service.LibraryStorageService;
import com.luminaread.service.TtsService;
import com.luminaread.util.HtmlSanitizer;
import com.luminaread.util.WrapLayout;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.DefaultHighlighter;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.event.MouseWheelEvent;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

public class ReaderPanel extends JPanel {
    private static final DateTimeFormatter CLOCK_FMT = DateTimeFormatter.ofPattern("HH:mm");
    private static final String SPEAK_TEXT = "Озвучить текст";

    private final LibraryStorageService storageService;
    private final ITtsService ttsService;
    private final ReaderDictionaryLookup dictionaryLookup;
    private final Runnable onBack;
    private final ConsumerThemeCallback onThemeChangedGlobal;

    public interface ConsumerThemeCallback {
        void onThemeChanged(ThemePalette newPalette);
    }

    private Book currentBook;
    private BookContent currentContent;
    private final ReaderBookLoader bookLoader;
    private final BookFileRecovery fileRecovery;
    private List<String> currentChapterPages = Collections.emptyList();
    private ReaderTextSearch.Layout chapterLayout;
    private static final int SCROLL_TO_END = -1;
    private Integer pendingScrollOffset;
    private boolean disposed;
    private final Timer restoreScrollTimer;
    private ReaderAnchors anchors;
    private long navigationVersion;
    private final LatestSwingRequest<ReaderAnchors> anchorIndex = new LatestSwingRequest<>();
    private final List<Object> quoteMarkers = new java.util.ArrayList<>();
    private int pendingTextOffset = -1;
    private String pendingLink;
    private String legacyBookmark;
    private final LatestSwingRequest<ReaderLinks.Target> links = new LatestSwingRequest<>();
    private final Timer saveScrollTimer;
    private boolean closing;
    private int currentChapterIndex = 0;
    private int currentPageIndex = 0;
    private final LatestSwingRequest<ReaderTextSearch.Match> searchRequest = new LatestSwingRequest<>();
    private ReaderTextSearch.Match searchMatch;
    private Object searchHighlight;
    private String readerNotice;

    private boolean zenDistractionFree;
    private Component focusBeforeZen;
    private long speechVersion;
    private static final long WHEEL_CHAPTER_COOLDOWN_NANOS = 250_000_000L;
    private static final long AUTO_SCROLL_SHORT_PAGE_NANOS = 1_500_000_000L;
    private long lastWheelChapterChange;
    private int lastWheelChapterDirection;
    private boolean autoScrollActive = false;
    private double autoScrollSubPixel = 0.0;
    private long pageShownAt;
    private final Timer autoScrollTimer;
    private final Timer readingTimeTrackerTimer;
    private int dragStartY = -1;
    private double dragStartDimmer = 0.0;

    private final JPanel topControlContainer;
    private final JPanel primaryBar;
    private final JPanel secondaryBar;
    private final JPanel zenBar;
    private final JButton exitZenBtn;
    private final PdfViewer pdfViewer;
    private final JPanel readerPages = new JPanel(new CardLayout());
    private final List<JComponent> textControls = new java.util.ArrayList<>();
    private final JButton tocBtn;
    private final JButton backBtn;
    private final JButton pdfModeBtn;
    private final JButton typographyBtn;
    private boolean pdfView;
    private boolean pdfSuspended;
    private boolean textTocVisible = true;
    private final JSplitPane mainSplitPane;
    private final DefaultListModel<Chapter> tocListModel;
    private final JList<Chapter> tocList;
    private final JScrollPane tocScrollPane;

    private final JEditorPane bookEditorPane;
    private final JScrollPane editorScrollPane;
    private JPanel readerCanvasWrapper;
    private final MotionSurface pageSurface = new MotionSurface();

    private final JButton prevBtn;
    private final JButton nextBtn;
    private final JButton autoScrollBtn;
    private final JButton ttsBtn;
    private final ReaderSearchBar searchBar;
    private final JSlider brightnessSlider;
    private final JCheckBox eyeCareCheckbox;

    private final JPanel bottomStatusBar;
    private final JLabel statusLeftLabel;
    private final JLabel statusRightLabel;

    private ThemePalette currentTheme;

    public ReaderPanel(LibraryStorageService storageService,
                       TtsService ttsService,
                       DictionaryService dictionaryService,
                       Runnable onBack,
                       ConsumerThemeCallback onThemeChangedGlobal) {
        this(storageService, (ITtsService) ttsService, (IDictionaryService) dictionaryService, onBack, onThemeChangedGlobal);
    }

    public ReaderPanel(LibraryStorageService storageService,
                       ITtsService ttsService,
                       IDictionaryService dictionaryService,
                       Runnable onBack,
                       ConsumerThemeCallback onThemeChangedGlobal) {
        this.storageService = storageService;
        this.ttsService = ttsService;
        this.dictionaryLookup = new ReaderDictionaryLookup(dictionaryService);
        this.onBack = onBack;
        this.onThemeChangedGlobal = onThemeChangedGlobal;
        this.bookLoader = new ReaderBookLoader(storageService::loadBookContent);
        this.fileRecovery = new BookFileRecovery(storageService);
        this.pdfViewer = new PdfViewer(this::selectPdfPage, storageService.pdfOcrCache());
        this.currentTheme = ThemePalette.byId(storageService.getSettings().getThemeId());

        setLayout(new BorderLayout(0, 0));

        topControlContainer = new JPanel(new BorderLayout());
        primaryBar = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 6));
        secondaryBar = new JPanel(new WrapLayout(FlowLayout.LEFT, 10, 4));

        backBtn = ModernUiFactory.createFlatButton("< Полка", currentTheme);
        backBtn.addActionListener(e -> this.onBack.run());

        tocBtn = ModernUiFactory.createFlatButton("Оглавление", currentTheme);
        tocBtn.addActionListener(e -> {
            if (pdfView) pdfViewer.toggleThumbnails();
            else toggleTocSidebar();
        });

        pdfModeBtn = ModernUiFactory.createFlatButton("Страницы PDF", currentTheme);
        pdfModeBtn.setVisible(false);
        pdfModeBtn.addActionListener(e -> togglePdfView());

        prevBtn = ModernUiFactory.createFlatButton("< Пред.", currentTheme);
        prevBtn.addActionListener(e -> navigateBackward());

        nextBtn = ModernUiFactory.createFlatButton("След. >", currentTheme);
        nextBtn.addActionListener(e -> navigateForward());

        typographyBtn = ModernUiFactory.createPrimaryButton("Настройки чтения", currentTheme);
        typographyBtn.addActionListener(e -> openTypographyAndThemeDialog());

        autoScrollBtn = ModernUiFactory.createFlatButton("Автопрокрутка", currentTheme);
        autoScrollBtn.addActionListener(e -> toggleAutoScroll());

        ttsBtn = ModernUiFactory.createFlatButton(SPEAK_TEXT, currentTheme);
        ttsBtn.setToolTipText("Озвучить выделение или текст текущей страницы");
        ttsBtn.setEnabled(false);
        ttsBtn.addActionListener(e -> toggleTtsDialogOrStop());

        JButton addBookmarkBtn = ModernUiFactory.createFlatButton("+ Закладка", currentTheme);
        addBookmarkBtn.addActionListener(e -> createBookmarkAtCurrentPosition());

        JButton addQuoteBtn = ModernUiFactory.createFlatButton("+ Цитата", currentTheme);
        addQuoteBtn.addActionListener(e -> createHighlightFromSelection());

        JButton dictBtn = ModernUiFactory.createFlatButton("Словарь", currentTheme);
        dictBtn.addActionListener(e -> translateSelectedText());

        JButton zenBtn = ModernUiFactory.createFlatButton("Дзен (F11)", currentTheme);
        zenBtn.getAccessibleContext().setAccessibleName("Включить дзен-режим");
        zenBtn.addActionListener(e -> toggleZenMode());

        primaryBar.add(backBtn);
        primaryBar.add(typographyBtn);
        primaryBar.add(ttsBtn);
        primaryBar.add(zenBtn);
        primaryBar.add(tocBtn);
        primaryBar.add(prevBtn);
        primaryBar.add(nextBtn);
        primaryBar.add(pdfModeBtn);
        primaryBar.add(autoScrollBtn);
        primaryBar.add(addBookmarkBtn);
        primaryBar.add(addQuoteBtn);
        primaryBar.add(dictBtn);

        JButton fontMinusBtn = ModernUiFactory.createFlatButton("A-", currentTheme);
        fontMinusBtn.getAccessibleContext().setAccessibleName("Уменьшить шрифт книги");
        fontMinusBtn.addActionListener(e -> adjustFontSize(-2));

        JButton fontPlusBtn = ModernUiFactory.createFlatButton("A+", currentTheme);
        fontPlusBtn.getAccessibleContext().setAccessibleName("Увеличить шрифт книги");
        fontPlusBtn.addActionListener(e -> adjustFontSize(+2));

        searchBar = new ReaderSearchBar(currentTheme, this::searchInBook, this::clearSearch);

        ReaderSettings settings = storageService.getSettings();
        int initialBrightness = (int) Math.round((1.0 - settings.getDimmerOpacity()) * 100);
        brightnessSlider = new JSlider(30, 100, Math.max(30, Math.min(100, initialBrightness)));
        brightnessSlider.setPreferredSize(new Dimension(110, 22));
        brightnessSlider.setOpaque(false);
        brightnessSlider.getAccessibleContext().setAccessibleName("Яркость страницы");
        brightnessSlider.setToolTipText("Яркость страницы (можно менять вертикальным движением мыши по левому краю книги)");
        brightnessSlider.addChangeListener(e -> {
            double dimmer = (100 - brightnessSlider.getValue()) / 100.0;
            storageService.getSettings().setDimmerOpacity(dimmer);
            if (readerCanvasWrapper != null) {
                readerCanvasWrapper.repaint();
            }
        });

        eyeCareCheckbox = new JCheckBox("Защита глаз", settings.isWarmEyeCareFilter());
        eyeCareCheckbox.addActionListener(e -> {
            storageService.getSettings().setWarmEyeCareFilter(eyeCareCheckbox.isSelected());
            UiPersistenceErrors.defer(this, storageService, "Не удалось сохранить настройку чтения.", storageService::saveState);
            if (readerCanvasWrapper != null) {
                readerCanvasWrapper.repaint();
            }
        });

        JLabel fontLabel = new JLabel("Шрифт:");
        JLabel brightnessLabel = new JLabel("Яркость:");
        brightnessLabel.setLabelFor(brightnessSlider);
        textControls.addAll(List.of(autoScrollBtn, dictBtn, fontLabel, fontMinusBtn, fontPlusBtn, searchBar));
        secondaryBar.add(fontLabel);
        secondaryBar.add(fontMinusBtn);
        secondaryBar.add(fontPlusBtn);
        secondaryBar.add(searchBar);
        secondaryBar.add(brightnessLabel);
        secondaryBar.add(brightnessSlider);
        secondaryBar.add(eyeCareCheckbox);

        topControlContainer.add(primaryBar, BorderLayout.NORTH);
        topControlContainer.add(secondaryBar, BorderLayout.SOUTH);
        zenBar = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 4));
        exitZenBtn = ModernUiFactory.createFlatButton("Выйти из дзена", currentTheme);
        exitZenBtn.setToolTipText("Выйти из дзен-режима (Esc или F11)");
        exitZenBtn.addActionListener(e -> toggleZenMode());
        zenBar.add(exitZenBtn);
        zenBar.setVisible(false);
        JPanel readerHeader = new JPanel(new BorderLayout());
        readerHeader.setOpaque(false);
        readerHeader.add(topControlContainer, BorderLayout.NORTH);
        readerHeader.add(zenBar, BorderLayout.SOUTH);
        add(readerHeader, BorderLayout.NORTH);

        tocListModel = new DefaultListModel<>();
        tocList = new JList<>(tocListModel);
        tocList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        tocList.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        tocList.getAccessibleContext().setAccessibleName("Оглавление книги");
        tocList.setCellRenderer(new ThemedListCellRenderer());
        tocList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && tocList.getSelectedIndex() >= 0) {
                int selectedIdx = tocList.getSelectedIndex();
                if (selectedIdx != currentChapterIndex) {
                    goToChapterAndPage(selectedIdx, 0);
                }
            }
        });
        tocScrollPane = SmoothScrollUtil.enhanceAndReturn(new JScrollPane(tocList));
        tocScrollPane.setPreferredSize(new Dimension(250, 400));

        bookEditorPane = new JEditorPane() {
            @Override
            protected boolean processKeyBinding(KeyStroke stroke, KeyEvent event, int condition, boolean pressed) {
                if (pressed && condition == WHEN_FOCUSED) {
                    Object binding = getInputMap(condition).get(stroke);
                    if (binding instanceof String action && (action.startsWith("caret-") || action.startsWith("selection-"))) {
                        cancelScrollRestore();
                    }
                }
                return super.processKeyBinding(stroke, event, condition, pressed);
            }

            @Override
            protected void paintComponent(Graphics g) {
                if (g instanceof Graphics2D g2) {
                    ModernUiFactory.enableHighQualityRendering(g2);
                }
                super.paintComponent(g);
            }
        };
        bookEditorPane.setEditable(false);
        bookEditorPane.setFocusable(true);
        bookEditorPane.setEditorKit(new ReaderHtmlKit());
        bookEditorPane.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        if (bookEditorPane.getCaret() instanceof DefaultCaret) {
            ((DefaultCaret) bookEditorPane.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        }

        setupReaderMouseZonesAndGestures();
        bookEditorPane.addHyperlinkListener(event -> {
            if (event.getEventType() == javax.swing.event.HyperlinkEvent.EventType.ACTIVATED) {
                followLink(event.getDescription());
            }
        });

        editorScrollPane = SmoothScrollUtil.enhanceAndReturn(new JScrollPane(bookEditorPane) {
            @Override protected void processMouseWheelEvent(MouseWheelEvent event) {
                if (!event.isShiftDown() && event.getPreciseWheelRotation() != 0) cancelScrollRestore();
                super.processMouseWheelEvent(event);
            }
        });
        FocusCue.follow(bookEditorPane, editorScrollPane);
        SmoothScrollUtil.onWheelBoundary(editorScrollPane, this::scrollToAdjacentChapter);

        editorScrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        editorScrollPane.getVerticalScrollBar().setUnitIncrement(42);
        restoreScrollTimer = new Timer(400, e -> restoreScrollPosition(true));
        restoreScrollTimer.setRepeats(false);
        saveScrollTimer = new Timer(700, e -> saveReadingProgress());
        saveScrollTimer.setRepeats(false);
        editorScrollPane.getVerticalScrollBar().addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) {
                cancelScrollRestore();
                recordScrollPosition(true);
            }
        });
        editorScrollPane.getVerticalScrollBar().addAdjustmentListener(e -> {
            if (e.getValueIsAdjusting()) cancelScrollRestore();
            if (pendingScrollOffset != null) {
                if (editorScrollPane.getViewport().getHeight() > 0 && !restoreScrollTimer.isRunning()) {
                    restoreScrollTimer.start();
                }
            } else {
                recordScrollPosition(true);
            }
            updateStatusBar();
        });

        editorScrollPane.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
            private int width;

            @Override public void componentResized(java.awt.event.ComponentEvent event) {
                int previous = width;
                width = editorScrollPane.getViewport().getWidth();
                if (previous == 0 || previous == width || currentBook == null || anchors == null
                        || pendingScrollOffset != null || !isShowing() || closing) return;
                var target = anchors.locate(currentBook.getTextOffset());
                if (target == null || target.page() != currentPageIndex) return;
                pendingTextOffset = target.offset();
                pendingScrollOffset = currentBook.getScrollOffset();
                restoreScrollTimer.restart();
            }
        });

        readerCanvasWrapper = new JPanel(new BorderLayout()) {
            @Override
            public void paint(Graphics g) {
                super.paint(g);
                ReaderSettings s = storageService.getSettings();
                if (s.isWarmEyeCareFilter() || s.getDimmerOpacity() > 0.01) {
                    var viewport = editorScrollPane.getViewport();
                    Rectangle page = pdfView ? pdfViewer.pageViewportBounds(this)
                            : SwingUtilities.convertRectangle(viewport.getParent(), viewport.getBounds(), this);
                    Graphics2D g2 = (Graphics2D) g.create();
                    if (s.isWarmEyeCareFilter()) {
                        g2.setColor(new Color(255, 190, 95, 34));
                        g2.fill(page);
                    }
                    if (s.getDimmerOpacity() > 0.01) {
                        int alpha = (int) Math.round(Math.min(0.75, s.getDimmerOpacity()) * 255);
                        g2.setColor(new Color(0, 0, 0, alpha));
                        g2.fill(page);
                    }
                    g2.dispose();
                }
            }
        };
        pageSurface.setLayout(new BorderLayout());
        readerPages.add(editorScrollPane, "text");
        readerPages.add(pdfViewer, "pdf");
        pageSurface.add(readerPages, BorderLayout.CENTER);
        readerCanvasWrapper.add(pageSurface, BorderLayout.CENTER);

        mainSplitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, tocScrollPane, readerCanvasWrapper);
        mainSplitPane.setDividerLocation(250);
        mainSplitPane.setBorder(BorderFactory.createEmptyBorder());
        add(mainSplitPane, BorderLayout.CENTER);

        bottomStatusBar = new JPanel(new BorderLayout(12, 0));
        bottomStatusBar.setBorder(BorderFactory.createEmptyBorder(6, 18, 6, 18));

        statusLeftLabel = ModernUiFactory.plainTextLabel("Книга не открыта");
        statusLeftLabel.setFont(ModernUiFactory.uiFont(Font.PLAIN, 12));

        statusRightLabel = new JLabel("0%");
        statusRightLabel.setFont(ModernUiFactory.uiFont(Font.BOLD, 12));

        bottomStatusBar.add(statusLeftLabel, BorderLayout.WEST);
        bottomStatusBar.add(statusRightLabel, BorderLayout.EAST);
        add(bottomStatusBar, BorderLayout.SOUTH);

        autoScrollTimer = new Timer(16, e -> performAutoScrollStep());

        readingTimeTrackerTimer = new Timer(5000, e -> {
            if (currentBook != null && currentContent != null && isShowing()) {
                currentBook.addReadingSeconds(5);
                if (!saveScrollTimer.isRunning()) saveReadingProgress();
            }
        });
        readingTimeTrackerTimer.start();

        setupKeyboardShortcuts();
        applyTheme(currentTheme);
    }

    private void setupReaderMouseZonesAndGestures() {
        bookEditorPane.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (e.getX() <= 45) {
                    dragStartY = e.getY();
                    dragStartDimmer = storageService.getSettings().getDimmerOpacity();
                } else {
                    dragStartY = -1;
                }
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e) || bookEditorPane.getCursor().getType() == java.awt.Cursor.HAND_CURSOR) return;
                String sel = bookEditorPane.getSelectedText();
                if (sel != null && !sel.isBlank()) return;
                if (!storageService.getSettings().isTapZonesEnabled()) return;

                int w = editorScrollPane.getViewport().getWidth();
                int h = editorScrollPane.getViewport().getHeight();
                if (w <= 0 || h <= 0) {
                    w = bookEditorPane.getWidth();
                    h = bookEditorPane.getHeight();
                }
                if (w <= 0 || h <= 0) return;

                double rx = (double) e.getX() / w;
                double ry = (double) e.getY() / h;

                if (rx < 0.25) {
                    navigateBackward();
                } else if (rx > 0.75) {
                    navigateForward();
                } else if (ry > 0.35 && ry < 0.65) {
                    toggleZenMode();
                }
            }
        });

        bookEditorPane.addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseDragged(MouseEvent e) {
                if (dragStartY >= 0 && e.getX() <= 75) {
                    int deltaY = e.getY() - dragStartY;
                    double newDimmer = Math.max(0.0, Math.min(0.70, dragStartDimmer + (deltaY / 400.0)));
                    storageService.getSettings().setDimmerOpacity(newDimmer);
                    int sliderVal = (int) Math.round((1.0 - newDimmer) * 100);
                    brightnessSlider.setValue(Math.max(30, Math.min(100, sliderVal)));
                    if (readerCanvasWrapper != null) {
                        readerCanvasWrapper.repaint();
                    }
                }
            }
        });
    }

    private void setupKeyboardShortcuts() {
        var im = getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        var am = getActionMap();

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), "nextPage");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), "nextPage");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_DOWN, 0), "nextPage");
        am.put("nextPage", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                if (!typingInField()) navigateForward();
            }
        });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0), "prevPage");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_UP, 0), "prevPage");
        am.put("prevPage", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                if (!typingInField()) navigateBackward();
            }
        });

        for (int keyCode : new int[]{KeyEvent.VK_RIGHT, KeyEvent.VK_SPACE, KeyEvent.VK_PAGE_DOWN,
                KeyEvent.VK_LEFT, KeyEvent.VK_PAGE_UP}) {
            KeyStroke stroke = KeyStroke.getKeyStroke(keyCode, 0);
            Object action = im.get(stroke);
            bookEditorPane.getInputMap().put(stroke, action);
            bookEditorPane.getActionMap().put(action, am.get(action));
        }

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.META_DOWN_MASK), "findInBook");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.CTRL_DOWN_MASK), "findInBook");
        am.put("findInBook", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                if (zenDistractionFree) toggleZenMode();
                if (pdfView) {
                    pdfViewer.focusFind();
                } else {
                    searchBar.focusField();
                }
            }
        });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0), "zenToggle");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "exitZen");
        am.put("zenToggle", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                toggleZenMode();
            }
        });
        am.put("exitZen", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                if (zenDistractionFree) toggleZenMode();
            }
        });
    }

    public void openBook(Book book) {
        openBook(book, null);
    }

    void setBackLabel(String destination) {
        backBtn.setText("< " + destination);
        backBtn.getAccessibleContext().setAccessibleName("Назад: " + destination);
    }

    private static boolean typingInField() {
        return java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() instanceof JTextField;
    }

    void openBook(Book book, ReadingPosition requestedPosition) {
        if (book == null || disposed) return;
        stopActiveFeatures();
        restoreScrollTimer.stop();
        pendingScrollOffset = null;
        pendingTextOffset = -1;
        pendingLink = null;
        legacyBookmark = null;
        anchors = null;
        currentBook = book;
        lastWheelChapterDirection = 0;
        currentContent = null;
        setPdfView(false);
        chapterLayout = null;
        currentChapterPages = Collections.emptyList();
        tocListModel.clear();
        showReaderNotice("<p>Загружаю книгу…</p>");
        statusLeftLabel.setText("Загружаю: " + book.getTitle());
        statusRightLabel.setText("Подождите");

        bookLoader.open(book, content -> {
            currentContent = content;
            storageService.markOpened(book);
            for (Chapter chapter : currentContent.getChapters()) tocListModel.addElement(chapter);
            ReadingPosition position = requestedPosition != null ? requestedPosition : savedTextPosition(book);
            boolean hasPages = content.getPdfPageCount() > 0;
            if (hasPages && (position.pdfPage() >= 0 || !content.hasPdfText()
                    || requestedPosition == null && book.isPdfPageView())) {
                int page = position.pdfPage();
                if (page < 0 && requestedPosition == null) page = book.getPdfPage();
                if (page < 0) page = position.chapterIndex(); // Scan positions from older versions.
                openPdfPage(page, position.pdfAnchor());
            } else {
                if (hasPages) book.setPdfPageView(false);
                legacyBookmark = position.textOffset() < 0 ? position.bookmarkId() : null;
                goToPosition(position, null);
            }
            pdfModeBtn.setVisible(hasPages && content.hasPdfText());
            resetSpeechButton();
        }, ex -> {
            currentContent = null;
            if (ex instanceof BookFileMissingException) {
                showUnavailableBook("Файл книги не найден");
                fileRecovery.choose(this, book, () -> statusRightLabel.setText("Проверяю файл…"),
                        () -> openBook(book, requestedPosition),
                        error -> showBookError("Не удалось восстановить путь к книге", error));
            } else {
                showBookError("Не удалось открыть книгу", ex);
            }
        });
    }

    private void openPdfPage(int page) {
        openPdfPage(page, null);
    }

    private void openPdfPage(int page, PdfNoteAnchor note) {
        int count = currentContent.getPdfPageCount();
        int selected = Math.max(0, Math.min(page, count - 1));
        restoreScrollTimer.stop();
        pendingScrollOffset = null;
        pendingTextOffset = -1;
        pendingLink = null;
        setPdfView(true);
        pdfViewer.open(Path.of(currentBook.getFilePath()), count, selected);
        showPdfNotes(note);
        savePdfPage(selected);
        if (isShowing()) pdfViewer.focusPage();
    }

    private void setPdfView(boolean visible) {
        pdfView = visible;
        updateTocVisibility();
        if (!visible) {
            pdfViewer.close();
            pdfSuspended = false;
        }
        textControls.forEach(control -> control.setVisible(!visible));
        pdfModeBtn.setText(visible ? "Текст PDF" : "Страницы PDF");
        pdfModeBtn.setVisible(currentContent != null && currentContent.hasPdfText());
        tocBtn.setText(visible ? "Миниатюры" : "Оглавление");
        ((CardLayout) readerPages.getLayout()).show(readerPages, visible ? "pdf" : "text");
        mainSplitPane.revalidate();
        resetSpeechButton();
    }

    private void togglePdfView() {
        if (currentContent == null || currentContent.getPdfPageCount() == 0 || !currentContent.hasPdfText()) return;
        if (!pdfView) {
            stopActiveFeatures();
            int previousPage = currentBook.getPdfPage();
            int page = previousPage >= 0 && currentContent.getPdfTextChapter(previousPage) == currentChapterIndex
                    ? previousPage : currentContent.getPdfTextPage(currentChapterIndex);
            openPdfPage(page);
            return;
        }
        int chapter = currentContent.getPdfTextChapter(currentBook.getPdfPage());
        ReadingPosition position = chapter >= 0 && chapter != currentBook.getCurrentChapterIndex()
                ? new ReadingPosition(chapter, 0, 0) : savedTextPosition(currentBook);
        stopSpeech();
        setPdfView(false);
        currentBook.setPdfPageView(false);
        anchors = null;
        legacyBookmark = null;
        goToPosition(position, null);
        if (chapterLayout.mode() == ReaderSettings.ReadingMode.SCROLL && pendingScrollOffset != null) {
            // The scroll range is unknown until layout, but the mode and destination are known.
            currentBook.setCurrentChapterIndex(currentChapterIndex);
            currentBook.setCurrentPageInChapter(currentPageIndex);
            storageService.saveProgress(currentBook);
        }
        focusText();
    }

    private static ReadingPosition savedTextPosition(Book book) {
        return new ReadingPosition(book.getCurrentChapterIndex(), book.getCurrentPageInChapter(),
                book.getScrollOffset(), book.getTextOffset(), null);
    }

    private void selectPdfPage(int page) {
        if (closing || !pdfView || currentBook == null || currentContent == null) return;
        int direction = Integer.compare(page, currentBook.getPdfPage());
        if (direction == 0) return;
        if (pdfViewer.cancelSpeechText()) resetSpeechButton();
        if (pdfViewer.isContinuous()) {
            pageSurface.cancelTransition();
            pdfViewer.showPage(page);
        } else {
            pageSurface.change(MotionSurface.Effect.PAGE, direction, () -> pdfViewer.showPage(page));
        }
        savePdfPage(page);
    }

    private void savePdfPage(int page) {
        currentBook.setPdfPage(page);
        currentBook.setPdfPageView(true);
        currentBook.setProgressPercent((page + 1.0) * 100 / currentContent.getPdfPageCount());
        storageService.saveProgress(currentBook);
        updateStatusBar();
    }

    private void resumePdfViewer() {
        if (!pdfView || !pdfSuspended) return;
        pdfSuspended = false;
        pdfViewer.open(Path.of(currentBook.getFilePath()), currentContent.getPdfPageCount(), currentBook.getPdfPage());
        showPdfNotes(null);
    }

    private void showPdfNotes(PdfNoteAnchor target) {
        pdfViewer.showNotes(storageService.getHighlights(currentBook.getId()), target);
    }

    private void showUnavailableBook(String message) {
        statusLeftLabel.setText(message);
        statusRightLabel.setText("");
        showReaderNotice("<p>" + HtmlSanitizer.escapeHtml(message) + "</p>"
                + "<p>Откройте книгу снова, чтобы повторить попытку.</p>");
    }

    private void showReaderNotice(String message) {
        readerNotice = message;
        bookEditorPane.setEditorKit(new ReaderHtmlKit());
        bookEditorPane.setText("<html><body style='text-align:center; color:"
                + ThemePalette.toHex(currentTheme.getTextPrimary()) + "; background-color:"
                + ThemePalette.toHex(currentTheme.getCardBackground()) + "'>" + message + "</body></html>");
    }

    private void showBookError(String message, Throwable error) {
        showUnavailableBook(message);
        var details = ModernUiFactory.dialogText(error.getMessage() == null ? message : error.getMessage(),
                3, 44, currentTheme);
        JOptionPane.showMessageDialog(this, details, message, JOptionPane.ERROR_MESSAGE);
    }

    public void goToChapterAndPage(int chapterIdx, int pageIdx) {
        goToChapterAndPage(chapterIdx, pageIdx, 0);
    }

    private void goToChapterAndPage(int chapterIdx, int pageIdx, int scrollOffset) {
        legacyBookmark = null;
        goToPosition(new ReadingPosition(chapterIdx, pageIdx, scrollOffset), null);
    }

    private void goToPosition(ReadingPosition position, String link) {
        if (pdfView || currentContent == null || currentContent.getChapters().isEmpty()) return;
        if (anchors != null && pendingScrollOffset == null) saveReadingProgress();
        int totalChapters = currentContent.getChapters().size();
        this.currentChapterIndex = Math.max(0, Math.min(totalChapters - 1, position.chapterIndex()));

        Chapter chapter = currentContent.getChapters().get(currentChapterIndex);
        chapterLayout = ReaderTextSearch.Layout.from(storageService.getSettings());
        List<String> pages = chapterLayout.pages(chapter);
        if (anchors == null || pages != currentChapterPages) anchors = new ReaderAnchors(pages);
        currentChapterPages = pages;
        ReaderAnchors.Target target = anchors.locate(position.textOffset());
        currentPageIndex = target == null ? Math.max(0, Math.min(pages.size() - 1, position.pageIndex())) : target.page();

        if (tocList.getSelectedIndex() != currentChapterIndex) {
            tocList.setSelectedIndex(currentChapterIndex);
        }

        showPageAt(position.scrollOffset(), target == null ? -1 : target.offset(), link, position.textOffset());
        if (!anchors.isReady()) {
            var document = bookEditorPane.getDocument();
            long version = navigationVersion;
            anchorIndex.start(() -> new ReaderAnchors(pages).index(), indexed -> {
                if (currentChapterPages != pages || closing || disposed) return;
                anchors = indexed;
                var exact = indexed.locate(position.textOffset());
                if (exact != null && document == bookEditorPane.getDocument()
                        && version == navigationVersion && position.textOffset() == currentBook.getTextOffset()) {
                    currentPageIndex = exact.page();
                    showPageAt(position.scrollOffset(), exact.offset(), link, position.textOffset());
                } else {
                    paintSavedQuotes();
                    saveReadingProgress();
                }
            }, error -> java.util.logging.Logger.getLogger(ReaderPanel.class.getName()).log(
                    java.util.logging.Level.FINE, "Не удалось построить индекс главы", error));
        } else {
            anchorIndex.cancel();
        }
    }

    private void followLink(String href) {
        if (currentContent == null || href == null || !href.startsWith("#")) return;
        var content = currentContent;
        var layout = chapterLayout;
        int chapter = currentChapterIndex;
        int page = currentPageIndex;
        links.start(() -> ReaderLinks.find(content.getChapters(), chapter, layout, href), target -> {
            if (target == null || currentContent != content || chapterLayout != layout
                    || currentChapterIndex != chapter || currentPageIndex != page) return;
            legacyBookmark = null;
            goToPosition(new ReadingPosition(target.chapter(), target.page(), 0), target.id());
        }, error -> java.util.logging.Logger.getLogger(ReaderPanel.class.getName()).log(java.util.logging.Level.FINE, "Не удалось открыть ссылку в книге", error));
    }

    private boolean scrollToAdjacentChapter(int direction) {
        if (currentContent == null || storageService.getSettings().getReadingMode() != ReaderSettings.ReadingMode.SCROLL) {
            return false;
        }

        int adjacentChapter = currentChapterIndex + direction;
        if (adjacentChapter < 0 || adjacentChapter >= currentContent.getChapters().size()) {
            return false;
        }

        long now = System.nanoTime();
        if (direction == lastWheelChapterDirection && now - lastWheelChapterChange < WHEEL_CHAPTER_COOLDOWN_NANOS) {
            return true;
        }
        lastWheelChapterChange = now;
        lastWheelChapterDirection = direction;
        goToChapterAndPage(adjacentChapter, 0, direction < 0 ? SCROLL_TO_END : 0);
        return true;
    }

    private void showPageAt(int scrollOffset) {
        legacyBookmark = null;
        showPageAt(scrollOffset, -1, null, -1);
    }

    private void showPageAt(int scrollOffset, int textOffsetOnPage, String link, int chapterOffset) {
        pageSurface.cancelTransition();
        clearSearch();
        currentBook.setScrollOffset(Math.max(0, scrollOffset));
        currentBook.setTextOffset(chapterOffset);
        pendingTextOffset = textOffsetOnPage;
        pendingLink = link;
        renderCurrentViewport(scrollOffset);
        saveReadingProgress();
    }

    private void renderCurrentViewport() {
        if (currentBook != null) restoreVisiblePosition();
    }

    private void renderCurrentViewport(int scrollOffset) {
        if (disposed || currentContent == null || currentContent.getChapters().isEmpty()) return;
        readerNotice = null;
        restoreScrollTimer.stop();
        pendingScrollOffset = scrollOffset;
        ReaderSettings settings = storageService.getSettings();

        HTMLEditorKit kit = new ReaderHtmlKit();
        StyleSheet styleSheet = kit.getStyleSheet();

        String bgHex = ThemePalette.toHex(currentTheme.getCardBackground());
        String fgHex = ThemePalette.toHex(currentTheme.getTextPrimary());
        String secHex = ThemePalette.toHex(currentTheme.getTextSecondary());
        String accHex = ThemePalette.toHex(currentTheme.getAccentText());

        styleSheet.addRule("body { "
                + "background-color: " + bgHex + "; "
                + "color: " + fgHex + "; "
                + "font-family: '" + settings.getFontFamily() + "', Georgia, serif; "
                + "font-size: " + settings.getFontSize() + "pt; "
                + "line-height: " + settings.getLineHeight() + "; "
                + "text-align: " + settings.getTextAlignment().getCssValue() + "; "
                + "margin-top: " + settings.getVerticalMarginPx() + "px; "
                + "margin-bottom: " + settings.getVerticalMarginPx() + "px; "
                + "margin-left: " + settings.getHorizontalMarginPx() + "px; "
                + "margin-right: " + settings.getHorizontalMarginPx() + "px; "
                + "}");
        styleSheet.addRule("p { margin-top: 0px; margin-bottom: " + settings.getParagraphSpacingPx()
                + "px; text-indent: 22px; text-align: " + settings.getTextAlignment().getCssValue() + "; }");
        styleSheet.addRule("h1, h2, h3, h4, h5, h6 { color: " + accHex + "; text-align: left; margin-top: 18px; margin-bottom: 12px; }");
        styleSheet.addRule("a { color: " + accHex + "; text-decoration: underline; }");
        styleSheet.addRule("blockquote { color: " + secHex + "; margin-left: 28px; margin-right: 20px; font-style: italic; text-align: left; }");
        styleSheet.addRule("code { font-family: monospace; background-color: " + ThemePalette.toHex(currentTheme.getSurface()) + "; }");
        styleSheet.addRule("img { max-width: 100%; height: auto; }");

        removeSearchHighlight();
        bookEditorPane.setEditorKit(kit);
        bookEditorPane.setBackground(currentTheme.getCardBackground());

        String htmlFragment = currentChapterPages.isEmpty() ? "<p></p>" : currentChapterPages.get(currentPageIndex);
        htmlFragment = injectSavedHighlights(ReaderHtmlKit.preparePage(htmlFragment));

        int viewportWidth = editorScrollPane.getViewport().getWidth();
        if (viewportWidth > 0) {
            int imgWidth = Math.max(260, viewportWidth - 70);
            htmlFragment = htmlFragment.replaceAll("(?i)(<img[^>]*?)\\s+width\\s*=\\s*(['\"])[^'\"]*\\2", "$1");
            htmlFragment = htmlFragment.replace("<img ", "<img width='" + imgWidth + "' ");
        }

        clearQuoteMarkers();
        bookEditorPane.setText(ReaderHtmlKit.pageHtml(htmlFragment));
        paintSavedQuotes();
        showSearchHighlight(false);
        pageShownAt = System.nanoTime();
        var document = bookEditorPane.getDocument();
        bookEditorPane.setCaretPosition(0);
        SwingUtilities.invokeLater(() -> {
            if (bookEditorPane.getDocument() == document) restoreScrollPosition(false);
        });
        updateStatusBar();
    }

    private void restoreScrollPosition(boolean layoutSettled) {
        if (pdfView || closing || pendingScrollOffset == null) return;
        JScrollBar bar = editorScrollPane.getVerticalScrollBar();
        if (bar.getVisibleAmount() <= 0 || editorScrollPane.getViewport().getHeight() <= 0) return;

        int bottom = Math.max(0, bar.getMaximum() - bar.getVisibleAmount());
        int requested = pendingScrollOffset;
        var destination = targetBounds();
        if (destination != null && (!layoutSettled && destination.getY() > bar.getMaximum())) {
            if (!restoreScrollTimer.isRunning()) restoreScrollTimer.start();
            return;
        }
        if (destination != null) {
            // The saved viewport may start in the whitespace just before the anchored line.
            int gap = pendingLink == null ? storageService.getSettings().getParagraphSpacingPx() : 0;
            double slack = gap + (pendingLink == null ? destination.getHeight() : 0);
            if (requested < destination.getY() - slack || requested >= destination.getMaxY() + slack) {
                requested = (int) Math.floor(destination.getY());
            }
        }
        boolean waitForLayout = requested == SCROLL_TO_END ? bottom == 0 : requested > bottom;
        if (!layoutSettled && waitForLayout) {
            if (!restoreScrollTimer.isRunning()) restoreScrollTimer.start();
            return;
        }

        SmoothScrollUtil.resetScroll(editorScrollPane, requested == SCROLL_TO_END ? bottom : Math.min(bottom, requested));
        restoreScrollTimer.stop();
        pendingScrollOffset = null;
        pendingTextOffset = -1;
        pendingLink = null;
        recordScrollPosition(false);
        int anchor = captureTextOffset();
        if (anchor >= 0 && legacyBookmark != null) {
            String id = legacyBookmark;
            legacyBookmark = null;
            UiPersistenceErrors.defer(this, storageService, "Не удалось обновить позицию закладки.",
                    () -> storageService.migrateBookmark(id, anchor));
        }
        // The scroll range is now known, even when restoring offset zero did not move the bar.
        saveScrollTimer.restart();
    }

    private java.awt.geom.Rectangle2D targetBounds() {
        try {
            var doc = (javax.swing.text.html.HTMLDocument) bookEditorPane.getDocument();
            int offset = -1;
            if (pendingLink != null) {
                var element = doc.getElement(pendingLink);
                if (element != null) offset = element.getStartOffset();
            } else if (pendingTextOffset >= 0) {
                offset = ReaderAnchors.modelOffset(doc, pendingTextOffset);
            }
            return offset >= 0 ? bookEditorPane.modelToView2D(offset) : null;
        } catch (javax.swing.text.BadLocationException ex) {
            return null;
        }
    }

    private int captureTextOffset() {
        if (anchors == null) return -1;
        var viewport = editorScrollPane.getViewport();
        int offset = bookEditorPane.viewToModel2D(new java.awt.Point(
                viewport.getViewPosition().x + bookEditorPane.getInsets().left,
                viewport.getViewPosition().y + 1));
        return anchors.capture(currentPageIndex, bookEditorPane.getDocument(), offset);
    }

    private void cancelScrollRestore() {
        advanceNavigation();
        if (pendingScrollOffset == null) return;
        restoreScrollTimer.stop();
        pendingScrollOffset = null;
        pendingTextOffset = -1;
        pendingLink = null;
        legacyBookmark = null;
    }

    private void advanceNavigation() {
        navigationVersion++;
        if (currentBook != null && anchors != null && !anchors.isReady()) {
            currentBook.setTextOffset(-1);
        }
    }

    private void recordScrollPosition(boolean changedByUser) {
        if (pdfView || disposed || closing || currentBook == null || currentContent == null) return;
        JScrollBar bar = editorScrollPane.getVerticalScrollBar();
        if (bar.getVisibleAmount() <= 0 || editorScrollPane.getViewport().getHeight() <= 0) return;
        int offset = bar.getValue();
        if (currentBook.getScrollOffset() != offset) {
            if (changedByUser) advanceNavigation();
            currentBook.setScrollOffset(offset);
            saveScrollTimer.restart();
        }
    }

    private String injectSavedHighlights(String html) {
        List<Highlight> highlights = currentBook != null ? storageService.getHighlights(currentBook.getId()) : List.of();
        return ReaderMarkupDecorator.decorate(html, highlights, currentChapterIndex);
    }

    private void clearQuoteMarkers() {
        quoteMarkers.forEach(bookEditorPane.getHighlighter()::removeHighlight);
        quoteMarkers.clear();
    }

    private void paintSavedQuotes() {
        clearQuoteMarkers();
        if (anchors == null || currentBook == null) return;
        var doc = bookEditorPane.getDocument();
        var quotes = storageService.getHighlights(currentBook.getId()).stream()
                .filter(quote -> quote.hasTextRange() && quote.getChapterIndex() == currentChapterIndex).toList();
        if (quotes.isEmpty()) return;
        try {
            String text = doc.getText(0, doc.getLength());
            for (Highlight quote : quotes) {
                var range = anchors.onPage(currentPageIndex, text, quote.getTextStart(), quote.getTextEnd());
                if (range != null) {
                    Color color = readableMarker(Color.decode(quote.getColorHex()));
                    var painter = new DefaultHighlighter.DefaultHighlightPainter(color);
                    quoteMarkers.add(bookEditorPane.getHighlighter().addHighlight(range.start(), range.end(), painter));
                }
            }
        } catch (javax.swing.text.BadLocationException ex) {
            java.util.logging.Logger.getLogger(ReaderPanel.class.getName()).log(
                    java.util.logging.Level.FINE, "Не удалось показать цитату", ex);
        }
    }

    public void navigateForward() {
        if (pdfView) {
            pdfViewer.navigate(1);
            return;
        }
        if (currentContent == null || currentContent.getChapters().isEmpty()) return;
        ReaderSettings settings = storageService.getSettings();

        if (settings.getReadingMode() == ReaderSettings.ReadingMode.PAGED) {
            turnPage(1);
        } else {
            JScrollBar vBar = editorScrollPane.getVerticalScrollBar();
            int bottom = vBar.getMaximum() - vBar.getVisibleAmount();
            if (vBar.getValue() < bottom) {
                cancelScrollRestore();
                int step = Math.max(1, (int) (editorScrollPane.getViewport().getHeight() * 0.85));
                vBar.setValue(Math.min(bottom, vBar.getValue() + step));
                saveReadingProgress();
            } else if (currentChapterIndex + 1 < currentContent.getChapters().size()) {
                goToChapterAndPage(currentChapterIndex + 1, 0);
            }
        }
    }

    public void navigateBackward() {
        if (pdfView) {
            pdfViewer.navigate(-1);
            return;
        }
        if (currentContent == null || currentContent.getChapters().isEmpty()) return;
        ReaderSettings settings = storageService.getSettings();

        if (settings.getReadingMode() == ReaderSettings.ReadingMode.PAGED) {
            turnPage(-1);
        } else {
            JScrollBar vBar = editorScrollPane.getVerticalScrollBar();
            int prevVal = vBar.getValue() - (int) (editorScrollPane.getViewport().getHeight() * 0.85);
            if (vBar.getValue() > vBar.getMinimum()) {
                cancelScrollRestore();
                vBar.setValue(Math.max(0, prevVal));
                saveReadingProgress();
            } else if (currentChapterIndex > 0) {
                goToChapterAndPage(currentChapterIndex - 1, 0, SCROLL_TO_END);
            }
        }
    }

    private void turnPage(int direction) {
        int targetPage = currentPageIndex + direction;
        if (targetPage >= 0 && targetPage < currentChapterPages.size()) {
            pageSurface.change(MotionSurface.Effect.PAGE, direction, () -> {
                currentPageIndex = targetPage;
                showPageAt(0);
            });
            return;
        }
        int targetChapter = currentChapterIndex + direction;
        List<Chapter> chapters = currentContent.getChapters();
        if (targetChapter < 0 || targetChapter >= chapters.size()) return;

        int entryPage = direction > 0 ? 0 : chapterLayout.pages(chapters.get(targetChapter)).size() - 1;
        pageSurface.change(MotionSurface.Effect.PAGE, direction, () -> goToChapterAndPage(targetChapter, entryPage));
    }

    void focusText() {
        if (pdfView) {
            resumePdfViewer();
            pdfViewer.focusPage();
            return;
        }
        if (anchors == null && currentContent != null) restoreVisiblePosition();
        paintSavedQuotes();
        bookEditorPane.requestFocusInWindow();
    }

    void setAnimationsEnabled(boolean enabled) {
        pageSurface.setAnimationsEnabled(enabled);
    }

    private void saveReadingProgress() {
        saveScrollTimer.stop();
        if (pdfView) {
            if (currentBook.getPdfPage() >= 0) savePdfPage(currentBook.getPdfPage());
            return;
        }
        if (closing || currentBook == null || currentContent == null || currentContent.getChapters().isEmpty()) return;
        boolean scrolling = chapterLayout != null && chapterLayout.mode() == ReaderSettings.ReadingMode.SCROLL;
        if (scrolling && pendingScrollOffset != null) return;
        JScrollBar bar = editorScrollPane.getVerticalScrollBar();
        int range = bar.getMaximum() - bar.getMinimum() - bar.getVisibleAmount();
        ReaderProgress.update(currentBook, currentChapterIndex, currentContent.getChapters().size(), currentPageIndex,
                currentChapterPages.size(), scrolling, bar.getValue() - bar.getMinimum(), range);
        if (pendingScrollOffset == null && anchors != null && anchors.isReady()) {
            currentBook.setTextOffset(captureTextOffset());
        }
        storageService.saveProgress(currentBook);
        updateStatusBar();
    }

    private void updateStatusBar() {
        if (currentBook == null || currentContent == null || !pdfView && currentContent.getChapters().isEmpty()) {
            statusLeftLabel.setText("Откройте книгу из библиотеки или скачайте из онлайн-каталога");
            statusRightLabel.setText(CLOCK_FMT.format(LocalTime.now()));
            return;
        }
        if (pdfView) {
            statusLeftLabel.setText(currentBook.getTitle() + "  •  Страница "
                    + (currentBook.getPdfPage() + 1) + " из " + currentContent.getPdfPageCount());
            statusRightLabel.setText(storageService.hasProgressError() ? "Прогресс не сохранён"
                    : String.format("Прогресс: %.1f%%  •  %s",
                            currentBook.getProgressPercent(), CLOCK_FMT.format(LocalTime.now())));
            return;
        }
        Chapter ch = currentContent.getChapters().get(currentChapterIndex);
        String pageInfo = storageService.getSettings().getReadingMode() == ReaderSettings.ReadingMode.PAGED
                ? String.format("Стр. %d из %d", currentPageIndex + 1, Math.max(1, currentChapterPages.size()))
                : "Режим свитка";

        int totalWords = Math.max(1, currentBook.getTotalWords());
        int wordsLeft = (int) Math.round(totalWords * (1.0 - currentBook.getProgressPercent() / 100.0));
        int estMinutesLeft = Math.max(1, wordsLeft / 215);

        statusLeftLabel.setText(String.format("%s  •  Глава %d/%d: %s  •  %s",
                currentBook.getTitle(),
                currentChapterIndex + 1,
                currentContent.getChapters().size(),
                ch.getTitle(),
                pageInfo));

        if (storageService.hasProgressError()) {
            statusRightLabel.setText("Прогресс не сохранён");
            return;
        }
        statusRightLabel.setText(String.format("Прогресс: %.1f%%  •  Осталось ~%d мин  •  %s",
                currentBook.getProgressPercent(),
                estMinutesLeft,
                CLOCK_FMT.format(LocalTime.now())));
    }

    private void toggleTocSidebar() {
        textTocVisible = !textTocVisible;
        updateTocVisibility();
        mainSplitPane.revalidate();
    }

    private void updateTocVisibility() {
        boolean show = textTocVisible && !pdfView && !zenDistractionFree;
        boolean wasVisible = tocScrollPane.isVisible();
        tocScrollPane.setVisible(show);
        if (show && !wasVisible) mainSplitPane.setDividerLocation(250);
    }

    public void toggleZenMode() {
        zenDistractionFree = !zenDistractionFree;
        if (zenDistractionFree) {
            Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            focusBeforeZen = focus != null && SwingUtilities.isDescendingFrom(focus, this) ? focus : null;
        }
        topControlContainer.setVisible(!zenDistractionFree);
        zenBar.setVisible(zenDistractionFree);
        pdfViewer.setZenMode(zenDistractionFree);
        updateTocVisibility();
        bottomStatusBar.setVisible(!zenDistractionFree || storageService.getSettings().isShowStatusBarInReader());
        revalidate();
        repaint();
        if (zenDistractionFree || focusBeforeZen == null || !focusBeforeZen.isShowing()
                || !focusBeforeZen.requestFocusInWindow()) {
            if (pdfView) pdfViewer.focusPage();
            else bookEditorPane.requestFocusInWindow();
        }
        if (!zenDistractionFree) focusBeforeZen = null;
    }

    private void adjustFontSize(int delta) {
        ReaderSettings s = storageService.getSettings();
        s.setFontSize(s.getFontSize() + delta);
        int scaledChars = Math.max(900, Math.min(4500, (int) (2400.0 * 19.0 / s.getFontSize())));
        s.setCharsPerPage(scaledChars);
        UiPersistenceErrors.defer(this, storageService, "Не удалось сохранить размер шрифта.", storageService::saveState);
        refreshReadingLayout();
    }

    private void toggleAutoScroll() {
        autoScrollActive = !autoScrollActive;
        autoScrollSubPixel = 0.0;
        if (autoScrollActive) {
            pageShownAt = System.nanoTime();
            autoScrollBtn.setText("Стоп автоскролл");
            autoScrollTimer.start();
        } else {
            autoScrollBtn.setText("Автопрокрутка");
            autoScrollTimer.stop();
        }
    }

    private void performAutoScrollStep() {
        if (!autoScrollActive || currentContent == null) return;
        JScrollBar vBar = editorScrollPane.getVerticalScrollBar();
        int max = vBar.getMaximum() - vBar.getVisibleAmount();
        if (max <= 0 && System.nanoTime() - pageShownAt < AUTO_SCROLL_SHORT_PAGE_NANOS) return;

        if (vBar.getValue() < max) {
            autoScrollSubPixel += (double) storageService.getSettings().getAutoScrollSpeed() / 60.0;
            if (autoScrollSubPixel >= 1.0) {
                int step = (int) autoScrollSubPixel;
                autoScrollSubPixel -= step;
                int nextVal = Math.min(max, vBar.getValue() + step);
                cancelScrollRestore();
                vBar.setValue(nextVal);
                SmoothScrollUtil.syncTarget(editorScrollPane, nextVal);
            }
        } else {
            if (currentPageIndex + 1 < currentChapterPages.size()) {
                currentPageIndex++;
                showPageAt(0);
            } else if (currentChapterIndex + 1 < currentContent.getChapters().size()) {
                goToChapterAndPage(currentChapterIndex + 1, 0);
            } else {
                toggleAutoScroll();
            }
        }
    }

    private void toggleTtsDialogOrStop() {
        if (ttsService.isSpeaking()) {
            stopSpeech();
            return;
        }
        if (currentContent == null) return;
        if (pdfView) {
            if (pdfViewer.cancelSpeechText()) {
                resetSpeechButton();
                return;
            }
            Book book = currentBook;
            int page = book.getPdfPage();
            long version = speechVersion;
            ttsBtn.setText("Загрузка текста PDF…");
            ttsBtn.setToolTipText("Нажмите, чтобы отменить загрузку текста");
            pdfViewer.readSpeechText(result -> {
                if (version != speechVersion || book != currentBook || !pdfView) return;
                resetSpeechButton();
                if (page != book.getPdfPage()) return;
                if (result.status().isEmpty()) {
                    confirmSpeech(result.text(), result.selection() ? "выделенный текст" : "текущую страницу PDF");
                } else {
                    showSpeechMessage(result.status());
                }
            });
            return;
        }
        if (currentChapterPages.isEmpty()) return;

        String selection = bookEditorPane.getSelectedText();
        if (selection != null && !selection.isBlank()) {
            confirmSpeech(selection, "выделенный текст");
        } else {
            String text = HtmlSanitizer.htmlToPlainText(currentChapterPages.get(currentPageIndex));
            boolean scrolling = chapterLayout.mode() == ReaderSettings.ReadingMode.SCROLL;
            confirmSpeech(text, scrolling ? "текущую главу" : "текущую страницу");
        }
    }

    private void confirmSpeech(String text, String source) {
        if (text.isBlank()) {
            showSpeechMessage("На этой странице нет текста для озвучивания.");
            return;
        }
        int rate = storageService.getSettings().getTtsRateWpm();
        String[] options = {
                "Без таймера сна", "Таймер сна: 15 мин", "Таймер сна: 30 мин", "Таймер сна: 60 мин"
        };
        int choice = JOptionPane.showOptionDialog(
                this,
                "Озвучить " + source + "?\nСкорость речи: " + rate + " слов/мин.",
                "Озвучивание",
                JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE,
                null,
                options,
                options[0]
        );
        if (choice < 0) return;

        int sleepMins = switch (choice) {
            case 1 -> 15;
            case 2 -> 30;
            case 3 -> 60;
            default -> 0;
        };

        long version = ++speechVersion;
        ttsBtn.setText("Остановить озвучку");
        ttsBtn.setToolTipText("Остановить голосовое чтение");
        ttsService.speakText(text, rate, sleepMins, () -> SwingUtilities.invokeLater(() -> {
            if (version == speechVersion) resetSpeechButton();
        }));
    }

    private void showSpeechMessage(String message) {
        JOptionPane.showMessageDialog(this, message, "Озвучивание", JOptionPane.INFORMATION_MESSAGE);
    }

    private void resetSpeechButton() {
        ttsBtn.setText(SPEAK_TEXT);
        ttsBtn.setToolTipText("Озвучить выделение или текст текущей страницы");
        ttsBtn.setEnabled(currentContent != null && (pdfView || !currentContent.getChapters().isEmpty()));
    }

    private void stopSpeech() {
        speechVersion++;
        pdfViewer.cancelSpeechText();
        if (ttsService.isSpeaking()) ttsService.stop();
        resetSpeechButton();
    }

    private void createBookmarkAtCurrentPosition() {
        if (pdfView) {
            int page = currentBook.getPdfPage();
            String title = "Страница " + (page + 1);
            String label = JOptionPane.showInputDialog(this, "Название закладки:", title);
            if (label == null) return;
            Bookmark bookmark = new Bookmark(currentBook.getId(), currentBook.getTitle(), 0, title,
                    page, 0, label, "");
            bookmark.setPdfPage(page);
            saveBookmark(bookmark);
            return;
        }
        if (currentBook == null || currentContent == null || currentContent.getChapters().isEmpty()) return;
        Chapter ch = currentContent.getChapters().get(currentChapterIndex);
        String defaultNote = ch.getTitle() + " (стр. " + (currentPageIndex + 1) + ")";
        String userLabel = JOptionPane.showInputDialog(this, "Название закладки:", defaultNote);
        if (userLabel == null) return;

        String pagePlain = HtmlSanitizer.htmlToPlainText(
                currentChapterPages.isEmpty() ? "" : currentChapterPages.get(currentPageIndex));
        String snippet = pagePlain.length() > 120 ? pagePlain.substring(0, 120) + "..." : pagePlain;

        Bookmark bm = new Bookmark(
                currentBook.getId(),
                currentBook.getTitle(),
                currentChapterIndex,
                ch.getTitle(),
                currentPageIndex,
                editorScrollPane.getVerticalScrollBar().getValue(),
                userLabel,
                snippet
        );
        int bookmarkOffset = bookEditorPane.getSelectedText() == null ? captureTextOffset()
                : anchors.capture(currentPageIndex, bookEditorPane.getDocument(), bookEditorPane.getSelectionStart());
        bm.setTextOffset(bookmarkOffset);
        saveBookmark(bm);
    }

    private void saveBookmark(Bookmark bm) {
        UiPersistenceErrors.defer(this, storageService, "Не удалось сохранить закладку.",
                () -> storageService.addBookmark(bm), () -> {
                    if (isShowing()) JOptionPane.showMessageDialog(this, "Закладка сохранена.",
                            "Закладка", JOptionPane.INFORMATION_MESSAGE);
                });
    }

    private void createHighlightFromSelection() {
        if (currentBook == null || currentContent == null) return;
        if (pdfView) {
            createPdfQuote();
            return;
        }
        if (currentContent.getChapters().isEmpty()) return;
        Book book = currentBook;
        BookContent content = currentContent;
        int chapter = currentChapterIndex;
        String selected = bookEditorPane.getSelectedText();
        ReaderTextSearch.Range range = null;
        if (selected == null || selected.isBlank()) {
            selected = JOptionPane.showInputDialog(this,
                    "Выделите текст мышью на странице или введите цитату вручную:");
        } else {
            try {
                if (anchors != null) range = anchors.selection(currentPageIndex, bookEditorPane.getDocument(),
                        bookEditorPane.getSelectionStart(), bookEditorPane.getSelectionEnd());
            } catch (javax.swing.text.BadLocationException ex) {
                UiPersistenceErrors.show(this, "Не удалось определить позицию цитаты.", ex);
                return;
            }
            if (range == null) {
                JOptionPane.showMessageDialog(this, "Позиция выделения ещё недоступна. Повторите после загрузки страницы.");
                return;
            }
        }
        if (selected == null || selected.isBlank()) return;

        QuoteOptions options = chooseQuoteOptions();
        if (options == null) return;
        Chapter ch = content.getChapters().get(chapter);
        Highlight quote = new Highlight(book.getId(), book.getTitle(), chapter, ch.getTitle(),
                selected, options.note(), options.color());
        if (range != null) quote.setTextRange(range.start(), range.end());
        saveQuote(quote, content);
    }

    private void createPdfQuote() {
        Book book = currentBook;
        BookContent content = currentContent;
        try {
            var selected = pdfViewer.noteSelection();
            if (selected == null) throw new IllegalArgumentException("Выделите текст на странице PDF.");
            QuoteOptions options = chooseQuoteOptions();
            if (options == null) return;
            Highlight quote = Highlight.forPdf(book.getId(), book.getTitle(), selected.anchor(),
                    selected.text(), options.note(), options.color());
            saveQuote(quote, content);
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Заметка PDF", JOptionPane.WARNING_MESSAGE);
        }
    }

    private QuoteOptions chooseQuoteOptions() {
        JPanel panel = new JPanel(new GridLayout(0, 1, 6, 6));
        panel.setBackground(currentTheme.getSurface());
        panel.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        JComboBox<String> colorCombo = new JComboBox<>(new String[]{
                "Желтый маркер (#FDE047)",
                "Мятно-зеленый (#86EFAC)",
                "Небесно-голубой (#7DD3FC)",
                "Розовый коралл (#F9A8D4)"
        });
        JTextField noteField = new JTextField();
        JLabel colorLabel = new JLabel("Цвет выделения:");
        colorLabel.setForeground(currentTheme.getTextPrimary());
        colorLabel.setLabelFor(colorCombo);
        JLabel noteLabel = new JLabel("Заметка");
        noteLabel.setForeground(currentTheme.getTextPrimary());
        noteLabel.setLabelFor(noteField);
        ModernUiFactory.styleComboBox(colorCombo, currentTheme);
        ModernUiFactory.styleTextField(noteField, currentTheme);
        panel.add(colorLabel);
        panel.add(colorCombo);
        panel.add(noteLabel);
        panel.add(noteField);

        int res = JOptionPane.showConfirmDialog(this, panel,
                "Сохранение цитаты и заметки", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (res != JOptionPane.OK_OPTION) return null;
        String hex = switch (colorCombo.getSelectedIndex()) {
            case 1 -> "#86EFAC";
            case 2 -> "#7DD3FC";
            case 3 -> "#F9A8D4";
            default -> "#FDE047";
        };
        return new QuoteOptions(noteField.getText(), hex);
    }

    private record QuoteOptions(String note, String color) {}

    void saveQuote(Highlight quote, BookContent content) {
        UiPersistenceErrors.defer(this, storageService, "Не удалось сохранить цитату.",
                () -> storageService.addHighlight(quote), () -> {
                    if (disposed || closing || !isShowing() || currentContent != content || currentBook == null
                            || !quote.getBookId().equals(currentBook.getId())) return;
                    if (quote.getPdfAnchor() != null) {
                        if (pdfView) {
                            pdfViewer.clearSelection();
                            showPdfNotes(null);
                        }
                        return;
                    }
                    if (pdfView || currentChapterIndex != quote.getChapterIndex()) return;
                    if (quote.hasTextRange()) paintSavedQuotes();
                    else renderCurrentViewport();
                });
    }

    private void translateSelectedText() {
        String selected = bookEditorPane.getSelectedText();
        if (selected == null || selected.isBlank()) {
            selected = JOptionPane.showInputDialog(this, "Введите слово или выделите фразу в книге для перевода:");
        }
        if (selected == null || selected.isBlank()) return;

        dictionaryLookup.lookup(selected.trim(), translation -> JOptionPane.showMessageDialog(
                    ReaderPanel.this,
                    translation,
                    "Словарь и Переводчик LuminaRead",
                    JOptionPane.INFORMATION_MESSAGE
            ), error -> {
                java.util.logging.Logger.getLogger(ReaderPanel.class.getName())
                        .log(java.util.logging.Level.WARNING, "Не удалось получить перевод", error);
                JOptionPane.showMessageDialog(ReaderPanel.this, "Не удалось получить перевод.",
                        "Ошибка словаря", JOptionPane.ERROR_MESSAGE);
            });
    }

    private void searchInBook(ReaderTextSearch.Direction direction) {
        if (currentChapterPages.isEmpty() || disposed) return;
        var query = ReaderTextSearch.query(searchBar.query());
        if (query.pattern().isEmpty()) {
            clearSearch();
            return;
        }

        if (autoScrollActive) toggleAutoScroll();
        var start = new ReaderTextSearch.Page(currentChapterIndex, currentPageIndex);
        int previous = searchMatch == null ? -1 : searchMatch.occurrence();
        List<Chapter> chapters = currentContent.getChapters();
        var layout = chapterLayout;
        searchBar.setStatus("Поиск…");
        searchRequest.start(() -> ReaderTextSearch.find(chapters, layout, query, start, previous, direction), match -> {
            if (match == null) {
                searchBar.setStatus("Совпадений нет");
                return;
            }
            if (!match.page().equals(start)) goToChapterAndPage(match.page().chapter(), match.page().index());
            searchMatch = match;
            searchBar.setStatus(match.continues() ? "Совпадение продолжается на следующей странице"
                    : match.wrapped() ? "Поиск по кругу" : "");
            var document = bookEditorPane.getDocument();
            SwingUtilities.invokeLater(() -> {
                if (searchMatch == match && bookEditorPane.getDocument() == document) showSearchHighlight(true);
            });
        }, error -> {
            Logger.getLogger(ReaderPanel.class.getName()).log(Level.WARNING, "Ошибка поиска в книге", error);
            searchBar.setStatus("Ошибка поиска");
        });
    }

    private void clearSearch() {
        searchRequest.cancel();
        searchMatch = null;
        searchBar.setStatus("");
        removeSearchHighlight();
    }

    private void removeSearchHighlight() {
        if (searchHighlight != null) {
            bookEditorPane.getHighlighter().removeHighlight(searchHighlight);
            searchHighlight = null;
        }
    }

    private void showSearchHighlight(boolean reveal) {
        removeSearchHighlight();
        if (searchMatch == null) return;
        try {
            var range = ReaderTextSearch.locate(bookEditorPane.getDocument(), searchMatch.visible());
            if (range == null) {
                searchBar.setStatus("Не удалось выделить текст");
                return;
            }
            Color color = readableMarker(currentTheme.isDark() ? new Color(37, 74, 133) : new Color(250, 204, 21));
            searchHighlight = bookEditorPane.getHighlighter().addHighlight(range.start(), range.end(),
                    new DefaultHighlighter.DefaultHighlightPainter(color));
            if (reveal) {
                cancelScrollRestore();
                var view = bookEditorPane.modelToView2D(range.start());
                if (view != null && !bookEditorPane.getVisibleRect().contains(view.getBounds())) {
                    int center = view.getBounds().y - editorScrollPane.getViewport().getHeight() / 3;
                    SmoothScrollUtil.resetScroll(editorScrollPane, Math.max(0, center));
                }
            }
        } catch (BadLocationException error) {
            Logger.getLogger(ReaderPanel.class.getName()).log(Level.WARNING, "Ошибка выделения в книге", error);
            searchBar.setStatus("Не удалось выделить текст");
        }
    }

    private Color readableMarker(Color marker) {
        return UiColors.withContrast(marker, currentTheme.getCardBackground(), 4.5, currentTheme.getTextPrimary());
    }

    public void openTypographyAndThemeDialog() {
        ReaderTypographyDialog.show(this, storageService.getSettings(), currentTheme, pdfView, theme -> {
            currentTheme = theme;
            onThemeChangedGlobal.onThemeChanged(theme);
        }, () -> UiPersistenceErrors.defer(this, storageService, "Не удалось сохранить оформление.",
                storageService::saveState), this::refreshReadingLayout);
    }

    private void refreshReadingLayout() {
        restoreVisiblePosition();
    }

    private void restoreVisiblePosition() {
        if (pdfView || currentBook == null || chapterLayout == null || currentContent == null) return;
        boolean sameMode = chapterLayout.mode() == storageService.getSettings().getReadingMode();
        int offset = pendingScrollOffset == null && anchors != null && anchors.isReady()
                ? captureTextOffset() : currentBook.getTextOffset();
        goToPosition(new ReadingPosition(currentChapterIndex, currentPageIndex, sameMode ? currentBook.getScrollOffset() : 0,
                offset, null), null);
    }

    public void stopActiveFeatures() {
        pageSurface.cancelTransition();
        saveReadingProgress();
        stopSpeech();
        if (pdfView) {
            pdfViewer.close();
            pdfSuspended = true;
        }
        bookLoader.cancel();
        fileRecovery.dismiss();
        dictionaryLookup.cancel();
        anchorIndex.cancel();
        if (anchors != null && !anchors.isReady()) anchors = null;
        links.cancel();
        clearSearch();
        if (autoScrollActive) {
            toggleAutoScroll();
        }
    }

    void pauseForClose() {
        stopActiveFeatures();
        closing = true;
        readingTimeTrackerTimer.stop();
        restoreScrollTimer.stop();
    }

    void resumeAfterCloseFailure() {
        closing = false;
        resumePdfViewer();
        readingTimeTrackerTimer.start();
        if (pendingScrollOffset != null) restoreScrollTimer.start();
    }

    public void disposeResources() {
        if (disposed) return;
        if (!closing) stopActiveFeatures();
        disposed = true;
        bookLoader.close();
        pdfViewer.close();
        dictionaryLookup.close();
        readingTimeTrackerTimer.stop();
        restoreScrollTimer.stop();
        pendingScrollOffset = null;
    }

    public void applyTheme(ThemePalette theme) {
        pageSurface.cancelTransition();
        this.currentTheme = theme;
        setBackground(theme.getBackground());
        topControlContainer.setBackground(theme.getSurface());
        topControlContainer.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, theme.getBorder()));
        applyToolbarTheme(primaryBar, theme);
        applyToolbarTheme(secondaryBar, theme);
        zenBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, theme.getBorder()));
        applyToolbarTheme(zenBar, theme);
        ModernUiFactory.styleSlider(brightnessSlider, theme);
        ModernUiFactory.styleCheckBox(eyeCareCheckbox, theme);
        mainSplitPane.setBackground(theme.getSurface());
        readerCanvasWrapper.setBackground(theme.getBackground());
        readerPages.setBackground(theme.getBackground());
        pageSurface.setBackground(theme.getBackground());
        bookEditorPane.setBackground(theme.getCardBackground());
        ModernUiFactory.styleTextColors(bookEditorPane, theme);
        editorScrollPane.setBackground(theme.getCardBackground());
        editorScrollPane.setBorder(FocusCue.border(null, theme.getTextPrimary(), bookEditorPane));
        editorScrollPane.getViewport().setBackground(theme.getCardBackground());
        ModernUiFactory.styleScrollPane(editorScrollPane, theme);
        tocScrollPane.setBackground(theme.getSurface());
        tocScrollPane.getViewport().setBackground(theme.getSurface());
        ModernUiFactory.styleScrollPane(tocScrollPane, theme);
        tocScrollPane.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createMatteBorder(0, 0, 0, 1, theme.getBorder()),
                "Оглавление книги", javax.swing.border.TitledBorder.LEADING, javax.swing.border.TitledBorder.TOP,
                ModernUiFactory.uiFont(Font.BOLD, 13), theme.getTextPrimary()));
        tocList.setBackground(theme.getSurface());
        tocList.setForeground(theme.getTextPrimary());
        tocList.setSelectionBackground(theme.getAccent());
        tocList.setSelectionForeground(theme.getTextOnAccent());
        bottomStatusBar.setBackground(theme.getSurface());
        statusLeftLabel.setForeground(theme.getTextSecondary());
        statusRightLabel.setForeground(theme.getTextPrimary());
        searchBar.applyTheme(theme);
        pdfViewer.applyTheme(theme);
        if (readerNotice == null) renderCurrentViewport();
        else showReaderNotice(readerNotice);
    }

    private void applyToolbarTheme(JPanel toolbar, ThemePalette theme) {
        toolbar.setBackground(theme.getSurface());
        for (var control : toolbar.getComponents()) {
            if (control == typographyBtn) {
                ModernUiFactory.stylePrimaryButton(typographyBtn, theme);
            } else if (control instanceof JButton button) {
                ModernUiFactory.styleFlatButton(button, theme);
            } else {
                control.setForeground(theme.getTextPrimary());
            }
        }
    }
}
