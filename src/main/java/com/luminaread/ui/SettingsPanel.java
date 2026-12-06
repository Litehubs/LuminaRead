package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.model.ReaderSettings;
import com.luminaread.service.ITtsService;
import com.luminaread.service.LibraryStorageService;
import com.luminaread.service.OnlineCatalogService;
import com.luminaread.service.TtsService;
import com.luminaread.service.YandexAuthService;
import com.luminaread.util.WrapLayout;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

public class SettingsPanel extends JPanel {
    private static final Logger LOG = Logger.getLogger(SettingsPanel.class.getName());

    private final LibraryStorageService storageService;
    private final ITtsService ttsService;
    private final Consumer<ThemePalette> onThemeChangedGlobal;
    private final Runnable onSettingsUpdated;

    private final JPanel mainContainer;
    private final JScrollPane mainScroll;
    private final JPanel themeButtonsGrid;
    private final List<Consumer<ThemePalette>> themeStyles = new ArrayList<>();
    private final JButton resetDefaults = ModernUiFactory.createFlatButton(
            "Сбросить настройки по умолчанию", ThemePalette.byId(null));
    private final JButton clearOcrCacheButton = ModernUiFactory.createFlatButton(
            "Очистить кэш OCR", ThemePalette.byId(null));
    private final JLabel ocrCacheStatus = new JLabel();
    private final LatestSwingRequest<Void> ocrCacheClear = new LatestSwingRequest<>();
    private final DownloadsSection downloads;
    private final BackupSection backups;
    private final AppUpdatesSection appUpdates = new AppUpdatesSection();
    private final YandexAuthService yandex = YandexAuthService.getInstance();
    private final JLabel accountLabel = new JLabel();
    private final Consumer<YandexAuthService.Account> authListener = this::updateAccountLabel;

    private ThemePalette currentTheme;

    public SettingsPanel(LibraryStorageService storageService,
                         OnlineCatalogService catalogService,
                         TtsService ttsService,
                         Consumer<ThemePalette> onThemeChangedGlobal,
                         Runnable onSettingsUpdated,
                         Consumer<Book> onOpenDownloadedBook) {
        this(storageService, catalogService, (ITtsService) ttsService, onThemeChangedGlobal, onSettingsUpdated, onOpenDownloadedBook);
    }

    public SettingsPanel(LibraryStorageService storageService,
                         OnlineCatalogService catalogService,
                         ITtsService ttsService,
                         Consumer<ThemePalette> onThemeChangedGlobal,
                         Runnable onSettingsUpdated,
                         Consumer<Book> onOpenDownloadedBook) {
        this(storageService, catalogService, ttsService, onThemeChangedGlobal, onSettingsUpdated,
                onOpenDownloadedBook, () -> {});
    }

    SettingsPanel(LibraryStorageService storageService,
                  OnlineCatalogService catalogService,
                  ITtsService ttsService,
                  Consumer<ThemePalette> onThemeChangedGlobal,
                  Runnable onSettingsUpdated,
                  Consumer<Book> onOpenDownloadedBook,
                  Runnable onLibraryMerged) {
        this.storageService = storageService;
        this.ttsService = ttsService;
        this.onThemeChangedGlobal = onThemeChangedGlobal;
        this.onSettingsUpdated = onSettingsUpdated;
        this.downloads = new DownloadsSection(catalogService, storageService, onOpenDownloadedBook);
        this.backups = new BackupSection(storageService, onLibraryMerged);
        this.currentTheme = ThemePalette.byId(storageService.getSettings().getThemeId());

        setLayout(new BorderLayout(0, 0));

        mainContainer = new SmoothScrollUtil.ResponsiveListPanel(null);
        mainContainer.setLayout(new BoxLayout(mainContainer, BoxLayout.Y_AXIS));
        mainContainer.setBorder(BorderFactory.createEmptyBorder(18, 24, 28, 24));

        themeButtonsGrid = new JPanel(new GridLayout(2, 3, 10, 10));
        themeButtonsGrid.setOpaque(false);

        mainScroll = SmoothScrollUtil.enhanceAndReturn(new JScrollPane(mainContainer));
        mainScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        mainScroll.setBorder(BorderFactory.createEmptyBorder());
        mainScroll.getVerticalScrollBar().setUnitIncrement(42);
        add(mainScroll, BorderLayout.CENTER);

        setOpaque(false);
        mainContainer.setOpaque(false);
        mainScroll.setOpaque(false);
        mainScroll.getViewport().setOpaque(false);
        resetDefaults.addActionListener(e -> resetSettingsToDefaults());
        clearOcrCacheButton.addActionListener(e -> clearOcrCache());
        buildSettings();
        applyTheme(currentTheme);
        yandex.addListener(authListener);
        updateAccountLabel(yandex.account());
    }

