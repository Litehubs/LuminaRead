package com.luminaread;

import com.luminaread.model.Book;
import com.luminaread.model.Bookmark;
import com.luminaread.service.LibraryStorageService;

import java.nio.file.Files;
import java.nio.file.Path;

/** Writes a profile with the old installer and reopens it with the new installer. */
public final class InstallProfile {
    private static final String BOOK_TEXT = "This book should survive the LuminaRead installer upgrade.";
    private static final String BOOKMARK_LABEL = "Installer upgrade bookmark";
    private static final int TEXT_OFFSET = 15;
    private static final int FONT_SIZE = 29;
    private static final double PROGRESS_PERCENT = 37.5;

    private InstallProfile() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !("seed".equals(args[0]) || "verify".equals(args[0]))) {
            throw new IllegalArgumentException("Usage: InstallProfile seed|verify");
        }

        Path bookId = Path.of(System.getProperty("user.home"), "installer-smoke-book-id");
        LibraryStorageService library = new LibraryStorageService();
        if ("seed".equals(args[0])) {
            seed(library, bookId);
        } else {
            verify(library, bookId);
        }
        System.out.println("PASS installer profile " + args[0]);
    }

    private static void seed(LibraryStorageService library, Path bookId) throws Exception {
        Path source = Files.createTempFile("installer-upgrade-book-", ".txt");
        Book book;
        try {
            Files.writeString(source, BOOK_TEXT);
            book = library.importBookFile(source.toFile(), true);
        } finally {
            Files.deleteIfExists(source);
        }
        Bookmark bookmark = new Bookmark(book.getId(), book.getTitle(), 0, "Chapter", 0, 0,
                BOOKMARK_LABEL, BOOK_TEXT);
        bookmark.setTextOffset(TEXT_OFFSET);
        library.addBookmark(bookmark);
        library.getSettings().setFontSize(FONT_SIZE);
        library.saveState();

        book.setTextOffset(TEXT_OFFSET);
        book.setProgressPercent(PROGRESS_PERCENT);
        library.saveProgress(book);
        library.flushProgress();
        Files.writeString(bookId, book.getId());
    }

    private static void verify(LibraryStorageService library, Path bookId) throws Exception {
        Book book = library.findBook(Files.readString(bookId));
        require(book != null, "The imported book and its ID must survive the upgrade");
        Path copy = Path.of(book.getFilePath()).toRealPath();
        require(copy.startsWith(library.getBooksDir().toRealPath()), "The book must still reside in the profile library");
        require(library.loadBookContent(book).getChapters().get(0).getPlainText().contains(BOOK_TEXT),
                "The imported book must remain readable");
        require(book.getTextOffset() == TEXT_OFFSET && book.getProgressPercent() == PROGRESS_PERCENT,
                "The saved reading position must survive the upgrade");
        require(library.getSettings().getFontSize() == FONT_SIZE, "The font setting must survive the upgrade");
        require(library.getBookmarks(book.getId()).stream().anyMatch(bookmark ->
                BOOKMARK_LABEL.equals(bookmark.getLabel()) && bookmark.getTextOffset() == TEXT_OFFSET),
                "The bookmark must survive the upgrade");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
