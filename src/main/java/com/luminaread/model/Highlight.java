package com.luminaread.model;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.UUID;

public class Highlight implements Serializable {
    private static final long serialVersionUID = 1L;
    public static final int MAX_PDF_QUOTE_LENGTH = 8_192;
    public static final int MAX_PDF_NOTE_LENGTH = 4_096;
    private static final String DEFAULT_COLOR = "#FDE047";
    private static final java.util.regex.Pattern HEX_COLOR =
            java.util.regex.Pattern.compile("#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6})");
    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.systemDefault());

    private final String id;
    private final String bookId;
    private final String bookTitle;
    private final int chapterIndex;
    private final String chapterTitle;
    private final String selectedText;
    private final PdfNoteAnchor pdfAnchor;
    private int textStart;
    private int textEnd;
    private String note;
    private String colorHex;
    private final long createdAt;

    public Highlight(String bookId, String bookTitle, int chapterIndex, String chapterTitle,
                     String selectedText, String note, String colorHex) {
        this(bookId, bookTitle, chapterIndex, chapterTitle, selectedText, note, colorHex, null);
    }

    public static Highlight forPdf(String bookId, String bookTitle, PdfNoteAnchor anchor,
                                   String selectedText, String note, String colorHex) {
        Objects.requireNonNull(anchor);
        return new Highlight(bookId, bookTitle, anchor.page(), pdfPageTitle(anchor), selectedText, note, colorHex, anchor);
    }

    private Highlight(String bookId, String bookTitle, int chapterIndex, String chapterTitle,
                      String selectedText, String note, String colorHex, PdfNoteAnchor pdfAnchor) {
        this.id = UUID.randomUUID().toString();
        this.bookId = bookId;
        this.bookTitle = bookTitle != null ? bookTitle : "";
        this.chapterIndex = chapterIndex;
        this.chapterTitle = chapterTitle != null ? chapterTitle : ("Глава " + (chapterIndex + 1));
        this.selectedText = selectedText != null ? selectedText.trim() : "";
        this.pdfAnchor = pdfAnchor;
        if (pdfAnchor != null && this.selectedText.length() > MAX_PDF_QUOTE_LENGTH) {
            throw new IllegalArgumentException("Цитата PDF слишком длинная.");
        }
        this.note = normalizeNote(note);
        this.colorHex = normalizeColor(colorHex);
        this.createdAt = System.currentTimeMillis();
    }

    public Highlight(Highlight source) {
        this(source, source.bookId);
    }

    public Highlight(Highlight source, String targetBookId) {
        id = source.id;
        bookId = targetBookId;
        bookTitle = source.bookTitle;
        chapterIndex = source.chapterIndex;
        chapterTitle = source.chapterTitle;
        selectedText = source.selectedText;
        pdfAnchor = source.pdfAnchor;
        textStart = source.textStart;
        textEnd = source.textEnd;
        note = source.note;
        colorHex = source.colorHex;
        createdAt = source.createdAt;
    }

    public String getId() { return id; }
    public String getBookId() { return bookId; }
    public String getBookTitle() { return bookTitle; }
    public int getChapterIndex() { return chapterIndex; }
    public String getChapterTitle() { return chapterTitle; }
    public String getSelectedText() { return selectedText; }
    public PdfNoteAnchor getPdfAnchor() { return pdfAnchor; }
    public boolean hasTextRange() { return textStart > 0 && textEnd > textStart; }
    public int getTextStart() { return textStart - 1; }
    public int getTextEnd() { return textEnd - 1; }

    public void setTextRange(int start, int end) {
        if (pdfAnchor != null) throw new IllegalStateException("Заметка PDF уже привязана к странице.");
        if (start < 0 || end <= start || end == Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid text range");
        textStart = start + 1;
        textEnd = end + 1;
    }

    public String getNote() { return note; }
    public void setNote(String note) { this.note = normalizeNote(note); }
    public String getColorHex() { return normalizeColor(colorHex); }
    public void setColorHex(String colorHex) { this.colorHex = normalizeColor(colorHex); }

    private String normalizeNote(String note) {
        String trimmed = note != null ? note.trim() : "";
        if (pdfAnchor != null && trimmed.length() > MAX_PDF_NOTE_LENGTH) {
            throw new IllegalArgumentException("Заметка PDF слишком длинная.");
        }
        return trimmed;
    }

    private static String pdfPageTitle(PdfNoteAnchor anchor) {
        return "Страница " + (anchor.page() + 1L);
    }

    private void readObject(ObjectInputStream input) throws IOException, ClassNotFoundException {
        input.defaultReadObject();
        if (pdfAnchor != null && (bookTitle == null || chapterIndex != pdfAnchor.page() || !pdfPageTitle(pdfAnchor).equals(chapterTitle)
                || textStart != 0 || textEnd != 0 || selectedText == null || selectedText.length() > MAX_PDF_QUOTE_LENGTH
                || note == null || note.length() > MAX_PDF_NOTE_LENGTH)) {
            throw new InvalidObjectException("Некорректная заметка PDF.");
        }
    }

    private static String normalizeColor(String color) {
        if (color == null || !HEX_COLOR.matcher(color).matches()) return DEFAULT_COLOR;
        if (color.length() == 7) return color;
        StringBuilder expanded = new StringBuilder("#");
        for (int i = 1; i < color.length(); i++) {
            expanded.append(color.charAt(i)).append(color.charAt(i));
        }
        return expanded.toString();
    }
    public long getCreatedAt() { return createdAt; }

    public String getFormattedDate() {
        return FORMATTER.format(Instant.ofEpochMilli(createdAt));
    }
}