    private void buildSettings() {
        mainContainer.removeAll();
        themeStyles.clear();
        ReaderSettings s = storageService.getSettings();

        JLabel pageTitle = new JLabel("Настройки и загрузки");
        pageTitle.setFont(ModernUiFactory.uiFont(Font.BOLD, 24));
        themeStyles.add(theme -> pageTitle.setForeground(theme.getTextPrimary()));
        pageTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        mainContainer.add(pageTitle);
        mainContainer.add(Box.createVerticalStrut(14));

        mainContainer.add(downloads);
        mainContainer.add(Box.createVerticalStrut(16));

        mainContainer.add(backups);
        mainContainer.add(Box.createVerticalStrut(16));

        JPanel updatesCard = createSectionCard("Обновления LuminaRead");
        updatesCard.add(appUpdates);
        addSection(updatesCard);
        addSection(buildOcrCache());
        addSection(buildAppearance(s));
        addSection(buildTypography(s));
        addSection(buildReaderControls(s));
        addSection(buildAccount());
    }

    private void addSection(JPanel section) {
        mainContainer.add(section);
        mainContainer.add(Box.createVerticalStrut(16));
    }

    private JPanel buildOcrCache() {
        JPanel section = createSectionCard("Кэш распознавания PDF");
        JLabel hint = createSettingLabel("После очистки при запуске OCR текст будет распознан заново.");
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        clearOcrCacheButton.getAccessibleContext().setAccessibleDescription(hint.getText());
        ocrCacheStatus.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        ocrCacheStatus.setAlignmentX(Component.LEFT_ALIGNMENT);
        themeStyles.add(theme -> {
            ModernUiFactory.styleFlatButton(clearOcrCacheButton, theme);
            ocrCacheStatus.setForeground(theme.getTextSecondary());
        });
        section.add(hint);
        section.add(Box.createVerticalStrut(8));
        section.add(clearOcrCacheButton);
        section.add(ocrCacheStatus);
        return section;
    }

