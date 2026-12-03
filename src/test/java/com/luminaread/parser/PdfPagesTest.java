package com.luminaread.parser;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PdfPagesTest {
    @TempDir Path directory;

    @Test void rendersImageOnlyPagesUsingTheirCropAndRotation() throws Exception {
        Path source = directory.resolve("Скан с пробелами.pdf");
        try (var document = new PDDocument()) {
            addScan(document, Color.RED, 90);
            addScan(document, Color.BLUE, 0);
            document.save(source.toFile());
        }

        var content = new PdfParser(false).parse(source.toFile());
        assertEquals(2, content.getPdfPageCount());
        assertFalse(content.hasPdfText());
        var thumbnail = PdfPages.render(source, 0, 180);
        assertEquals(180, thumbnail.getWidth());
        assertEquals(90, thumbnail.getHeight());
        assertEquals(Color.RED.getRGB(), thumbnail.getRGB(90, 45));

        var page = PdfPages.render(source, 1, 800);
        assertEquals(400, page.getWidth());
        assertEquals(800, page.getHeight());
        assertEquals(Color.BLUE.getRGB(), page.getRGB(200, 400));
        assertThrows(IOException.class, () -> PdfPages.render(source, 2, 180));
    }

    @Test void readsMixedPageSizesWithoutRenderingInPhysicalPageOrder() throws Exception {
        Path source = directory.resolve("Размеры страниц.pdf");
        try (var document = new PDDocument()) {
            var rotated = new PDPage(new PDRectangle(200, 320));
            rotated.setCropBox(new PDRectangle(30, 40, 120, 240));
            rotated.setRotation(270);
            document.addPage(rotated);

            var emptyCrop = new PDPage(new PDRectangle(300, 150));
            emptyCrop.setCropBox(new PDRectangle(20, 20, 0, 100));
            document.addPage(emptyCrop);
            document.addPage(new PDPage(new PDRectangle(440, 300)));
            document.save(source.toFile());
        }

        assertEquals(List.of(new PdfPages.PageSize(240, 120), new PdfPages.PageSize(612, 792),
                new PdfPages.PageSize(440, 300)), PdfPages.sizes(source, 3));
        assertThrows(IOException.class, () -> PdfPages.sizes(source, 2));
        assertThrows(IOException.class, () -> PdfPages.render(source, 1, 180));
    }

    @Test void textRetainsItsPhysicalNumberAfterBlankPages() throws Exception {
        Path source = directory.resolve("numbered.pdf");
        try (var document = new PDDocument()) {
            for (int i = 0; i < 13; i++) document.addPage(new PDPage());
            try (var page = new PDPageContentStream(document, document.getPage(11))) {
                page.beginText();
                page.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 16);
                page.newLineAtOffset(20, 100);
                page.showText("Physical page twelve");
                page.endText();
            }
            document.save(source.toFile());
        }
        var content = new PdfParser(false).parse(source.toFile());
        assertEquals(13, content.getPdfPageCount());
        assertTrue(content.hasPdfText());
        assertEquals(1, content.getChapters().size());
        assertEquals(10, content.getPdfTextPage(0));
        assertEquals(0, content.getPdfTextChapter(11));
        assertTrue(content.getChapters().get(0).getHtmlContent().contains("<h3>Страница 12</h3>"));
    }

    @Test void invalidRequestAndCancellationDoNotStartAProcess() {
        Path missing = directory.resolve("missing.pdf");
        assertThrows(IllegalArgumentException.class, () -> PdfPages.render(missing, -1, 180));
        assertThrows(IllegalArgumentException.class, () -> PdfPages.render(missing, 0, PdfPages.MAX_EDGE + 1));
        assertThrows(IllegalArgumentException.class, () -> PdfPages.sizes(missing, 0));
        assertThrows(IllegalArgumentException.class, () -> PdfPages.sizes(missing, PdfParser.MAX_PAGES + 1));
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> PdfPages.render(missing, 0, 180));
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> PdfPages.sizes(missing, 1));
        } finally {
            Thread.interrupted();
        }
    }

    @Test void aRestrictedPageCanBeViewedButCannotBeRenderedForExtraction() throws Exception {
        Path source = directory.resolve("restricted.pdf");
        try (var document = new PDDocument()) {
            addScan(document, Color.RED, 0);
            var permissions = new AccessPermission();
            permissions.setCanExtractContent(false);
            document.protect(new StandardProtectionPolicy("owner", "", permissions));
            document.save(source.toFile());
        }

        assertEquals(180, PdfPages.render(source, 0, 180).getHeight());
        assertThrows(IOException.class, () -> PdfPages.renderForExtraction(source, 0, 180));
    }

    private static void addScan(PDDocument document, Color color, int rotation) throws IOException {
        var page = new PDPage(new PDRectangle(200, 320));
        page.setCropBox(new PDRectangle(30, 40, 120, 240));
        page.setRotation(rotation);
        document.addPage(page);
        var bitmap = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        var graphics = bitmap.createGraphics();
        try {
            graphics.setColor(color);
            graphics.fillRect(0, 0, 32, 32);
        } finally {
            graphics.dispose();
        }

        try (var stream = new PDPageContentStream(document, page)) {
            stream.drawImage(LosslessFactory.createFromImage(document, bitmap), 30, 40, 120, 240);
        }
    }
}
