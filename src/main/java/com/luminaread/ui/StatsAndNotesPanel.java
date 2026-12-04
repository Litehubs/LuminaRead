package com.luminaread.ui;

import static com.luminaread.util.HtmlSanitizer.escapeHtml;

import com.luminaread.model.Book;
import com.luminaread.model.Bookmark;
import com.luminaread.model.Highlight;
import com.luminaread.model.PdfNoteAnchor;
import com.luminaread.service.LibraryStorageService;
import com.luminaread.util.WrapLayout;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.File;
import java.util.List;
import java.util.function.BiConsumer;

public class StatsAndNotesPanel extends JPanel {
    private final LibraryStorageService storageService;
    private final BiConsumer<String, ReadingPosition> onJumpToBookPosition;

    private final JPanel metricsGrid;
    private final JTextField search = new JTextField(20);
    private final JLabel searchLabel = new JLabel("Поиск по заметкам");
    private final JLabel matches = new JLabel();
    private final JButton exportBtn = new JButton("Экспорт в Markdown");
    private final CollectionPicker collectionFilter = new CollectionPicker(this::refreshNotes);
    private final Timer searchDelay = new Timer(150, event -> refreshNotes());
    private final NotesPages<Bookmark> bookmarkPages;
    private final NotesPages<Highlight> highlightPages;
    private final JSplitPane splitPane;
    private ThemePalette currentTheme;