    private JPanel buildAppearance(ReaderSettings s) {
        JPanel themeSection = createSectionCard("Тема оформления и защита зрения");

        JLabel themeHint = new JLabel("Выберите тему оформления:");
        themeHint.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        themeStyles.add(theme -> themeHint.setForeground(theme.getTextSecondary()));
        themeHint.setAlignmentX(Component.LEFT_ALIGNMENT);
        themeSection.add(themeHint);
        themeSection.add(Box.createVerticalStrut(8));

        buildThemeButtons();
        themeButtonsGrid.setAlignmentX(Component.LEFT_ALIGNMENT);
        themeButtonsGrid.setMaximumSize(new Dimension(920, 96));
        themeSection.add(themeButtonsGrid);
        JCheckBox reduceMotion = new JCheckBox("Отключить анимации", s.isReduceMotion());
        themeStyles.add(theme -> ModernUiFactory.styleCheckBox(reduceMotion, theme));
        reduceMotion.setAlignmentX(Component.LEFT_ALIGNMENT);
        reduceMotion.addActionListener(e -> {
            s.setReduceMotion(reduceMotion.isSelected());
            saveSettings();
            onSettingsUpdated.run();
        });
        themeSection.add(Box.createVerticalStrut(8));
        themeSection.add(reduceMotion);
        themeSection.add(Box.createVerticalStrut(12));

        JPanel brightnessRow = new JPanel(new WrapLayout(FlowLayout.LEFT, 12, 4));
        brightnessRow.setOpaque(false);
        brightnessRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        int currentBrightnessPct = (int) Math.round((1.0 - s.getDimmerOpacity()) * 100);
        JLabel brightValLbl = new JLabel("Яркость страницы: " + currentBrightnessPct + "%");
        brightValLbl.setFont(ModernUiFactory.uiFont(Font.BOLD, 13));
        themeStyles.add(theme -> brightValLbl.setForeground(theme.getTextPrimary()));

        JSlider brightSlider = new JSlider(30, 100, Math.max(30, Math.min(100, currentBrightnessPct)));
        brightSlider.setPreferredSize(new Dimension(220, 26));
        themeStyles.add(theme -> ModernUiFactory.styleSlider(brightSlider, theme));
        brightValLbl.setLabelFor(brightSlider);
        brightSlider.addChangeListener(e -> {
            int val = brightSlider.getValue();
            brightValLbl.setText("Яркость страницы: " + val + "%");
            s.setDimmerOpacity((100 - val) / 100.0);
            if (!brightSlider.getValueIsAdjusting()) saveSettings();
            onSettingsUpdated.run();
        });

        JCheckBox warmFilterCheck = new JCheckBox("Тёплый светофильтр", s.isWarmEyeCareFilter());
        themeStyles.add(theme -> ModernUiFactory.styleCheckBox(warmFilterCheck, theme));
        warmFilterCheck.addActionListener(e -> {
            s.setWarmEyeCareFilter(warmFilterCheck.isSelected());
            saveSettings();
            onSettingsUpdated.run();
        });

        brightnessRow.add(brightValLbl);
        brightnessRow.add(brightSlider);
        brightnessRow.add(warmFilterCheck);
        themeSection.add(brightnessRow);

        return themeSection;
    }

