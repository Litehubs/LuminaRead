package com.luminaread.parser;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfOcrTest {
    private static final String TSV_HEADER =
            "level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext";

    @Test void parsesTesseractWordsInLineOrderWithUtf16Ranges() throws Exception {
        String tsv = String.join("\r\n", TSV_HEADER,
                "1\t1\t0\t0\t0\t0\t0\t0\t800\t400\t-1\t",
                "4\t1\t1\t1\t1\t0\t100\t50\t300\t50\t-1\t",
                "5\t1\t1\t1\t1\t1\t100\t50\t200\t50\t99.1\tПривет",
                "5\t1\t1\t1\t1\t2\t325\t50\t80\t50\t99.0\tмир",
                "4\t1\t2\t1\t1\t0\t200\t200\t150\t100\t-1\t",
                "5\t1\t2\t1\t1\t1\t200\t200\t100\t50\t98.9\tHello",
                "5\t1\t2\t1\t1\t2\t320\t200\t30\t50\t97.2\t🌍");

        var page = PdfOcr.parseTesseract(tsv, 800, 400);
        assertEquals("Привет мир\nHello 🌍", page.text());
        assertEquals(List.of("Привет", "мир", "Hello", "🌍"), words(page));
        assertEquals(new PdfTextLayer.Box(0.125, 0.125, 0.25, 0.125), page.ranges().get(0).box());
    }

    @Test void malformedWordIsAnErrorAndEmptyTesseractPageIsValid() throws Exception {
        assertEquals(new PdfTextLayer.Page("", List.of()), PdfOcr.parseTesseract(TSV_HEADER, 800, 400));
        assertThrows(IOException.class, () -> PdfOcr.parseTesseract(TSV_HEADER + "\n5\t1\t0", 800, 400));
    }

    @Test
    @EnabledOnOs(OS.MAC)
    @EnabledIfSystemProperty(named = "luminaread.testVisionOcr", matches = "true")
    void visionRecognizesWordsAndCoordinatesInImageOnlyPdf(@TempDir Path directory) throws Exception {
        Path source = directory.resolve("Скан с пробелами.pdf");
        var image = new BufferedImage(1200, 850, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.setColor(Color.BLACK);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setFont(new Font("Arial", Font.PLAIN, 64));
            graphics.drawString("Привет мир", 100, 175);
            graphics.drawString("Hello world", 250, 475);
        } finally {
            graphics.dispose();
        }

        try (var document = new PDDocument()) {
            var pdfPage = new PDPage(new PDRectangle(600, 425));
            document.addPage(pdfPage);
            try (var stream = new PDPageContentStream(document, pdfPage)) {
                stream.drawImage(LosslessFactory.createFromImage(document, image), 0, 0, 600, 425);
            }
            document.save(source.toFile());
        }

        var page = PdfOcr.recognize(source, 0);
        String text = page.text().toLowerCase(Locale.ROOT);
        assertTrue(text.contains("привет мир"), page.text());
        assertTrue(text.contains("hello world"), page.text());
        var words = words(page).stream().map(word -> word.toLowerCase(Locale.ROOT)).toList();
        var russian = page.ranges().get(words.indexOf("привет")).box();
        var english = page.ranges().get(words.indexOf("hello")).box();
        assertTrue(russian.y() < english.y());
        assertTrue(russian.x() < english.x());
    }

    private static List<String> words(PdfTextLayer.Page page) {
        return page.ranges().stream().map(range -> page.text().substring(range.start(), range.end())).toList();
    }
}
