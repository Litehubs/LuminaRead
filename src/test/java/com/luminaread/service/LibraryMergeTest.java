package com.luminaread.service;

import com.luminaread.model.Book;
import com.luminaread.model.Bookmark;
import com.luminaread.model.Highlight;
import com.luminaread.model.PdfNoteAnchor;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class LibraryMergeTest {
    private static final BooleanSupplier RUN = () -> false;

    @TempDir Path home;

    @Test void importsBooksAndRemapsNotesAndCollectionsWithoutReplacingLocalReadingState() throws Exception {
        var source = new LibraryStorageService(home.resolve("source"));
        Path sourcePdf = home.resolve("source.pdf");
        writePdf(sourcePdf);
        var incomingPdf = source.importBookFile(sourcePdf.toFile(), false);
        var incomingText = addBook(source, "incoming.txt", "A book available only in the archive.");
        incomingText.setTextOffset(19);
        source.saveProgress(incomingText);
        var bookmark = new Bookmark(incomingPdf.getId(), incomingPdf.getTitle(), 0, "Page", 0, 0, "PDF bookmark", "Passage");
        bookmark.setPdfPage(0);
        source.addBookmark(bookmark);
        var anchor = new PdfNoteAnchor(0, BookFingerprint.read(sourcePdf), new double[]{0.1, 0.1, 0.4, 0.05});
        var quote = Highlight.forPdf(incomingPdf.getId(), incomingPdf.getTitle(), anchor, "Passage", "PDF comment", "#abc");
        source.addHighlight(quote);
        source.createCollectionForBook("reading", incomingPdf.getId());
        var newCollection = source.createCollectionForBook("From archive", incomingText.getId());
        source.getSettings().setFontSize(28);
        Path archive = export(source, "merge.zip", true);

        Path targetHome = home.resolve("target");
        var target = new LibraryStorageService(targetHome);
        Path localPdf = Files.copy(sourcePdf, home.resolve("local.pdf"));
        var localCopy = target.importBookFile(localPdf.toFile(), false);
        assertNotEquals(incomingPdf.getId(), localCopy.getId());
        assertEquals(anchor.fingerprint(), localCopy.getContentFingerprint());
        localCopy.setPdfPage(0);
        localCopy.setPdfPageView(true);
        localCopy.setProgressPercent(42);
        target.saveProgress(localCopy);
        target.flushProgress();
        var localOnly = addBook(target, "local.txt", "A book available only in the destination.");
        var settings = target.getSettings();
        settings.setFontSize(22);
        var existing = target.createCollectionForBook("Reading", localOnly.getId());

        var orphanedProgress = new ProgressStore(target.profileDirectory().resolve("progress"));
        orphanedProgress.save(incomingText.getId(), new ProgressStore.Position(0, 0, 0, 80, false, 1, 0, 32, -1, false));
        orphanedProgress.flush();

        var backup = new LibraryBackup(target);
        var preview = backup.inspectMerge(archive, RUN);
        assertEquals(1, preview.summary().addedBooks());
        assertEquals(1, preview.summary().duplicates());
        assertEquals(0, preview.summary().skippedBooks());
        assertEquals(1, preview.summary().addedBookmarks());
        assertEquals(1, preview.summary().addedQuotes());
        assertEquals(1, preview.summary().addedCollections());
        assertEquals(1, preview.summary().updatedCollections());
        assertNull(target.findBook(incomingText.getId()));
        assertTrue(target.getHighlights(null).isEmpty());

        assertEquals(preview.summary(), backup.merge(archive, preview, RUN));
        assertSame(localCopy, target.findBook(localCopy.getId()));
        assertSame(settings, target.getSettings());
        assertFalse(target.restoreStatus().pending());

        var reopened = new LibraryStorageService(targetHome);
        assertEquals(3, reopened.getAllBooks().size());
        assertNotNull(reopened.findBook(localOnly.getId()));
        assertNull(reopened.findBook(incomingPdf.getId()));
        assertEquals(22, reopened.getSettings().getFontSize());
        var reopenedPdf = reopened.findBook(localCopy.getId());
        assertEquals(localPdf, Path.of(reopenedPdf.getFilePath()));
        assertEquals(42, reopenedPdf.getProgressPercent());
        assertTrue(reopenedPdf.isPdfPageView());
        var imported = reopened.findBook(incomingText.getId());
        assertEquals(19, imported.getTextOffset());
        Path importedPath = Path.of(imported.getFilePath());
        assertTrue(importedPath.startsWith(reopened.getBooksDir()));
        assertEquals(Files.readString(Path.of(incomingText.getFilePath())), Files.readString(importedPath));

        var restoredBookmark = reopened.getBookmarks(localCopy.getId()).get(0);
        assertEquals(bookmark.getId(), restoredBookmark.getId());
        assertEquals(bookmark.getCreatedAt(), restoredBookmark.getCreatedAt());
        assertEquals(0, restoredBookmark.getPdfPage());
        var restoredQuote = reopened.getHighlights(localCopy.getId()).get(0);
        assertEquals(quote.getId(), restoredQuote.getId());
        assertEquals(anchor, restoredQuote.getPdfAnchor());
        assertEquals("PDF comment", restoredQuote.getNote());
        assertEquals(Set.of(localOnly.getId(), localCopy.getId()), Set.copyOf(reopened.getCollections().stream()
                .filter(collection -> collection.id().equals(existing.id())).findFirst().orElseThrow().bookIds()));
        assertTrue(reopened.getCollections().contains(newCollection));

        var repeat = new LibraryBackup(reopened);
        var repeatedPreview = repeat.inspectMerge(archive, RUN);
        assertEquals(0, repeatedPreview.summary().addedBooks());
        assertEquals(2, repeatedPreview.summary().duplicates());
        assertEquals(0, repeatedPreview.summary().addedBookmarks());
        assertEquals(0, repeatedPreview.summary().addedQuotes());
        assertEquals(0, repeatedPreview.summary().updatedCollections());
        byte[] before = Files.readAllBytes(catalog(reopened));
        repeat.merge(archive, repeatedPreview, RUN);
        assertArrayEquals(before, Files.readAllBytes(catalog(reopened)));
        assertEquals(1, reopened.getBookmarks(null).size());
        assertEquals(1, reopened.getHighlights(null).size());
    }

    @Test void skipsAnIdConflictAndItsNotesWhenTheLocalBookHasDifferentContent() throws Exception {
        var source = new LibraryStorageService(home.resolve("source"));
        var original = addBook(source, "edition.txt", "The edition from the archive.");
        Path baseline = export(source, "baseline.zip", true);
        Path targetHome = home.resolve("target");
        var restore = new LibraryBackup(new LibraryStorageService(targetHome));
        restore.stageRestore(baseline, restore.inspect(baseline));
        var target = new LibraryStorageService(targetHome);
        var restored = target.findBook(original.getId());
        Path localPath = Path.of(restored.getFilePath());
        Files.writeString(localPath, "The local edition has different text.");
        assertSame(restored, target.importBookFile(localPath.toFile(), false));
        assertNotEquals(original.getContentFingerprint(), restored.getContentFingerprint());
        source.addBookmark(new Bookmark(original.getId(), original.getTitle(), 0, "Chapter", 0, 0, "Old edition", ""));
        Path archive = export(source, "conflict.zip", true);

        var backup = new LibraryBackup(target);
        var preview = backup.inspectMerge(archive, RUN);
        assertEquals(0, preview.summary().addedBooks());
        assertEquals(0, preview.summary().duplicates());
        assertEquals(1, preview.summary().skippedBooks());
        assertEquals(1, preview.summary().skippedNotes());
        byte[] before = Files.readAllBytes(catalog(target));
        backup.merge(archive, preview, RUN);
        assertArrayEquals(before, Files.readAllBytes(catalog(target)));
        assertTrue(target.getBookmarks(null).isEmpty());
        assertEquals("The local edition has different text.", Files.readString(localPath));
    }

    @Test void asksForANewPreviewWhenADestinationChangeAffectsThePlan() throws Exception {
        var source = new LibraryStorageService(home.resolve("source"));
        var original = addBook(source, "book.txt", "Text already imported after the preview.");
        Path archive = export(source, "stale.zip", true);
        var target = new LibraryStorageService(home.resolve("target"));
        var backup = new LibraryBackup(target);
        var preview = backup.inspectMerge(archive, RUN);
        assertEquals(1, preview.summary().addedBooks());

        var local = target.importBookFile(Path.of(original.getFilePath()).toFile(), false);
        byte[] before = Files.readAllBytes(catalog(target));
        assertThrows(IOException.class, () -> backup.merge(archive, preview, RUN));
        assertArrayEquals(before, Files.readAllBytes(catalog(target)));
        assertEquals(List.of(local), target.getAllBooks());
        assertEquals(1, backup.inspectMerge(archive, RUN).summary().duplicates());
        assertNoImportedFiles(target);
    }

    @Test void rejectsAnArchiveReplacedAfterPreview() throws Exception {
        var source = new LibraryStorageService(home.resolve("source"));
        addBook(source, "first.txt", "The first archive.");
        Path archive = export(source, "first.zip", true);
        var target = new LibraryStorageService(home.resolve("target"));
        var backup = new LibraryBackup(target);
        var preview = backup.inspectMerge(archive, RUN);

        addBook(source, "second.txt", "A different book added to the replacement.");
        Files.move(export(source, "replacement.zip", true), archive,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        assertThrows(IOException.class, () -> backup.merge(archive, preview, RUN));
        assertTrue(target.getAllBooks().isEmpty());
        assertNoImportedFiles(target);
    }

    @Test void preservesMetadataForAFileMissingFromTheArchive() throws Exception {
        var source = new LibraryStorageService(home.resolve("source"));
        var original = addBook(source, "metadata.txt", "A book excluded from the archive files.");
        Path archive = export(source, "metadata.zip", false);
        Path targetHome = home.resolve("target");
        var target = new LibraryStorageService(targetHome);
        var backup = new LibraryBackup(target);
        var preview = backup.inspectMerge(archive, RUN);
        assertEquals(1, preview.summary().addedBooks());
        assertEquals(1, preview.summary().missingFiles());
        backup.merge(archive, preview, RUN);

        var reopened = new LibraryStorageService(targetHome);
        var entry = reopened.findBook(original.getId());
        assertTrue(Path.of(entry.getFilePath()).startsWith(reopened.getBooksDir()));
        assertThrows(BookFileMissingException.class, () -> reopened.loadBookContent(entry));
        reopened.relocateBook(entry, Path.of(original.getFilePath()));
        assertEquals(Path.of(original.getFilePath()).toRealPath(), Path.of(entry.getFilePath()));
    }

    @Test void fullArchiveRecoversTheFileAfterImportingMetadataOnly() throws Exception {
        var source = new LibraryStorageService(home.resolve("source"));
        var original = addBook(source, "recover.txt", "The complete copy makes this book readable.");
        Path metadata = export(source, "metadata-only.zip", false);
        Path full = export(source, "complete.zip", true);
        Path targetHome = home.resolve("target");
        var target = new LibraryStorageService(targetHome);
        var backup = new LibraryBackup(target);
        backup.merge(metadata, backup.inspectMerge(metadata, RUN), RUN);
        var local = target.findBook(original.getId());
        local.setTextOffset(6);
        target.saveProgress(local);

        var preview = backup.inspectMerge(full, RUN);
        assertEquals(1, preview.summary().duplicates());
        assertEquals(1, preview.summary().recoveredFiles());
        assertEquals(0, preview.summary().addedBooks());
        backup.merge(full, preview, RUN);

        assertSame(local, target.findBook(original.getId()));
        var reopened = new LibraryStorageService(targetHome);
        var book = reopened.findBook(original.getId());
        assertEquals(6, book.getTextOffset());
        assertEquals("The complete copy makes this book readable.", Files.readString(Path.of(book.getFilePath())));
        assertEquals(0, new LibraryBackup(reopened).inspectMerge(full, RUN).summary().recoveredFiles());
    }

    @Test void externallyEditedFileDoesNotMatchAnOutdatedFingerprint() throws Exception {
        var source = new LibraryStorageService(home.resolve("source"));
        var original = addBook(source, "shared.txt", "Shared original edition.");
        var target = new LibraryStorageService(home.resolve("target"));
        Path localPath = Files.copy(Path.of(original.getFilePath()), home.resolve("local-edition.txt"));
        var local = target.importBookFile(localPath.toFile(), false);
        assertEquals(original.getContentFingerprint(), local.getContentFingerprint());
        Files.writeString(Path.of(original.getFilePath()), "A newer edition was saved outside the reader.");
        source.addBookmark(new Bookmark(original.getId(), original.getTitle(), 0, "Chapter", 0, 0, "Original note", ""));
        Path archive = export(source, "edited.zip", true);

        var backup = new LibraryBackup(target);
        var preview = backup.inspectMerge(archive, RUN);
        assertEquals(1, preview.summary().skippedBooks());
        assertEquals(0, preview.summary().duplicates());
        assertEquals(1, preview.summary().skippedNotes());
        backup.merge(archive, preview, RUN);

        assertEquals(List.of(local), target.getAllBooks());
        assertTrue(target.getBookmarks(null).isEmpty());
        assertEquals("Shared original edition.", Files.readString(localPath));
    }

    @Test void cancelledOrFailedCommitLeavesTheCatalogAndBookFilesIntact() throws Exception {
        var source = new LibraryStorageService(home.resolve("source"));
        var incoming = addBook(source, "incoming.txt", "Content of a file staged for import.");
        Path archive = export(source, "retry.zip", true);
        Path targetHome = home.resolve("target");
        var target = new FailingLibrary(targetHome);
        var local = addBook(target, "existing.txt", "Content of the existing local book.");
        byte[] before = Files.readAllBytes(catalog(target));
        var backup = new LibraryBackup(target);
        var preview = backup.inspectMerge(archive, RUN);

        assertThrows(InterruptedIOException.class, () -> backup.merge(archive, preview, () -> hasStagedFile(target)));
        assertArrayEquals(before, Files.readAllBytes(catalog(target)));
        assertEquals(List.of(local), target.getAllBooks());
        assertNoImportedFiles(target);

        target.failWrites = true;
        var failure = assertThrows(IOException.class, () -> backup.merge(archive, preview, RUN));
        assertEquals("Simulated catalog write failure", failure.getMessage());
        assertArrayEquals(before, Files.readAllBytes(catalog(target)));
        assertEquals(List.of(local), target.getAllBooks());
        assertNoImportedFiles(target);

        target.failWrites = false;
        backup.merge(archive, preview, RUN);
        var reopened = new LibraryStorageService(targetHome);
        assertNotNull(reopened.findBook(local.getId()));
        assertTrue(Files.isRegularFile(Path.of(reopened.findBook(incoming.getId()).getFilePath())));
    }

    private Book addBook(LibraryStorageService library, String fileName, String text) throws Exception {
        Path file = Files.writeString(home.resolve(fileName), text);
        return library.importBookFile(file.toFile(), false);
    }

    private Path export(LibraryStorageService library, String fileName, boolean includeFiles) throws IOException {
        Path archive = home.resolve(fileName);
        new LibraryBackup(library).exportTo(archive, includeFiles);
        return archive;
    }

    private static Path catalog(LibraryStorageService library) {
        return library.profileDirectory().resolve("library_state.bin");
    }

    private static boolean hasStagedFile(LibraryStorageService library) {
        try (var files = Files.walk(library.getBooksDir())) {
            return files.anyMatch(Files::isRegularFile);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static void assertNoImportedFiles(LibraryStorageService library) throws IOException {
        try (var files = Files.list(library.getBooksDir())) {
            assertEquals(0, files.count());
        }
    }

    private static void writePdf(Path path) throws IOException {
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 16);
                stream.newLineAtOffset(45, 700);
                stream.showText("A PDF passage with text to quote.");
                stream.endText();
            }
            document.save(path.toFile());
        }
    }

    private static final class FailingLibrary extends LibraryStorageService {
        boolean failWrites;

        FailingLibrary(Path profile) {
            super(profile);
        }

        @Override void writeCatalog(Path target, PersistentState catalog, BooleanSupplier cancelled) throws IOException {
            if (failWrites) throw new IOException("Simulated catalog write failure");
            super.writeCatalog(target, catalog, cancelled);
        }
    }
}