    private JPanel buildTypography(ReaderSettings s) {
        JPanel typoSection = createSectionCard("Шрифт и оформление страницы");

        JPanel typoGrid = new JPanel(new GridLayout(0, 2, 16, 10));
        typoGrid.setOpaque(false);
        typoGrid.setAlignmentX(Component.LEFT_ALIGNMENT);
        typoGrid.setMaximumSize(new Dimension(920, 320));

        var fontCombo = new BookFontPicker(s.getFontFamily());
        themeStyles.add(theme -> ModernUiFactory.styleComboBox(fontCombo, theme));
        fontCombo.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        fontCombo.addActionListener(e -> {
            s.setFontFamily((String) fontCombo.getSelectedItem());
            saveSettings();
            onSettingsUpdated.run();
        });

        JLabel fontSizeLbl = createSettingLabel("Размер шрифта книги: " + s.getFontSize() + " пт");
        JSlider fontSizeSlider = new JSlider(12, 36, s.getFontSize());
        themeStyles.add(theme -> ModernUiFactory.styleSlider(fontSizeSlider, theme));
        fontSizeLbl.setLabelFor(fontSizeSlider);
        fontSizeSlider.addChangeListener(e -> {
            s.setFontSize(fontSizeSlider.getValue());
            fontSizeLbl.setText("Размер шрифта книги: " + s.getFontSize() + " пт");
            int scaledChars = Math.max(900, Math.min(4800, (int) (2400.0 * 19.0 / s.getFontSize())));
            if (s.isTwoColumnSpread()) scaledChars = (int) (scaledChars * 0.85);
            s.setCharsPerPage(scaledChars);
            saveSettings();
            onSettingsUpdated.run();
        });

        JComboBox<String> lineHeightCombo = new JComboBox<>(new String[]{
                "1.2 — плотный", "1.4 — стандартный", "1.6 — комфортный", "1.8 — свободный", "2.0 — двойной"
        });
        themeStyles.add(theme -> ModernUiFactory.styleComboBox(lineHeightCombo, theme));
        lineHeightCombo.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        int lhIndex = (int) Math.round((s.getLineHeight() - 1.2) / 0.2);
        lineHeightCombo.setSelectedIndex(Math.max(0, Math.min(4, lhIndex)));
        lineHeightCombo.addActionListener(e -> {
            double[] lhValues = {1.2, 1.4, 1.6, 1.8, 2.0};
            s.setLineHeight(lhValues[Math.max(0, lineHeightCombo.getSelectedIndex())]);
            saveSettings();
            onSettingsUpdated.run();
        });

        JLabel paraSpacingLbl = createSettingLabel("Отступ между абзацами: " + s.getParagraphSpacingPx() + " px");
        JSlider paraSpacingSlider = new JSlider(0, 32, s.getParagraphSpacingPx());
        themeStyles.add(theme -> ModernUiFactory.styleSlider(paraSpacingSlider, theme));
        paraSpacingLbl.setLabelFor(paraSpacingSlider);
        paraSpacingSlider.addChangeListener(e -> {
            s.setParagraphSpacingPx(paraSpacingSlider.getValue());
            paraSpacingLbl.setText("Отступ между абзацами: " + s.getParagraphSpacingPx() + " px");
            saveSettings();
            onSettingsUpdated.run();
        });

        JLabel marginLbl = createSettingLabel("Боковые поля страницы: " + s.getHorizontalMarginPx() + " px");
        JSlider marginSlider = new JSlider(20, 180, s.getHorizontalMarginPx());
        themeStyles.add(theme -> ModernUiFactory.styleSlider(marginSlider, theme));
        marginLbl.setLabelFor(marginSlider);
        marginSlider.addChangeListener(e -> {
            s.setHorizontalMarginPx(marginSlider.getValue());
            marginLbl.setText("Боковые поля страницы: " + s.getHorizontalMarginPx() + " px");
            saveSettings();
            onSettingsUpdated.run();
        });

        JComboBox<String> alignCombo = new JComboBox<>(new String[]{
                "По левому краю", "По ширине"
        });
        themeStyles.add(theme -> ModernUiFactory.styleComboBox(alignCombo, theme));
        alignCombo.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        alignCombo.setSelectedIndex(s.getTextAlignment() == ReaderSettings.TextAlignment.LEFT ? 0 : 1);
        alignCombo.addActionListener(e -> {
            s.setTextAlignment(alignCombo.getSelectedIndex() == 0
                    ? ReaderSettings.TextAlignment.LEFT
                    : ReaderSettings.TextAlignment.JUSTIFY);
            saveSettings();
            onSettingsUpdated.run();
        });

        JComboBox<String> modeCombo = new JComboBox<>(new String[]{
                "Постранично", "Вертикальная прокрутка"
        });
        themeStyles.add(theme -> ModernUiFactory.styleComboBox(modeCombo, theme));
        modeCombo.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        modeCombo.setSelectedIndex(s.getReadingMode() == ReaderSettings.ReadingMode.PAGED ? 0 : 1);
        modeCombo.addActionListener(e -> {
            s.setReadingMode(modeCombo.getSelectedIndex() == 0
                    ? ReaderSettings.ReadingMode.PAGED
                    : ReaderSettings.ReadingMode.SCROLL);
            saveSettings();
            onSettingsUpdated.run();
        });

        JCheckBox twoColCheck = new JCheckBox("Две страницы рядом", s.isTwoColumnSpread());
        themeStyles.add(theme -> ModernUiFactory.styleCheckBox(twoColCheck, theme));
        twoColCheck.addActionListener(e -> {
            s.setTwoColumnSpread(twoColCheck.isSelected());
            saveSettings();
            onSettingsUpdated.run();
        });

        typoGrid.add(createSettingLabel("Гарнитура шрифта текста книги:", fontCombo));
        typoGrid.add(fontCombo);
        typoGrid.add(fontSizeLbl);
        typoGrid.add(fontSizeSlider);
        typoGrid.add(createSettingLabel("Межстрочный интервал:", lineHeightCombo));
        typoGrid.add(lineHeightCombo);
        typoGrid.add(paraSpacingLbl);
        typoGrid.add(paraSpacingSlider);
        typoGrid.add(marginLbl);
        typoGrid.add(marginSlider);
        typoGrid.add(createSettingLabel("Выравнивание абзацев:", alignCombo));
        typoGrid.add(alignCombo);
        typoGrid.add(createSettingLabel("Режим перелистывания:", modeCombo));
        typoGrid.add(modeCombo);
        typoGrid.add(createSettingLabel("Книжный разворот:", twoColCheck));
        typoGrid.add(twoColCheck);

        typoSection.add(typoGrid);
        return typoSection;
    }

