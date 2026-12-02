package com.luminaread.service;

import com.luminaread.model.BookContent;
import com.luminaread.model.Chapter;
import com.luminaread.parser.BookParser;
import com.luminaread.parser.BookParserRegistry;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class BookImportTest {
    @TempDir Path home;

    @Test void registeredFormatIsAvailableInFolderAndFileSelection() throws Exception {
        var registry = BookParserRegistry.getInstance();
        Path folder = Files.createDirectory(home.resolve("source"));
        File file = Files.writeString(folder.resolve("novel.custom"), "Custom book").toFile();
        BookParser parser = new BookParser() {
            @Override public String getSupportedFormat() { return "CUSTOM"; }

            @Override public BookContent parse(File book) throws Exception {
                String text = Files.readString(book.toPath());
                var content = new BookContent();
                content.setTitle(text);
                content.addChapter(new Chapter(0, "Chapter", "<p>Book</p>", text));
                return content;
            }
        };
        registry.registerParser(parser);
        try {
            assertTrue(BookImport.supports(file));
            var result = new BookImport(new LibraryStorageService(home))
                    .fromFolder(folder, () -> false, ignored -> {});
            assertEquals(List.of("Custom book"), result.books().stream().map(book -> book.getTitle()).toList());
            assertEquals("CUSTOM", result.books().get(0).getFormat());
        } finally {
            registry.unregisterParser(parser);
        }
        assertFalse(BookImport.supports(file));
    }

    @Test void folderImportsSupportedFormatsAtTheirOriginalPaths() throws Exception {
        Path folder = Files.createDirectory(home.resolve("source"));
        var names = List.of("book.RTF", "page.htm", "draft.markdown", "book.fb2.zip");
        Files.writeString(folder.resolve("book.RTF"), "{\\rtf1 A book.}");
        Files.writeString(folder.resolve("page.htm"), "<html><body>A book.</body></html>");
        Files.writeString(folder.resolve("draft.markdown"), "# Book\n\nA chapter.");
        try (var zip = new ZipOutputStream(Files.newOutputStream(folder.resolve("book.fb2.zip")))) {
            zip.putNextEntry(new ZipEntry("book.fb2"));
            zip.write("""
                    <FictionBook><body><section><p>A complete chapter.</p></section></body></FictionBook>
                    """.getBytes(StandardCharsets.UTF_8));
        }
        Files.writeString(folder.resolve("other.json"), "{}");
        Files.createDirectory(folder.resolve("folder.pdf"));
        var library = new LibraryStorageService(home);
        var result = new BookImport(library).fromFolder(folder, () -> false, ignored -> {});
        assertTrue(result.failures().isEmpty(), () -> result.failures().toString());
        assertEquals(4, result.total());
        assertEquals(names.stream().sorted().toList(), result.books().stream()
                .map(book -> Path.of(book.getFilePath()).getFileName().toString()).sorted().toList());
        for (var book : result.books()) {
            assertEquals(folder, Path.of(book.getFilePath()).getParent());
            assertFalse(library.loadBookContent(book).getChapters().isEmpty());
        }
    }

    @Test void renamedDocumentAndTextWithoutAnExtensionArePickedUpByFolderImport() throws Exception {
        Path folder = Files.createDirectory(home.resolve("source"));
        Path renamed = Files.writeString(folder.resolve("chapter.data"),
                "<html><head><title>History</title></head><body><p>Chapter text.</p></body></html>");
        Path pdf = folder.resolve("appendix.data");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(pdf.toFile());
        }
        Path bare = Files.writeString(folder.resolve("journal"), "A separate book.");
        Path utf16 = Files.writeString(folder.resolve("дневник"), "Сегодня я читаю книгу.", StandardCharsets.UTF_16);
        Path image = folder.resolve("image.png");
        assertTrue(ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", image.toFile()));

        assertTrue(BookImport.supports(renamed.toFile()));
        assertTrue(BookImport.supports(pdf.toFile()));
        assertTrue(BookImport.supports(bare.toFile()));
        assertTrue(BookImport.supports(utf16.toFile()));
        assertFalse(BookImport.supports(image.toFile()));
        assertEquals("HTML", BookParserRegistry.getInstance().read(renamed.toFile(), "MD").format());
        assertEquals("PDF", BookParserRegistry.getInstance().read(pdf.toFile(), "MD").format());
        var result = new BookImport(new LibraryStorageService(home))
                .fromFolder(folder, () -> false, ignored -> {});
        assertTrue(result.failures().isEmpty());
        assertEquals(4, result.total());
        assertEquals(List.of("HTML", "PDF", "TXT", "TXT"), result.books().stream().map(book -> book.getFormat()).sorted().toList());
    }

    @Test void directImportRejectsNonTextFilesEvenWhenTheyHaveATextExtension() throws Exception {
        Path image = home.resolve("picture.txt");
        assertTrue(ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", image.toFile()));
        Path binary = home.resolve("input");
        Files.write(binary, new byte[]{0, 3, 5, 6, 0, 12, 31, 0});
        var library = new LibraryStorageService(home);

        for (Path invalid : List.of(image, binary)) {
            assertFalse(BookImport.supports(invalid.toFile()));
            assertThrows(IOException.class, () -> library.importBookFile(invalid.toFile(), true));
            assertFalse(Files.exists(library.getBooksDir().resolve(invalid.getFileName())));
        }
        assertTrue(library.getAllBooks().isEmpty());
    }

    @Test void readsExistingTextEntriesWithLegacyFileExtensions() throws Exception {
        var original = new LibraryStorageService(home);
        Path text = Files.writeString(home.resolve("journal.txt"), "An old chapter.");
        var book = original.importBookFile(text.toFile(), false);
        Path previous = Files.move(text, home.resolve("journal.log"));
        book.setFilePath(previous.toString());
        book.setContentFingerprint(null);
        original.saveState();

        var restarted = new LibraryStorageService(home);
        var restored = restarted.getAllBooks().get(0);
        assertEquals("TXT", restored.getFormat());
        assertTrue(restarted.loadBookContent(restored).getChapters().get(0).getPlainText().contains("An old chapter."));

        Path moved = Files.move(previous, home.resolve("moved.text"));
        restarted.relocateBook(restored, moved, true);
        assertEquals(moved.toRealPath(), Path.of(restored.getFilePath()));

        assertTrue(ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", moved.toFile()));
        assertThrows(IOException.class, () -> new LibraryStorageService(home).loadBookContent(restored));

        Files.writeString(moved, "a".repeat(600) + "\u0000");
        assertThrows(IOException.class, () -> new LibraryStorageService(home).loadBookContent(restored));
    }

    @Test void stopDuringFolderScanPreventsFurtherTraversalAndWrites() throws Exception {
        Path folder = Files.createDirectory(home.resolve("source"));
        for (int i = 0; i < 20; i++) Files.writeString(folder.resolve("book-" + i + ".txt"), "A chapter.");
        var library = new LibraryStorageService(home);
        var checks = new AtomicInteger();
        var result = new BookImport(library).fromFolder(folder, () -> checks.incrementAndGet() >= 4,
                progress -> fail("The import should stop before processing the collected files"));
        assertTrue(result.stopped());
        assertTrue(checks.get() < 10);
        assertTrue(library.getAllBooks().isEmpty());
    }

    @Test void stopAfterCurrentBookLeavesSuccessfulCopyAndSkipsNextFile() throws Exception {
        File first = Files.writeString(home.resolve("first.txt"), "First book.").toFile();
        File second = Files.writeString(home.resolve("second.txt"), "Second book.").toFile();
        var stop = new AtomicBoolean();
        var library = new LibraryStorageService(home);
        var batch = new BookImport((file, copy) -> {
            var book = library.importBookFile(file, copy);
            stop.set(true);
            return book;
        });
        var progress = new ArrayList<BookImport.Progress>();
        var result = batch.fromFiles(List.of(first, second), stop::get, progress::add);
        assertTrue(result.stopped());
        assertEquals(List.of(new BookImport.Progress(0, 2, "first.txt")), progress);
        assertEquals(1, result.books().size());
        assertEquals(library.getBooksDir().resolve("first.txt"), Path.of(result.books().get(0).getFilePath()));
        assertEquals("First book.", Files.readString(Path.of(result.books().get(0).getFilePath())));
        assertFalse(Files.exists(library.getBooksDir().resolve("second.txt")));
        assertEquals(1, new LibraryStorageService(home).getAllBooks().size());
    }

    @Test void aFailedFileReportsItsCauseAndTheNextBookStillImports() throws Exception {
        File missing = home.resolve("missing.txt").toFile();
        File valid = Files.writeString(home.resolve("book.txt"), "A chapter.").toFile();
        var library = new LibraryStorageService(home);
        var result = new BookImport(library).fromFiles(List.of(missing, valid), () -> false, ignored -> {});
        assertFalse(result.stopped());
        assertEquals(2, result.total());
        assertEquals(1, result.books().size());
        assertEquals(1, result.failures().size());
        assertEquals("missing.txt", result.failures().get(0).name());
        assertInstanceOf(IllegalArgumentException.class, result.failures().get(0).cause());
    }
}