    public StatsAndNotesPanel(LibraryStorageService storageService,
                              BiConsumer<String, ReadingPosition> onJumpToBookPosition) {
        this.storageService = storageService;
        this.onJumpToBookPosition = onJumpToBookPosition;
        this.currentTheme = ThemePalette.byId(storageService.getSettings().getThemeId());

        setLayout(new BorderLayout(0, 12));
        setOpaque(false);

        JPanel topContainer = new JPanel(new BorderLayout(0, 10));
        topContainer.setBorder(BorderFactory.createEmptyBorder(16, 0, 8, 0));
        topContainer.setOpaque(false);

        JPanel filters = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 4));
        filters.setOpaque(false);
        filters.setBorder(BorderFactory.createEmptyBorder(0, 22, 0, 22));
        searchLabel.setLabelFor(search);
        search.setToolTipText("Поиск по цитатам, заметкам и закладкам");
        collectionFilter.getAccessibleContext().setAccessibleName("Фильтр заметок по коллекции");
        searchDelay.setRepeats(false);
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { searchDelay.restart(); }
            @Override public void removeUpdate(DocumentEvent event) { searchDelay.restart(); }
            @Override public void changedUpdate(DocumentEvent event) { searchDelay.restart(); }
        });
        search.addActionListener(event -> refreshNotes());
        exportBtn.addActionListener(event -> exportNotesToFile());
        filters.add(searchLabel);
        filters.add(search);
        filters.add(collectionFilter);
        filters.add(exportBtn);
        filters.add(matches);

        metricsGrid = new JPanel(new WrapLayout(FlowLayout.LEADING, 8, 8));
        metricsGrid.setOpaque(false);
        metricsGrid.setBorder(BorderFactory.createEmptyBorder(0, 14, 0, 14));

        topContainer.add(metricsGrid, BorderLayout.NORTH);
        topContainer.add(filters, BorderLayout.CENTER);
        add(topContainer, BorderLayout.NORTH);

        bookmarkPages = new NotesPages<>("Закладки в книгах", "Закладки не найдены.", this::createBookmarkRow);
        highlightPages = new NotesPages<>("Цитаты и заметки", "Цитаты и заметки не найдены.", this::createHighlightRow);
        splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, bookmarkPages, highlightPages);
        splitPane.setUI(new BasicSplitPaneUI());
        splitPane.setOpaque(false);
        splitPane.setFocusable(true);
        splitPane.setDividerSize(10);
        splitPane.setResizeWeight(0.45);
        splitPane.getAccessibleContext().setAccessibleName("Разделитель списков закладок и цитат");
        add(splitPane, BorderLayout.CENTER);

        applyTheme(currentTheme);
    }

    void focusSearch() {
        search.requestFocusInWindow();
    }

    public void refreshData() {
        metricsGrid.removeAll();
        List<Book> books = storageService.getAllBooks();
        int totalBooks = books.size();
        int finishedBooks = (int) books.stream().filter(Book::isFinished).count();
        long totalSeconds = books.stream().mapToLong(Book::getTotalReadingSeconds).sum();
        long totalWordsInLib = books.stream().mapToLong(Book::getTotalWords).sum();
        long approxWordsRead = books.stream()
                .mapToLong(b -> Math.round(b.getTotalWords() * (b.getProgressPercent() / 100.0)))
                .sum();

        double hours = totalSeconds / 3600.0;
        long wpm = (totalSeconds > 30 && approxWordsRead > 0)
                ? Math.min(650, Math.max(110, (approxWordsRead * 60) / totalSeconds))
                : 215;

        metricsGrid.add(createMetricCard("Книг в библиотеке", String.valueOf(totalBooks), "Завершено: " + finishedBooks));
        metricsGrid.add(createMetricCard("Время за чтением", String.format("%.1f ч", hours), (totalSeconds / 60) + " мин. всего"));
        metricsGrid.add(createMetricCard("Прочитано слов", String.format("%,d", approxWordsRead), String.format("Из %,d в библиотеке", totalWordsInLib)));
        metricsGrid.add(createMetricCard("Средняя скорость", wpm + " сл/мин", "Расчетный темп чтения"));
        List<Bookmark> bookmarks = storageService.getBookmarks(null);
        List<Highlight> highlights = storageService.getHighlights(null);
        metricsGrid.add(createMetricCard("Закладки и цитаты", bookmarks.size() + " / " + highlights.size(),
                "Закладок / Цитат"));
        collectionFilter.refresh(storageService.getCollections());
        refreshNotes();
    }

    private void refreshNotes() {
        searchDelay.stop();
        var notes = storageService.findNotes(search.getText(), collectionFilter.selectedId());
        bookmarkPages.refresh(notes.bookmarks());
        highlightPages.refresh(notes.highlights());
        boolean filtered = !search.getText().isBlank() || collectionFilter.selectedId() != null;
        matches.setText(filtered ? "Найдено: " + (notes.bookmarks().size() + notes.highlights().size()) : "");
        revalidate();
        repaint();
    }

    private JPanel createMetricCard(String title, String bigValue, String subtitle) {
        BookCard card = new BookCard(0, currentTheme.getTextSecondary());
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(currentTheme.getCardBackground());
        card.setCardBorder(currentTheme.getBorder());
        card.setBorder(BorderFactory.createEmptyBorder(13, 15, 13, 15));

        JLabel tLbl = new JLabel(title);
        tLbl.setFont(ModernUiFactory.uiFont(Font.PLAIN, 12));
        tLbl.setForeground(currentTheme.getTextSecondary());
        tLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel vLbl = new JLabel(bigValue);
        vLbl.setFont(ModernUiFactory.uiFont(Font.BOLD, 20));
        vLbl.setForeground(currentTheme.getAccentText());
        vLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel sLbl = new JLabel(subtitle);
        sLbl.setFont(ModernUiFactory.uiFont(Font.PLAIN, 11));
        sLbl.setForeground(currentTheme.getTextSecondary());
        sLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        card.add(tLbl);
        card.add(Box.createVerticalStrut(4));
        card.add(vLbl);
        card.add(Box.createVerticalStrut(4));
        card.add(sLbl);
        Dimension size = card.getPreferredSize();
        card.setPreferredSize(new Dimension(Math.max(164, size.width), size.height));
        return card;
    }

    private JPanel createBookmarkRow(Bookmark bm) {
        BookCard row = noteCard();
        row.setBackground(currentTheme.getCardBackground());
        row.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        String place = bm.getPdfPage() >= 0 ? "Страница PDF " + (bm.getPdfPage() + 1)
                : escapeHtml(bm.getChapterTitle()) + " (стр. " + (bm.getPageIndex() + 1) + ")";
        JLabel info = new JLabel("<html><b>" + escapeHtml(bm.getBookTitle()) + "</b> — " + place + "<br/>"
                + "<span style='font-size:11px;'>" + escapeHtml(bm.getLabel()) + " • " + bm.getFormattedDate() + "</span></html>");
        info.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        info.setForeground(currentTheme.getTextPrimary());

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        btns.setOpaque(false);

        JButton goBtn = ModernUiFactory.createFlatButton("Перейти", currentTheme);
        goBtn.getAccessibleContext().setAccessibleName("Перейти к закладке в книге «" + bm.getBookTitle() + "»");
        goBtn.getAccessibleContext().setAccessibleDescription(bm.getLabel());
        goBtn.addActionListener(e -> onJumpToBookPosition.accept(bm.getBookId(),
                new ReadingPosition(bm.getChapterIndex(), bm.getPageIndex(), bm.getScrollOffset(),
                        bm.getTextOffset(), bm.getId(), bm.getPdfPage())));

        JButton delBtn = ModernUiFactory.createFlatButton("Удалить", currentTheme);
        delBtn.getAccessibleContext().setAccessibleName("Удалить закладку в книге «" + bm.getBookTitle() + "»");
        delBtn.getAccessibleContext().setAccessibleDescription(bm.getLabel());
        delBtn.addActionListener(e -> {
            UiPersistenceErrors.defer(this, storageService, "Не удалось сохранить удаление закладки.",
                    () -> storageService.removeBookmark(bm.getId()), this::refreshData);
        });

        btns.add(goBtn);
        btns.add(delBtn);

        row.add(info, BorderLayout.CENTER);
        row.add(btns, BorderLayout.SOUTH);
        return row;
    }

    private JPanel createHighlightRow(Highlight hl) {
        BookCard row = noteCard();
        row.setBackground(currentTheme.getCardBackground());
        Color markerColor = Color.decode(hl.getColorHex());
        row.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 4, 0, 0, markerColor),
                BorderFactory.createEmptyBorder(10, 8, 10, 12)
        ));

        PdfNoteAnchor pdfAnchor = hl.getPdfAnchor();
        String place = pdfAnchor == null ? hl.getChapterTitle() : "Страница PDF " + (pdfAnchor.page() + 1L);
        String quotePart = pdfAnchor != null && hl.getSelectedText().isBlank() ? ""
                : "<br/><i>«" + escapeHtml(hl.getSelectedText()) + "»</i>";
        String notePart = hl.getNote().isBlank() ? "" : "<br/><b>Заметка:</b> " + escapeHtml(hl.getNote());
        JLabel info = new JLabel("<html><b>" + escapeHtml(hl.getBookTitle()) + "</b> (" + escapeHtml(place) + ")"
                + quotePart + notePart
                + "<br/><span style='font-size:10px;'>" + hl.getFormattedDate() + "</span></html>");
        info.setFont(ModernUiFactory.uiFont(Font.PLAIN, 13));
        info.setForeground(currentTheme.getTextPrimary());

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        btns.setOpaque(false);

        String actionTarget = (pdfAnchor == null ? "цитату" : "заметку") + " из книги «" + hl.getBookTitle() + "»";
        if (pdfAnchor != null) actionTarget += " (" + place + ")";
        ReadingPosition position = pdfAnchor == null
                ? new ReadingPosition(hl.getChapterIndex(), 0, 0, hl.getTextStart(), null)
                : ReadingPosition.forPdfNote(pdfAnchor);
        JButton goBtn = ModernUiFactory.createFlatButton("Открыть", currentTheme);
        goBtn.getAccessibleContext().setAccessibleName("Открыть " + actionTarget);
        goBtn.addActionListener(e -> onJumpToBookPosition.accept(hl.getBookId(), position));

        JButton delBtn = ModernUiFactory.createFlatButton("Удалить", currentTheme);
        delBtn.getAccessibleContext().setAccessibleName("Удалить " + actionTarget);
        String deleteError = pdfAnchor == null ? "Не удалось сохранить удаление цитаты."
                : "Не удалось сохранить удаление заметки.";
        delBtn.addActionListener(e -> UiPersistenceErrors.defer(this, storageService, deleteError,
                () -> storageService.removeHighlight(hl.getId()), this::refreshData));

        btns.add(goBtn);
        btns.add(delBtn);

        row.add(info, BorderLayout.CENTER);
        row.add(btns, BorderLayout.SOUTH);
        return row;
    }

    private BookCard noteCard() {
        BookCard card = new BookCard(8, currentTheme.getTextSecondary());
        card.setLayout(new BorderLayout(8, 6));
        card.setCardBorder(currentTheme.getBorder());
        return card;
    }

    private void exportNotesToFile() {
        JFileChooser chooser = FileDialogs.create();
        chooser.setDialogTitle("Экспорт цитат и закладок в файл Markdown");
        chooser.setSelectedFile(new File("LuminaRead_Quotes_and_Notes.md"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File out = chooser.getSelectedFile();
        if (out.exists() && JOptionPane.showConfirmDialog(this, "Заменить существующий файл?",
                "Экспорт заметок", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        var notes = storageService.findNotes(search.getText(), collectionFilter.selectedId());
        UiPersistenceErrors.defer(this, storageService, "Не удалось экспортировать заметки.", () -> {
            try {
                storageService.exportNotes(out, notes);
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        }, () -> {
            if (isShowing()) JOptionPane.showMessageDialog(this, "Цитаты и закладки сохранены.",
                    "Экспорт завершён", JOptionPane.INFORMATION_MESSAGE);
        });
    }

    public void applyTheme(ThemePalette theme) {
        this.currentTheme = theme;
        ModernUiFactory.styleTextField(search, theme);
        ModernUiFactory.styleFlatButton(exportBtn, theme);
        ModernUiFactory.styleComboBox(collectionFilter, theme);
        searchLabel.setForeground(theme.getTextPrimary());
        matches.setForeground(theme.getTextSecondary());
        splitPane.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createEmptyBorder(0, 22, 20, 22),
                FocusCue.border(null, theme.getTextPrimary())));
        if (splitPane.getUI() instanceof BasicSplitPaneUI ui) {
            ui.getDivider().setBackground(theme.getSurface());
            ui.getDivider().setBorder(BorderFactory.createMatteBorder(0, 1, 0, 1, theme.getControlBorder()));
        }
        bookmarkPages.applyTheme(theme);
        highlightPages.applyTheme(theme);
        refreshData();
    }
}