    private JPanel buildReaderControls(ReaderSettings s) {
        JPanel controlSection = createSectionCard("Управление и чтение вслух");

        JPanel controlGrid = new JPanel(new GridLayout(0, 2, 16, 10));
        controlGrid.setOpaque(false);
        controlGrid.setAlignmentX(Component.LEFT_ALIGNMENT);
        controlGrid.setMaximumSize(new Dimension(920, 200));

        JLabel autoScrollLbl = createSettingLabel("Скорость плавной автопрокрутки: " + s.getAutoScrollSpeed() + " px/с");
        JSlider autoScrollSlider = new JSlider(10, 180, s.getAutoScrollSpeed());
        themeStyles.add(theme -> ModernUiFactory.styleSlider(autoScrollSlider, theme));
        autoScrollLbl.setLabelFor(autoScrollSlider);
        autoScrollSlider.addChangeListener(e -> {
            s.setAutoScrollSpeed(autoScrollSlider.getValue());
            autoScrollLbl.setText("Скорость плавной автопрокрутки: " + s.getAutoScrollSpeed() + " px/с");
            saveSettings();
        });

        JLabel ttsRateLbl = createSettingLabel("Скорость чтения вслух: " + s.getTtsRateWpm() + " слов/мин");
        JSlider ttsRateSlider = new JSlider(100, 310, s.getTtsRateWpm());
        themeStyles.add(theme -> ModernUiFactory.styleSlider(ttsRateSlider, theme));
        ttsRateLbl.setLabelFor(ttsRateSlider);
        ttsRateSlider.addChangeListener(e -> {
            s.setTtsRateWpm(ttsRateSlider.getValue());
            ttsRateLbl.setText("Скорость чтения вслух: " + s.getTtsRateWpm() + " слов/мин");
            saveSettings();
        });

        JCheckBox tapZonesCheck = new JCheckBox("Зоны нажатия для перелистывания", s.isTapZonesEnabled());
        themeStyles.add(theme -> ModernUiFactory.styleCheckBox(tapZonesCheck, theme));
        tapZonesCheck.addActionListener(e -> {
            s.setTapZonesEnabled(tapZonesCheck.isSelected());
            saveSettings();
        });

        JCheckBox statusZenCheck = new JCheckBox("Прогресс и часы в режиме Дзен", s.isShowStatusBarInReader());
        themeStyles.add(theme -> ModernUiFactory.styleCheckBox(statusZenCheck, theme));
        statusZenCheck.addActionListener(e -> {
            s.setShowStatusBarInReader(statusZenCheck.isSelected());
            saveSettings();
            onSettingsUpdated.run();
        });

        controlGrid.add(autoScrollLbl);
        controlGrid.add(autoScrollSlider);
        controlGrid.add(ttsRateLbl);
        controlGrid.add(ttsRateSlider);
        controlGrid.add(tapZonesCheck);
        controlGrid.add(statusZenCheck);

        controlSection.add(controlGrid);
        controlSection.add(Box.createVerticalStrut(12));

        JPanel sysButtonsRow = new JPanel(new WrapLayout(FlowLayout.LEFT, 10, 4));
        sysButtonsRow.setOpaque(false);
        sysButtonsRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        JButton testTtsBtn = ModernUiFactory.createFlatButton("Проверить голос", currentTheme);
        themeStyles.add(theme -> ModernUiFactory.styleFlatButton(testTtsBtn, theme));
        testTtsBtn.addActionListener(e -> {
            if (ttsService.isSpeaking()) {
                ttsService.stop();
            } else {
                ttsService.speakText("Проверка голосового чтения LuminaRead. Приятного чтения!",
                        s.getTtsRateWpm(), 0, null);
            }
        });

        JButton clearCacheBtn = ModernUiFactory.createFlatButton("Очистить кэш картинок", currentTheme);
        themeStyles.add(theme -> ModernUiFactory.styleFlatButton(clearCacheBtn, theme));
        clearCacheBtn.addActionListener(e -> clearImageCache());

        themeStyles.add(theme -> ModernUiFactory.styleFlatButton(resetDefaults, theme));

        sysButtonsRow.add(testTtsBtn);
        sysButtonsRow.add(clearCacheBtn);
        sysButtonsRow.add(resetDefaults);
        controlSection.add(sysButtonsRow);

        return controlSection;
    }

