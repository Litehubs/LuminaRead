package com.luminaread.parser;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PdfTextLayerTest {
    @TempDir Path directory;

    @Test void preservesPhysicalPageNumbersAndReadingOrder() throws Exception {
        Path source = directory.resolve("Порядок страниц.pdf");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            var page = new PDPage(new PDRectangle(280, 400));
            document.addPage(page);
            document.addPage(new PDPage(new PDRectangle(450, 160)));
            try (var stream = new PDPageContentStream(document, page)) {
                writeText(stream, helvetica(), 30, 200, "Gamma");
                writeText(stream, helvetica(), 30, 240, "Alpha");
                writeText(stream, helvetica(), 98, 240, "beta");
            }
            document.save(source.toFile());
        }

        var result = PdfTextLayer.read(source, 3);
        assertTrue(result.extractAllowed());
        var pages = result.pages();
        assertEquals(new PdfTextLayer.Page("", List.of()), pages.get(0));
        assertEquals(new PdfTextLayer.Page("", List.of()), pages.get(2));
        var page = pages.get(1);
        assertEquals("Alpha beta\nGamma", page.text());
        assertEquals(List.of(0, 1, 2, 3, 4, 6, 7, 8, 9, 11, 12, 13, 14, 15),
                page.ranges().stream().map(PdfTextLayer.Range::start).toList());
        assertEquals(30.0 / 280, page.ranges().get(0).box().x(), 0.0001);
        assertThrows(UnsupportedOperationException.class, () -> pages.clear());
        assertThrows(UnsupportedOperationException.class, () -> page.ranges().clear());
        assertThrows(IOException.class, () -> PdfTextLayer.read(source, 2));
    }

    @Test void boxesFollowRenderedTextOnCroppedAndRotatedPages() throws Exception {
        Path source = directory.resolve("rotated.pdf");
        try (var document = new PDDocument()) {
            for (int rotation : new int[]{0, 90, 180, 270}) {
                var page = new PDPage(new PDRectangle(230, 320));
                page.setCropBox(new PDRectangle(30, 40, 120, 240));
                page.setRotation(rotation);
                document.addPage(page);
                try (var stream = new PDPageContentStream(document, page)) {
                    writeText(stream, helvetica(), 60, 100, "Hg");
                }
            }
            document.save(source.toFile());
        }

        var pages = PdfTextLayer.read(source, 4).pages();
        for (int pageIndex = 0; pageIndex < pages.size(); pageIndex++) {
            var page = pages.get(pageIndex);
            assertEquals("Hg", page.text());
            assertEquals(2, page.ranges().size());
            var image = PdfPages.render(source, pageIndex, 480);
            int ink = 0;
            int covered = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if ((image.getRGB(x, y) & 0xFF) >= 128) continue;
                    ink++;
                    double fx = (x + 0.5) / image.getWidth();
                    double fy = (y + 0.5) / image.getHeight();
                    if (page.ranges().stream().map(PdfTextLayer.Range::box).anyMatch(box ->
                            fx >= box.x() && fx <= box.x() + box.width()
                                    && fy >= box.y() && fy <= box.y() + box.height())) covered++;
                }
            }
            assertTrue(ink > 0);
            assertTrue(covered >= ink * 0.97, "Ink covered on page " + (pageIndex + 1) + ": " + covered + "/" + ink);
        }
    }

    @Test void mapsLigatureAndSupplementaryCharacterToTheirFullUtf16Ranges() throws Exception {
        Path source = directory.resolve("unicode.pdf");
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            var font = helvetica();
            try (var stream = new PDPageContentStream(document, page)) {
                writeText(stream, font, 40, 140, "ABC");
            }
            // Supply a small portable ToUnicode map so this fixture needs no system font.
            var cmap = new PDStream(document);
            try (var output = cmap.createOutputStream()) {
                output.write("""
                        /CIDInit /ProcSet findresource begin
                        12 dict begin begincmap
                        /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                        /CMapName /TestUnicode def
                        /CMapType 2 def
                        1 begincodespacerange <00> <FF> endcodespacerange
                        3 beginbfchar <41> <042F> <42> <FB01> <43> <D83DDE00> endbfchar
                        endcmap CMapName currentdict /CMap defineresource pop end end
                        """.getBytes(StandardCharsets.US_ASCII));
            }
            font.getCOSObject().setItem(COSName.TO_UNICODE, cmap);
            document.save(source.toFile());
        }

        var page = PdfTextLayer.read(source, 1).pages().get(0);
        assertEquals("Яfi😀", page.text());
        assertEquals(List.of("Я", "fi", "😀"), page.ranges().stream()
                .map(range -> page.text().substring(range.start(), range.end())).toList());
    }

    @Test void preservesThePageListWhenExtractionIsForbidden() throws Exception {
        Path source = directory.resolve("protected.pdf");
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page)) {
                writeText(stream, helvetica(), 40, 140, "Protected text");
            }
            var permission = new AccessPermission();
            permission.setCanExtractContent(false);
            var policy = new StandardProtectionPolicy("owner password", "", permission);
            policy.setEncryptionKeyLength(128);
            document.protect(policy);
            document.save(source.toFile());
        }

        var result = PdfTextLayer.read(source, 1);
        assertFalse(result.extractAllowed());
        assertEquals(List.of(new PdfTextLayer.Page("", List.of())), result.pages());
    }

    private static PDType1Font helvetica() {
        return new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    }

    private static void writeText(PDPageContentStream stream, PDType1Font font, int x, int y, String text)
            throws IOException {
        stream.beginText();
        stream.setFont(font, 24);
        stream.newLineAtOffset(x, y);
        stream.showText(text);
        stream.endText();
    }
}
