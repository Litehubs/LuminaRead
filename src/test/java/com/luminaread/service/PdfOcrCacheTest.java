package com.luminaread.service;

import com.luminaread.parser.PdfTextLayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PdfOcrCacheTest {
    private static final String DOCUMENT = "0".repeat(64);
    private static final String OTHER_DOCUMENT = "1".repeat(64);
    private static final String OLDEST_DOCUMENT = "2".repeat(64);
    private static final PdfTextLayer.Page BLANK = new PdfTextLayer.Page("", List.of());
    private static final PdfTextLayer.Page TEXT = new PdfTextLayer.Page("😀 мир\nPDF", List.of(
            new PdfTextLayer.Range(0, 2, new PdfTextLayer.Box(0.1, 0.2, 0.3, 0.4)),
            new PdfTextLayer.Range(3, 6, new PdfTextLayer.Box(0.4, 0.2, 0.2, 0.4))));

    @TempDir Path temp;

    @Test void persistsExactRangesAndCompletedBlankPagesWithoutCreatingFilesOnAMiss() throws Exception {
        Path root = temp.resolve("ocr");
        var session = new PdfOcrCache(root).open(DOCUMENT, 3);
        assertFalse(Files.exists(root));
        assertEquals(Map.of(), session.load());
        assertFalse(Files.exists(root));
        session.save(0, TEXT);
        session.save(2, BLANK);

        var reopened = new PdfOcrCache(root);
        assertEquals(Map.of(0, TEXT, 2, BLANK), reopened.open(DOCUMENT, 3).load());
        assertEquals(Map.of(), reopened.open(OTHER_DOCUMENT, 3).load());
        assertEquals(Map.of(), reopened.open(DOCUMENT, 2).load());
    }

    @Test void ignoresTruncatedAndMisplacedRecordsWhileKeepingHealthyPages() throws Exception {
        Path root = temp.resolve("ocr");
        var session = new PdfOcrCache(root).open(DOCUMENT, 3);
        session.save(0, TEXT);
        session.save(1, BLANK);
        Files.copy(page(root, DOCUMENT, 3, 0), page(root, DOCUMENT, 3, 2));
        Files.write(page(root, DOCUMENT, 3, 0), new byte[]{1, 2, 3});

        assertEquals(Map.of(1, BLANK), session.load());
        session.save(0, TEXT);
        assertEquals(Map.of(0, TEXT, 1, BLANK), session.load());
    }

    @Test void clearingInvalidatesExistingSessionsAndPreservesUnrelatedFiles() throws Exception {
        Path root = temp.resolve("ocr");
        var store = new PdfOcrCache(root);
        var old = store.open(DOCUMENT, 2);
        old.save(0, TEXT);
        Path other = Files.writeString(root.resolve("keep.txt"), "keep");
        Path scratch = Files.writeString(root.resolve(".luminaread-12345.tmp"), "partial cache data");
        store.clear();
        old.save(1, TEXT);

        var current = store.open(DOCUMENT, 2);
        assertEquals(Map.of(), current.load());
        assertEquals("keep", Files.readString(other));
        assertFalse(Files.exists(scratch));
        current.save(1, BLANK);
        assertEquals(Map.of(1, BLANK), current.load());
        assertEquals(Map.of(), old.load());
    }

    @Test void anInterruptedClearReportsFailureAndCanBeRetried() throws Exception {
        var store = new PdfOcrCache(temp.resolve("ocr"));
        store.open(DOCUMENT, 1).save(0, TEXT);
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, store::clear);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals(Map.of(0, TEXT), store.open(DOCUMENT, 1).load());
        store.clear();
        assertEquals(Map.of(), store.open(DOCUMENT, 1).load());
    }

    @Test void loadsBlankPagesAfterReachingTheDocumentTextLimit() throws Exception {
        var session = new PdfOcrCache(temp.resolve("ocr")).open(DOCUMENT, 6);
        var large = new PdfTextLayer.Page("x".repeat(PdfOcrCache.MAX_TEXT_CHARS / 4), List.of());
        for (int i = 0; i < 4; i++) session.save(i, large);
        session.save(4, TEXT);
        session.save(5, BLANK);

        assertEquals(Map.of(0, large, 1, large, 2, large, 3, large, 5, BLANK), session.load());
    }

    @Test void evictsAnOlderDocumentAsAUnitWhenTheCacheBudgetIsFull() throws Exception {
        Path root = Files.createDirectory(temp.resolve("ocr"));
        Path first = sparse(page(root, OLDEST_DOCUMENT, 2, 0), 55);
        Path second = sparse(page(root, OLDEST_DOCUMENT, 2, 1), 2);
        Path recent = sparse(page(root, OTHER_DOCUMENT, 1, 0), 80);
        Files.setLastModifiedTime(first, FileTime.fromMillis(100));
        Files.setLastModifiedTime(second, FileTime.fromMillis(200));
        Files.setLastModifiedTime(recent, FileTime.fromMillis(300));

        var session = new PdfOcrCache(root).open(DOCUMENT, 1);
        session.save(0, TEXT);
        assertFalse(Files.exists(first));
        assertFalse(Files.exists(second));
        assertTrue(Files.exists(recent));
        assertEquals(Map.of(0, TEXT), session.load());
    }

    @Test void keepsThePreviousPageIfReplacementIsOversizedOrInterrupted() throws Exception {
        var session = new PdfOcrCache(temp.resolve("ocr")).open(DOCUMENT, 1);
        session.save(0, TEXT);
        var oversized = new PdfTextLayer.Page("x".repeat(1024 * 1024), List.of());
        assertThrows(IOException.class, () -> session.save(0, oversized));
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> session.save(0, BLANK));
        } finally {
            Thread.interrupted();
        }
        assertEquals(Map.of(0, TEXT), session.load());
    }

    @Test void neverReadsOrOverwritesLinkedRecords() throws Exception {
        Path root = Files.createDirectory(temp.resolve("ocr"));
        var session = new PdfOcrCache(root).open(DOCUMENT, 2);
        session.save(0, TEXT);
        Path outside = Files.move(page(root, DOCUMENT, 2, 0), temp.resolve("outside.bin"));
        Path link = symlink(page(root, DOCUMENT, 2, 0), outside);
        assertEquals(Map.of(), session.load());
        assertThrows(IOException.class, () -> session.save(0, BLANK));
        new PdfOcrCache(root).clear();
        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.size(outside) > 0);
    }

    @Test void refusesLinkedCacheRootAndProfileParent() throws Exception {
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Path marker = Files.writeString(outside.resolve("marker"), "keep");
        Path link = symlink(temp.resolve("link"), outside);
        for (Path root : List.of(link, link.resolve("ocr"))) {
            var store = new PdfOcrCache(root);
            var session = store.open(DOCUMENT, 1);
            assertThrows(IOException.class, session::load);
            assertThrows(IOException.class, () -> session.save(0, TEXT));
            assertThrows(IOException.class, store::clear);
        }
        assertFalse(Files.exists(outside.resolve("ocr")));
        assertEquals("keep", Files.readString(marker));
    }

    @Test void createsPrivateRecordsAndDirectoryOnPosix() throws Exception {
        assumeTrue(Files.getFileAttributeView(temp, PosixFileAttributeView.class) != null);
        Path root = temp.resolve("ocr");
        new PdfOcrCache(root).open(DOCUMENT, 1).save(0, TEXT);
        assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(root));
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(page(root, DOCUMENT, 1, 0)));
    }

    private static Path page(Path root, String digest, int count, int index) {
        return root.resolve("v1-" + digest + "-" + count + "-" + index + ".bin");
    }

    private static Path sparse(Path file, long mebibytes) throws IOException {
        try (var output = new RandomAccessFile(file.toFile(), "rw")) {
            output.setLength(mebibytes * 1024 * 1024);
        }
        return file;
    }

    private static Path symlink(Path location, Path target) throws IOException {
        try {
            return Files.createSymbolicLink(location, target);
        } catch (IOException | UnsupportedOperationException ex) {
            assumeTrue(false, "Symbolic links unavailable: " + ex.getMessage());
            throw ex;
        }
    }
}