    private JPanel buildAccount() {
        JPanel accountsSection = createSectionCard("Аккаунт Яндекс ID");

        JPanel accountInfoRow = new JPanel(new WrapLayout(FlowLayout.LEFT, 14, 6));
        accountInfoRow.setOpaque(false);
        accountInfoRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        updateAccountLabel(yandex.account());
        accountLabel.setFont(ModernUiFactory.uiFont(Font.BOLD, 13));
        themeStyles.add(theme -> accountLabel.setForeground(theme.getTextPrimary()));

        JButton manageAuthBtn = ModernUiFactory.createPrimaryButton("Управление аккаунтом", currentTheme);
        themeStyles.add(theme -> ModernUiFactory.stylePrimaryButton(manageAuthBtn, theme));
        manageAuthBtn.addActionListener(e -> AuthDialog.show(this, currentTheme));

        accountInfoRow.add(accountLabel);
        accountInfoRow.add(manageAuthBtn);

        accountsSection.add(accountInfoRow);
        return accountsSection;
    }

    private void buildThemeButtons() {
        themeButtonsGrid.removeAll();
        for (ThemePalette palette : ThemePalette.PRESETS.values()) {
            JButton button = ModernUiFactory.createFlatButton(palette.getDisplayName(), currentTheme);
            themeStyles.add(theme -> {
                boolean selected = palette.getId().equals(theme.getId());
                button.setText(selected ? "• " + palette.getDisplayName() : palette.getDisplayName());
                button.getAccessibleContext().setAccessibleName(palette.getDisplayName());
                button.getAccessibleContext().setAccessibleDescription(selected ? "Текущая тема" : null);
                if (selected) ModernUiFactory.stylePrimaryButton(button, theme);
                else ModernUiFactory.styleFlatButton(button, theme);
            });
            button.addActionListener(e -> {
                storageService.getSettings().setThemeId(palette.getId());
                saveSettings();
                onThemeChangedGlobal.accept(palette);
            });
            themeButtonsGrid.add(button);
        }
    }

    public void refreshDownloadsSection() {
        downloads.refresh();
    }

    private void updateAccountLabel(YandexAuthService.Account account) {
        String status = switch (account.status()) {
            case SIGNED_OUT -> "Не подключён";
            case SAVED -> "Требуется вход · " + account.profile().title();
            case VERIFIED -> account.profile().title();
        };
        accountLabel.setText("Яндекс ID: " + status);
    }

    void disposeResources() {
        yandex.removeListener(authListener);
        downloads.disposeResources();
        backups.disposeResources();
        appUpdates.disposeResources();
        clearOcrCacheButton.setEnabled(false);
        ocrCacheClear.cancel();
    }

    java.util.concurrent.CompletableFuture<Void> stopBackup() {
        return backups.stop();
    }

