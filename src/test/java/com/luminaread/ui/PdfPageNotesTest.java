package com.luminaread.ui;

import com.luminaread.model.Highlight;
import com.luminaread.parser.PdfTextLayer.Box;
import com.luminaread.parser.PdfTextLayer.Page;
import com.luminaread.parser.PdfTextLayer.Range;
import com.luminaread.service.PdfSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfPageNotesTest {
    @Test
    void joinsNearbyGlyphsButKeepsTheNextLineSeparate() {
        var page = new Page("Ab\nC", List.of(
                new Range(0, 1, new Box(.10, .20, .02, .04)),
                new Range(1, 2, new Box(.12, .20, .02, .04)),
                new Range(3, 4, new Box(.10, .25, .02, .04))));

        var anchor = PdfPageNotes.anchor(4, "a".repeat(64), page, new PdfTextSelection.Range(0, 4));

        assertEquals(4, anchor.page());
        assertEquals(8, anchor.boxes().length);
        assertEquals(.04, anchor.boxes()[2], .00001);
        assertEquals(.25, anchor.boxes()[5], .00001);
    }

    @Test
    void aReplacedPdfDoesNotRevealAnOldNote(@TempDir Path directory) throws Exception {
        Path file = Files.writeString(directory.resolve("scan.pdf"), "first version");
        String first = PdfSource.open(file).fingerprint();
        var page = new Page("saved", List.of(new Range(0, 5, new Box(.2, .7, .1, .03))));
        var anchor = PdfPageNotes.anchor(0, first, page, new PdfTextSelection.Range(0, 5));
        var note = Highlight.forPdf("book", "Book", anchor, "saved", "", "#86EFAC");
        Files.writeString(file, "second version");
        assertNotEquals(first, PdfSource.open(file).fingerprint());

        var finished = new CountDownLatch(1);
        var destinations = new java.util.ArrayList<Integer>();
        var statuses = new java.util.ArrayList<String>();
        var layer = new PdfPageNotes(() -> {}, (index, box) -> destinations.add(index), message -> {
            statuses.add(message);
            finished.countDown();
        });
        SwingUtilities.invokeAndWait(() -> {
            layer.open(new PdfSource.Session(file), 1);
            layer.show(List.of(note), anchor);
        });
        try {
            assertTrue(finished.await(10, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(List.of("Выделение сохранено для другой версии PDF."), statuses);
                assertTrue(destinations.isEmpty());
            });
        } finally {
            SwingUtilities.invokeAndWait(layer::close);
        }
    }
}
