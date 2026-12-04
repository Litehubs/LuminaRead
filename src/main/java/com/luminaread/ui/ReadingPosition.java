package com.luminaread.ui;

import com.luminaread.model.PdfNoteAnchor;

public record ReadingPosition(int chapterIndex, int pageIndex, int scrollOffset, int textOffset, String bookmarkId,
                              int pdfPage, PdfNoteAnchor pdfAnchor) {
    public ReadingPosition(int chapterIndex, int pageIndex, int scrollOffset, int textOffset, String bookmarkId,
                           int pdfPage) {
        this(chapterIndex, pageIndex, scrollOffset, textOffset, bookmarkId, pdfPage, null);
    }

    public ReadingPosition(int chapterIndex, int pageIndex, int scrollOffset, int textOffset, String bookmarkId) {
        this(chapterIndex, pageIndex, scrollOffset, textOffset, bookmarkId, -1);
    }

    public ReadingPosition(int chapterIndex, int pageIndex, int scrollOffset) {
        this(chapterIndex, pageIndex, scrollOffset, -1, null);
    }

    public static ReadingPosition forPdfNote(PdfNoteAnchor anchor) {
        return new ReadingPosition(0, 0, 0, -1, null, anchor.page(), anchor);
    }
}