    private void clearOcrCache() {
        if (!clearOcrCacheButton.isEnabled()) return;
        clearOcrCacheButton.setEnabled(false);
        ocrCacheStatus.setText("Очистка кэша OCR…");
        ocrCacheClear.start(() -> {
            storageService.pdfOcrCache().clear();
            return null;
        }, unused -> showOcrCacheResult("Кэш OCR очищен."), error -> {
            LOG.log(Level.WARNING, "Не удалось очистить кэш OCR", error);
            showOcrCacheResult("Не удалось очистить кэш OCR. Повторите попытку.");
        });
    }

    private void showOcrCacheResult(String message) {
        ocrCacheStatus.setText(message);
        clearOcrCacheButton.setEnabled(true);
    }

    private void clearImageCache() {
        try {
            Path cacheDir = Path.of(System.getProperty("user.home"), ".luminaread", "cache");
            if (Files.exists(cacheDir)) {
                try (Stream<Path> walk = Files.walk(cacheDir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); }
                        catch (java.io.IOException ex) { throw new java.io.UncheckedIOException(ex); }
                    });
                }
            }
            JOptionPane.showMessageDialog(this, "Кэш временных изображений успешно очищен.");
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Ошибка очистки кэша: " + ex.getMessage());
        }
    }

    private void resetSettingsToDefaults() {
        ReaderSettings s = storageService.getSettings();
        s.setThemeId("DAY_PAPER");
        s.setFontFamily("Georgia");
        s.setFontSize(19);
        s.setLineHeight(1.6);
        s.setParagraphSpacingPx(12);
        s.setHorizontalMarginPx(64);
        s.setVerticalMarginPx(36);
        s.setTextAlignment(ReaderSettings.TextAlignment.LEFT);
        s.setReadingMode(ReaderSettings.ReadingMode.PAGED);
        s.setTwoColumnSpread(false);
        s.setDimmerOpacity(0.0);
        s.setWarmEyeCareFilter(false);
        s.setReduceMotion(false);
        s.setAutoScrollSpeed(35);
        s.setTtsRateWpm(175);
        saveSettings();
        boolean restoreFocus = resetDefaults.isFocusOwner();
        buildSettings();
        onThemeChangedGlobal.accept(ThemePalette.byId("DAY_PAPER"));
        if (restoreFocus) SwingUtilities.invokeLater(resetDefaults::requestFocusInWindow);
        onSettingsUpdated.run();
    }

    private void saveSettings() {
        UiPersistenceErrors.defer(this, storageService, "Настройки применены, но сохранить их полностью не удалось.",
                storageService::saveState);
    }

    private JPanel createSectionCard(String sectionTitle) {
        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        themeStyles.add(theme -> {
            card.setBackground(theme.getCardBackground());
            card.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(theme.getBorder(), 1, true),
                    BorderFactory.createEmptyBorder(16, 18, 16, 18)));
        });
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel header = new JLabel(sectionTitle);
        header.setFont(ModernUiFactory.uiFont(Font.BOLD, 15));
        themeStyles.add(theme -> header.setForeground(theme.getAccentText()));
        header.setAlignmentX(Component.LEFT_ALIGNMENT);

        card.add(header);
        card.add(Box.createVerticalStrut(10));
        return card;
    }

    private JLabel createSettingLabel(String text) {
        JLabel lbl = new JLabel(text);
        lbl.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        themeStyles.add(theme -> lbl.setForeground(theme.getTextPrimary()));
        return lbl;
    }

    private JLabel createSettingLabel(String text, JComponent control) {
        JLabel label = createSettingLabel(text);
        label.setLabelFor(control);
        return label;
    }

    public void applyTheme(ThemePalette theme) {
        this.currentTheme = theme;
        ModernUiFactory.styleScrollPane(mainScroll, theme);
        downloads.applyTheme(theme);
        backups.applyTheme(theme);
        appUpdates.applyTheme(theme);
        themeStyles.forEach(style -> style.accept(theme));
        revalidate();
        repaint();
    }
}
