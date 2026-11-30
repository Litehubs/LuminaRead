package com.luminaread.ui;

public record ReadingPosition(int chapterIndex, int pageIndex, int scrollOffset, int textOffset, String bookmarkId, int pdfPage) {
    public ReadingPosition(int chapterIndex, int pageIndex, int scrollOffset, int textOffset, String bookmarkId) {
        this(chapterIndex, pageIndex, scrollOffset, textOffset, bookmarkId, -1);
    }

    public ReadingPosition(int chapterIndex, int pageIndex, int scrollOffset) {
        this(chapterIndex, pageIndex, scrollOffset, -1, null);
    }
}
