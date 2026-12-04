package com.luminaread.service;

import com.luminaread.model.Bookmark;
import com.luminaread.model.Highlight;
import com.luminaread.model.PdfNoteAnchor;
import com.luminaread.model.ReaderSettings;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.abort;

class LibraryBackupTest {
    @TempDir Path home;

    @Test void preservesPdfNoteAnchorsThroughReopenAndBackupRestore() throws Exception {
        Path source = home.resolve("source");
        var library = new LibraryStorageService(source);
        Path pdf = home.resolve("book.pdf");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.addPage(new PDPage());
            document.save(pdf.toFile());
        }
        var book = library.importBookFile(pdf.toFile(), false);
        String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(pdf)));
        double[] boxes = {0.125, 0.25, 0.5, 0.0625, 0.125, 0.375, 0.25, 0.0625};
        var anchor = new PdfNoteAnchor(1, fingerprint, boxes);
        var pdfNote = Highlight.forPdf(book.getId(), book.getTitle(), anchor, "Цитата", "Заметка", "#abc");
        var textNote = new Highlight(book.getId(), book.getTitle(), 0, "Глава", "Текст", "", null);
        textNote.setTextRange(2, 7);
        library.addHighlight(textNote);
        library.addHighlight(pdfNote);

        boxes[0] = 0;
        pdfNote.getPdfAnchor().boxes()[0] = 0;
        var reopened = new LibraryStorageService(source);
        var reloaded = reopened.getHighlights(book.getId());
        assertEquals(anchor, reloaded.get(0).getPdfAnchor());
        assertEquals(0.125, reloaded.get(0).getPdfAnchor().boxes()[0]);
        assertNull(reloaded.get(1).getPdfAnchor());

        Path archive = home.resolve("pdf-notes.zip");
        new LibraryBackup(reopened).exportTo(archive, false);
        Path destination = home.resolve("destination");
        var backup = new LibraryBackup(new LibraryStorageService(destination));
        backup.stageRestore(archive, backup.inspect(archive));

        var restored = new LibraryStorageService(destination);
        var restoredNotes = restored.getHighlights(book.getId());
        assertEquals(pdfNote.getId(), restoredNotes.get(0).getId());
        assertEquals(anchor, restoredNotes.get(0).getPdfAnchor());
        assertEquals("Страница 2", restoredNotes.get(0).getChapterTitle());
        assertEquals("Цитата", restoredNotes.get(0).getSelectedText());
        assertEquals("Заметка", restoredNotes.get(0).getNote());
        assertFalse(restoredNotes.get(0).hasTextRange());
        assertEquals("#aabbcc", restoredNotes.get(0).getColorHex());
        assertNull(restoredNotes.get(1).getPdfAnchor());
        assertEquals(2, restoredNotes.get(1).getTextStart());
        assertEquals(7, restoredNotes.get(1).getTextEnd());

        Path markdown = home.resolve("notes.md");
        restored.exportNotesAndHighlightsToMarkdown(markdown.toFile());
        String exported = Files.readString(markdown);
        assertTrue(exported.contains("— Страница 2"));
        assertTrue(exported.contains("> Цитата"));
        assertTrue(exported.contains("> Заметка"));
    }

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

    @Test void retryValidatesAndPreparesRollbackWithoutChangingTheCurrentCatalog() throws Exception {
        var library = new LibraryStorageService(home);
        var book = library.importBookFile(Files.writeString(home.resolve("book.txt"), "Book").toFile(), false);
        var backup = new LibraryBackup(library);
        var archive = home.resolve("metadata.zip");
        backup.exportTo(archive, false);
        library.toggleFavorite(book.getId());
        var catalog = home.resolve(".luminaread/library_state.bin");
        byte[] original = Files.readAllBytes(catalog);
        Path blocked = Files.createDirectory(home.resolve(".luminaread/library-before-restore.bin"));
        Path keep = Files.createFile(blocked.resolve("keep"));
        backup.stageRestore(archive, backup.inspect(archive));
        assertEquals(new LibraryStorageService.RestoreStatus(true, ""), library.restoreStatus());
        Path staged = home.resolve(".luminaread/library-restore.bin");
        byte[] originalStaging = Files.readAllBytes(staged);

        var reopened = new LibraryStorageService(home);
        assertTrue(reopened.hasRestoreFailure());
        assertTrue(reopened.restoreStatus().pending());
        assertTrue(reopened.restoreStatus().failure().contains("папка"));
        assertTrue(reopened.findBook(book.getId()).isFavorite());
        assertThrows(IOException.class, () -> reopened.retryRestore(() -> false));
        assertThrows(InterruptedIOException.class, () -> reopened.retryRestore(() -> true));
        assertTrue(reopened.hasRestoreFailure());
        assertArrayEquals(originalStaging, Files.readAllBytes(staged));
        assertArrayEquals(original, Files.readAllBytes(catalog));

        Files.delete(keep);
        Files.delete(blocked);
        reopened.retryRestore(() -> false);
        assertEquals(new LibraryStorageService.RestoreStatus(true, ""), reopened.restoreStatus());
        assertTrue(reopened.findBook(book.getId()).isFavorite());
        assertArrayEquals(originalStaging, Files.readAllBytes(staged));
        assertArrayEquals(original, Files.readAllBytes(catalog));
        assertArrayEquals(original, Files.readAllBytes(blocked));

        var restored = new LibraryStorageService(home);
        assertEquals(new LibraryStorageService.RestoreStatus(false, ""), restored.restoreStatus());
        assertFalse(restored.findBook(book.getId()).isFavorite());
    }

    @Test void replacementKeepsThePreviousPlanUntilANewPlanIsReady() throws Exception {
        Path source = Files.writeString(home.resolve("book.txt"), "Book source");
        var library = new LibraryStorageService(home);
        var book = library.importBookFile(source.toFile(), false);
        var backup = new LibraryBackup(library);
        var first = home.resolve("first.zip");
        backup.exportTo(first, true);
        library.toggleFavorite(book.getId());
        var second = home.resolve("second.zip");
        backup.exportTo(second, true);
        library.toggleFavorite(book.getId());
        var secondPreview = backup.inspect(second);

        backup.stageRestore(first, backup.inspect(first));
        Path staged = library.profileDirectory().resolve("library-restore.bin");
        byte[] oldPlan = Files.readAllBytes(staged);
        var oldStagedCatalog = LibraryStorageService.readBackupState(staged, () -> false);
        Path oldRecoveredBook = Path.of(oldStagedCatalog.books.get(0).getFilePath());
        byte[] active = Files.readAllBytes(library.profileDirectory().resolve("library_state.bin"));
        byte[] firstArchive = Files.readAllBytes(first);
        byte[] secondArchive = Files.readAllBytes(second);

        Path broken = Files.writeString(home.resolve("broken.zip"), "Broken archive");
        assertThrows(IOException.class, () -> backup.replaceRestore(broken, secondPreview, () -> false));
        assertThrows(IOException.class, () -> backup.replaceRestore(first, secondPreview, () -> false));
        assertThrows(InterruptedIOException.class, () -> backup.replaceRestore(second, secondPreview, () -> {
            try (var files = Files.list(library.profileDirectory())) {
                return files.anyMatch(path -> path.getFileName().toString().startsWith(".restore-"));
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }));
        assertArrayEquals(oldPlan, Files.readAllBytes(staged));
        assertEquals(new LibraryStorageService.RestoreStatus(true, ""), library.restoreStatus());
        try (var recovered = Files.list(library.getBooksDir())) {
            assertEquals(1, recovered.count());
        }

        backup.replaceRestore(second, secondPreview, () -> false);
        assertArrayEquals(active, Files.readAllBytes(library.profileDirectory().resolve("library_state.bin")));
        assertFalse(library.findBook(book.getId()).isFavorite());
        assertEquals("Book source", Files.readString(source));
        assertEquals("Book source", Files.readString(oldRecoveredBook));
        assertArrayEquals(firstArchive, Files.readAllBytes(first));
        assertArrayEquals(secondArchive, Files.readAllBytes(second));
        assertTrue(new LibraryStorageService(home).findBook(book.getId()).isFavorite());
    }

    @Test void cancelledPlanKeepsTheActiveBookArchiveAndCatalog() throws Exception {
        var library = new LibraryStorageService(home);
        var file = Files.writeString(home.resolve("book.txt"), "Book source");
        var book = library.importBookFile(file.toFile(), false);
        var archive = home.resolve("metadata.zip");
        var backup = new LibraryBackup(library);
        backup.exportTo(archive, false);
        backup.stageRestore(archive, backup.inspect(archive));
        Path marker = library.profileDirectory().resolve("library-restore.bin");
        var staged = LibraryStorageService.readBackupState(marker, () -> false);
        assertEquals(file, Path.of(staged.books.get(0).getFilePath()));
        byte[] archived = Files.readAllBytes(archive);
        Path activePath = library.profileDirectory().resolve("library_state.bin");
        byte[] active = Files.readAllBytes(activePath);

        library.cancelRestore();
        library.cancelRestore();
        assertFalse(Files.exists(marker));
        assertEquals(new LibraryStorageService.RestoreStatus(false, ""), library.restoreStatus());
        assertArrayEquals(active, Files.readAllBytes(activePath));
        assertArrayEquals(archived, Files.readAllBytes(archive));
        assertEquals("Book source", Files.readString(file));
        assertNotNull(new LibraryStorageService(home).findBook(book.getId()));
    }

    @Test void recognizesAStageWrittenWithThePreviousMarkerFormat() throws Exception {
        var library = new LibraryStorageService(home);
        Path source = Files.writeString(home.resolve("book.txt"), "Book source");
        var book = library.importBookFile(source.toFile(), false);
        var staged = library.backupSnapshot(new ReaderSettings(library.getSettings()));
        staged.settingsEmbeddedAuthoritative = true;
        staged.progressGeneration = UUID.randomUUID().toString();
        staged.books.get(0).setFavorite(true);
        library.writeCatalog(library.profileDirectory().resolve("library-restore.bin"), staged, () -> false);

        var restarted = new LibraryStorageService(home);
        assertTrue(restarted.findBook(book.getId()).isFavorite());
        assertFalse(restarted.restoreStatus().pending());
    }

    @Test void invalidMarkerIsReportedAndCancellingASymlinkKeepsItsTarget() throws Exception {
        var library = new LibraryStorageService(home);
        Path marker = library.profileDirectory().resolve("library-restore.bin");
        Path unrelated = Files.writeString(home.resolve("keep.txt"), "Keep this file");
        try {
            Files.createSymbolicLink(marker, unrelated);
        } catch (IOException | UnsupportedOperationException ex) {
            abort("Symbolic links are unavailable");
        }
        var reopened = new LibraryStorageService(home);
        assertTrue(reopened.restoreStatus().pending());
        assertTrue(reopened.hasRestoreFailure());
        assertThrows(IOException.class, () -> reopened.retryRestore(() -> false));

        reopened.cancelRestore();
        assertFalse(Files.isSymbolicLink(marker));
        assertEquals("Keep this file", Files.readString(unrelated));
        assertEquals(new LibraryStorageService.RestoreStatus(false, ""), reopened.restoreStatus());
    }
}
