package com.luminaread.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PdfSourceTest {
    @Test
    void renamedCopySharesFingerprintButChangedContentDoesNot(@TempDir Path directory) throws Exception {
        Path pdf = Files.writeString(directory.resolve("first.pdf"), "first revision");
        PdfSource original = PdfSource.open(pdf);
        String identity = original.fingerprint();
        Path copy = Files.copy(pdf, directory.resolve("copy.pdf"));
        var savedTime = Files.getLastModifiedTime(pdf);

        Files.writeString(pdf, "other revision");
        Files.setLastModifiedTime(pdf, savedTime);

        assertEquals(identity, PdfSource.open(copy).fingerprint());
        assertNotEquals(identity, PdfSource.open(pdf).fingerprint());
        assertThrows(PdfSource.Changed.class, () -> original.verifyForCache(identity));
    }

    @Test
    void changedPdfCannotFinishRecognitionUnderItsOldIdentity(@TempDir Path directory) throws Exception {
        Path pdf = Files.writeString(directory.resolve("scan.pdf"), "initial");
        PdfSource source = PdfSource.open(pdf);

        Files.writeString(pdf, "updated version");

        assertThrows(PdfSource.Changed.class, source::verify);
        assertThrows(PdfSource.Changed.class, source::fingerprint);
    }

    @Test
    void openSessionRejectsNewPageWorkAfterReplacement(@TempDir Path directory) throws Exception {
        Path pdf = Files.writeString(directory.resolve("scan.pdf"), "first version");
        PdfSource.Session session = new PdfSource.Session(pdf);
        String first = session.verify().fingerprint();

        Files.writeString(pdf, "replacement version");

        assertThrows(PdfSource.Changed.class, () -> session.render(0, 180));
        assertThrows(PdfSource.Changed.class, () -> session.sizes(1));
        assertNotEquals(first, new PdfSource.Session(pdf).verify().fingerprint());
    }
}
