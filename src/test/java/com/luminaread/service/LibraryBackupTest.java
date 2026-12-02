package com.luminaread.service;

import com.luminaread.model.Bookmark;
import com.luminaread.model.Highlight;
import com.luminaread.model.ReaderSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class LibraryBackupTest {
    @TempDir Path home;

    @Test void movesBooksAndTheirReadingDataToAnotherProfile() throws Exception {
        var original = new LibraryStorageService(home.resolve("original"));
        Path file = Files.writeString(home.resolve("novel.txt"), "Title: Novel\n\nThis is the novel.");
        var book = original.importBookFile(file.toFile(), false);
        String id = book.getId();
        var bookmark = new Bookmark(id, "Novel", 0, "Chapter", 0, 12, "Bookmark", "novel");
        var quote = new Highlight(id, "Novel", 0, "Chapter", "This is the novel.", "Note", null);
        original.addBookmark(bookmark);
        original.addHighlight(quote);
        original.toggleFavorite(id);
        original.getSettings().setFontSize(26);
        book.setScrollOffset(35);
        book.setTextOffset(5);
        book.setProgressPercent(24);
        original.saveProgress(book);

        Path archive = home.resolve("library.zip");
        assertEquals(new LibraryBackup.Summary(1, 1, 1, 1), new LibraryBackup(original).exportTo(archive, true));
        Files.delete(file);

        Path destination = home.resolve("destination");
        var current = new LibraryStorageService(destination);
        var oldFile = Files.writeString(home.resolve("old.txt"), "Book from the destination profile.");
        current.importBookFile(oldFile.toFile(), false);
        Path catalog = destination.resolve(".luminaread/library_state.bin");
        byte[] oldLibrary = Files.readAllBytes(catalog);
        var backup = new LibraryBackup(current);
        var preview = backup.inspect(archive);
        assertEquals(new LibraryBackup.Summary(1, 1, 1, 1), preview.summary());
        backup.stageRestore(archive, preview);
        assertArrayEquals(oldLibrary, Files.readAllBytes(catalog));
        assertEquals("old", current.getAllBooks().get(0).getTitle());

        var restarted = new LibraryStorageService(destination);
        assertEquals(1, restarted.getAllBooks().size());
        var restored = restarted.getAllBooks().get(0);
        assertEquals(id, restored.getId());
        assertEquals(35, restored.getScrollOffset());
        assertEquals(5, restored.getTextOffset());
        assertEquals(24, restored.getProgressPercent());
        assertTrue(restored.isFavorite());
        assertEquals(bookmark.getId(), restarted.getBookmarks(id).get(0).getId());
        assertEquals(quote.getId(), restarted.getHighlights(id).get(0).getId());
        assertEquals(26, restarted.getSettings().getFontSize());
        assertTrue(Path.of(restored.getFilePath()).startsWith(restarted.getBooksDir()));
        assertTrue(restarted.loadBookContent(restored).getChapters().get(0).getPlainText().contains("This is the novel."));
        assertArrayEquals(oldLibrary, Files.readAllBytes(destination.resolve(".luminaread/library-before-restore.bin")));
        assertTrue(Files.exists(oldFile));
    }

    @Test void restoringOlderCopyBeatsStaleCheckpointsAndRetainsTheKnownLocalFile() throws Exception {
        var library = new LibraryStorageService(home);
        var file = Files.writeString(home.resolve("book.txt"), "Book");
        var book = library.importBookFile(file.toFile(), false);
        var backup = new LibraryBackup(library);
        var archive = home.resolve("metadata.zip");
        book.setTextOffset(20);
        library.saveProgress(book);
        backup.exportTo(archive, false);
        book.setTextOffset(70);
        library.saveProgress(book);
        library.flushProgress();

        var preview = backup.inspect(archive);
        assertEquals(0, preview.summary().files());
        backup.stageRestore(archive, preview);
        assertEquals(70, book.getTextOffset());

        var restored = new LibraryStorageService(home);
        var entry = restored.getAllBooks().get(0);
        assertEquals(20, entry.getTextOffset());
        assertEquals(file, Path.of(entry.getFilePath()));
        entry.setTextOffset(25);
        restored.saveProgress(entry);
        restored.flushProgress();
        assertEquals(25, new LibraryStorageService(home).getAllBooks().get(0).getTextOffset());
    }

    @Test void archiveUsesThePublishedPositionEvenWhileTheViewportMoves() throws Exception {
        var library = new LibraryStorageService(home.resolve("source"));
        var file = Files.writeString(home.resolve("book.txt"), "A readable example.");
        var book = library.importBookFile(file.toFile(), false);
        book.setCurrentChapterIndex(3);
        book.setCurrentPageInChapter(4);
        book.setScrollOffset(75);
        book.setTextOffset(180);
        library.saveProgress(book);

        book.setCurrentChapterIndex(9);
        book.setScrollOffset(0);
        var archive = home.resolve("checkpoint.zip");
        new LibraryBackup(library).exportTo(archive, true);

        Path fresh = home.resolve("fresh");
        var restore = new LibraryBackup(new LibraryStorageService(fresh));
        restore.stageRestore(archive, restore.inspect(archive));
        var restored = new LibraryStorageService(fresh).findBook(book.getId());
        assertEquals(3, restored.getCurrentChapterIndex());
        assertEquals(4, restored.getCurrentPageInChapter());
        assertEquals(75, restored.getScrollOffset());
        assertEquals(180, restored.getTextOffset());
    }

    @Test void cancelledExportDoesNotPublishAnIncompleteArchive() throws Exception {
        var library = new LibraryStorageService(home);
        var file = Files.writeString(home.resolve("book.txt"), "A readable example.");
        library.importBookFile(file.toFile(), false);
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        Path archive = home.resolve("cancelled.zip");

        assertThrows(java.io.InterruptedIOException.class,
                () -> new LibraryBackup(library).exportTo(archive, true, cancelled::get, percent -> cancelled.set(true)));
        assertFalse(Files.exists(archive));
        try (var files = Files.list(home)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".luminaread-backup-")));
        }
    }

    @Test void exportSerializesADetachedCatalogWithoutHoldingTheLibraryWriter() throws Exception {
        var library = new LibraryStorageService(home.resolve("source"));
        var file = Files.writeString(home.resolve("book.txt"), "A readable example.");
        var book = library.importBookFile(file.toFile(), false);
        book.setCoverImage(new byte[]{1, 2, 3});
        var bookmark = new Bookmark(book.getId(), "Book", 0, "Chapter", 0, 10, "Bookmark", "");
        var quote = new Highlight(book.getId(), "Book", 0, "Chapter", "Example", "Before export", null);
        library.addBookmark(bookmark);
        library.addHighlight(quote);
        library.getSettings().setFontSize(26);
        library.getSettings().setCharsPerPage(1800);
        library.getSettings().addCustomOpdsCatalog("https://example.org/feed");
        var settings = new ReaderSettings(library.getSettings());

        Path archive = home.resolve("detached.zip");
        var writing = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var checks = new AtomicInteger();
        var executor = Executors.newSingleThreadExecutor();
        try {
            var exported = executor.submit(() -> new LibraryBackup(library).exportTo(archive, false, settings, () -> {
                if (checks.incrementAndGet() == 2) {
                    writing.countDown();
                    try {
                        if (!resume.await(10, TimeUnit.SECONDS)) throw new AssertionError("Catalog writer was not released");
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return true;
                    }
                }
                return false;
            }, ignored -> {}));
            assertTrue(writing.await(5, TimeUnit.SECONDS));
            assertFalse(exported.isDone());

            library.writeAsync(() -> library.migrateBookmark(bookmark.getId(), 25)).get(5, TimeUnit.SECONDS);
            assertEquals(25, bookmark.getTextOffset());
            quote.setNote("After export");
            book.getCoverImage()[0] = 99;
            library.getSettings().setFontSize(30);
            library.getSettings().getOpdsConfig().removeCatalog("https://example.org/feed");
            resume.countDown();
            assertEquals(new LibraryBackup.Summary(1, 1, 1, 0), exported.get(5, TimeUnit.SECONDS));
        } finally {
            resume.countDown();
            executor.shutdownNow();
        }

        Path destination = home.resolve("restored");
        var backup = new LibraryBackup(new LibraryStorageService(destination));
        backup.stageRestore(archive, backup.inspect(archive));
        var restored = new LibraryStorageService(destination);
        assertArrayEquals(new byte[]{1, 2, 3}, restored.findBook(book.getId()).getCoverImage());
        assertEquals(-1, restored.getBookmarks(book.getId()).get(0).getTextOffset());
        assertEquals("Before export", restored.getHighlights(book.getId()).get(0).getNote());
        assertEquals(26, restored.getSettings().getFontSize());
        assertEquals(1800, restored.getSettings().getCharsPerPage());
        assertTrue(restored.getSettings().getCustomOpdsCatalogs().contains("https://example.org/feed"));
    }

    @Test void metadataOnlyCopyUsesRelocationForFilesMissingInTheNewProfile() throws Exception {
        var library = new LibraryStorageService(home.resolve("source"));
        var file = Files.writeString(home.resolve("book.txt"), "Book");
        var book = library.importBookFile(file.toFile(), false);
        var archive = home.resolve("metadata.zip");
        new LibraryBackup(library).exportTo(archive, false);

        Path target = home.resolve("target");
        var backup = new LibraryBackup(new LibraryStorageService(target));
        backup.stageRestore(archive, backup.inspect(archive));
        var restored = new LibraryStorageService(target);
        var entry = restored.getAllBooks().get(0);
        assertEquals(book.getId(), entry.getId());
        assertThrows(BookFileMissingException.class, () -> restored.loadBookContent(entry));
        restored.relocateBook(entry, file);
        assertEquals(file.toRealPath(), Path.of(entry.getFilePath()));
    }

    @Test void cancellingRestoreDuringCatalogWriteCleansUpAndAllowsRetry() throws Exception {
        var library = new LibraryStorageService(home.resolve("source"));
        Path file = Files.writeString(home.resolve("book.txt"), "The book to restore.");
        library.importBookFile(file.toFile(), false);
        Path archive = home.resolve("restore.zip");
        new LibraryBackup(library).exportTo(archive, true);

        var destination = new LibraryStorageService(home.resolve("destination"));
        var backup = new LibraryBackup(destination);
        var preview = backup.inspect(archive);
        assertThrows(InterruptedIOException.class, () -> backup.stageRestore(archive, preview, () -> {
            try (var files = Files.list(destination.profileDirectory())) {
                return files.anyMatch(path -> path.getFileName().toString().startsWith(".luminaread-"));
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }));
        assertFalse(Files.exists(destination.profileDirectory().resolve("library-restore.bin")));
        try (var files = Files.list(destination.getBooksDir())) {
            assertEquals(0L, files.count());
        }

        backup.stageRestore(archive, preview);
        assertThrows(IOException.class, () -> backup.stageRestore(archive, preview));
        try (var files = Files.list(destination.getBooksDir())) {
            assertEquals(1L, files.count());
        }
        assertEquals(1, new LibraryStorageService(home.resolve("destination")).getAllBooks().size());
    }

    @Test void mismatchedPreviewAndInvalidArchiveDoNotStageAReplacement() throws Exception {
        var library = new LibraryStorageService(home);
        var file = Files.writeString(home.resolve("book.txt"), "Book");
        var book = library.importBookFile(file.toFile(), false);
        var backup = new LibraryBackup(library);
        var archive = home.resolve("first.zip");
        backup.exportTo(archive, false);
        var preview = backup.inspect(archive);
        assertThrows(IOException.class, () -> backup.exportTo(archive, true));
        assertEquals(preview, backup.inspect(archive));

        book.setTextOffset(5);
        library.saveProgress(book);
        var different = home.resolve("second.zip");
        backup.exportTo(different, false);
        assertThrows(IOException.class, () -> backup.stageRestore(different, preview));
        Path damaged = Files.writeString(home.resolve("broken.zip"), "This is not a backup.");
        assertThrows(IOException.class, () -> backup.inspect(damaged));
        assertFalse(Files.exists(home.resolve(".luminaread/library-restore.bin")));
        assertEquals(book.getId(), new LibraryStorageService(home).getAllBooks().get(0).getId());
    }

    @Test void aBlockedRestoreLeavesTheCurrentCatalogReadable() throws Exception {
        var library = new LibraryStorageService(home);
        library.importBookFile(Files.writeString(home.resolve("book.txt"), "Book").toFile(), false);
        var backup = new LibraryBackup(library);
        var archive = home.resolve("metadata.zip");
        backup.exportTo(archive, false);
        var catalog = home.resolve(".luminaread/library_state.bin");
        byte[] original = Files.readAllBytes(catalog);
        Path blocked = Files.createDirectory(home.resolve(".luminaread/library-before-restore.bin"));
        Files.createFile(blocked.resolve("keep"));
        backup.stageRestore(archive, backup.inspect(archive));
        var reopened = new LibraryStorageService(home);
        assertTrue(reopened.hasRestoreFailure());
        assertEquals(1, reopened.getAllBooks().size());
        assertArrayEquals(original, Files.readAllBytes(catalog));
        assertTrue(Files.exists(home.resolve(".luminaread/library-restore.bin")));
    }
}
