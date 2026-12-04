package com.luminaread.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PdfOcrSourceTest {
    @Test
    void renamedCopySharesFingerprintButChangedContentDoesNot(@TempDir Path directory) throws Exception {
        Path pdf = Files.writeString(directory.resolve("first.pdf"), "first revision");
        PdfOcrSource original = PdfOcrSource.open(pdf);
        String identity = original.fingerprint();
        Path copy = Files.copy(pdf, directory.resolve("copy.pdf"));
        var savedTime = Files.getLastModifiedTime(pdf);

        Files.writeString(pdf, "other revision");
        Files.setLastModifiedTime(pdf, savedTime);

        assertEquals(identity, PdfOcrSource.open(copy).fingerprint());
        assertNotEquals(identity, PdfOcrSource.open(pdf).fingerprint());
        assertThrows(PdfOcrSource.Changed.class, () -> original.verifyForCache(identity));
    }

    @Test
    void changedPdfCannotFinishRecognitionUnderItsOldIdentity(@TempDir Path directory) throws Exception {
        Path pdf = Files.writeString(directory.resolve("scan.pdf"), "initial");
        PdfOcrSource source = PdfOcrSource.open(pdf);

        Files.writeString(pdf, "updated version");

        assertThrows(PdfOcrSource.Changed.class, source::verify);
        assertThrows(PdfOcrSource.Changed.class, source::fingerprint);
    }
}
