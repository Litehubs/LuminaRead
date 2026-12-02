package com.luminaread.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ZipDirectoryTest {
    @Test void acceptsAnArchiveWithACommentAndEnforcesTheEntryBudget(@TempDir Path directory) throws Exception {
        Path archive = directory.resolve("books.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.setComment("LuminaRead library");
            zip.putNextEntry(new ZipEntry("chapter.txt"));
            zip.write(42);
            zip.closeEntry();
        }
        ZipDirectory.check(archive, 1);
        try (var zip = new ZipFile(archive.toFile())) {
            assertEquals(1, zip.size());
        }
        assertThrows(ZipException.class, () -> ZipDirectory.check(archive, 0));
    }

    @Test void acceptsZip64Metadata(@TempDir Path directory) throws Exception {
        Path archive = directory.resolve("backup.zip");
        try (var zip = FileSystems.newFileSystem(archive, Map.of("create", "true", "forceZIP64End", "true"))) {
            Files.writeString(zip.getPath("/book.txt"), "Example book");
        }
        ZipDirectory.check(archive, 1);
        try (var zip = new ZipFile(archive.toFile())) {
            assertEquals(1, zip.size());
        }
    }
}
