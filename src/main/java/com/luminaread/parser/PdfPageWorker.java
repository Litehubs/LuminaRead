package com.luminaread.parser;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Reads page dimensions or renders one page in an expendable process. */
final class PdfPageWorker {
    private static final PdfPages.PageSize DEFAULT_SIZE = new PdfPages.PageSize(
            PDRectangle.LETTER.getWidth(), PDRectangle.LETTER.getHeight());

    private PdfPageWorker() {}

    public static void main(String[] args) throws IOException {
        var source = PdfWorkerProcess.readSource();
        PdfWorkerProcess.checkSource(source);
        try (var document = Loader.loadPDF(source.toFile())) {
            if ("sizes".equals(args[0])) {
                writeSizes(document, Integer.parseInt(args[1]));
            } else {
                if (Boolean.parseBoolean(args[2]) && !document.getCurrentAccessPermission().canExtractContent()) {
                    throw new IOException("Документ ограничивает извлечение текста");
                }
                renderPage(document, Integer.parseInt(args[0]), Integer.parseInt(args[1]));
            }
        }
    }

    private static void writeSizes(PDDocument document, int count) throws IOException {
        if (count < 1 || count > PdfParser.MAX_PAGES || document.getNumberOfPages() != count) {
            throw new IOException("Недопустимое число страниц PDF");
        }
        try (var output = openOutput()) {
            output.writeInt(count);
            int written = 0;
            for (var page : document.getPages()) {
                if (written == count) throw new IOException("Некорректное число страниц PDF");
                var size = pageSize(page);
                output.writeDouble(size.width());
                output.writeDouble(size.height());
                written++;
            }
            if (written != count) throw new IOException("Некорректное число страниц PDF");
        }
    }

    private static PdfPages.PageSize pageSize(PDPage page) {
        try {
            var crop = page.getCropBox();
            int rotation = page.getRotation();
            if (rotation == 90 || rotation == 270) {
                return new PdfPages.PageSize(crop.getHeight(), crop.getWidth());
            }
            return new PdfPages.PageSize(crop.getWidth(), crop.getHeight());
        } catch (RuntimeException ex) {
            // Reserve space even when this page's geometry cannot be read.
            return DEFAULT_SIZE;
        }
    }

    private static void renderPage(PDDocument document, int page, int edge) throws IOException {
        int count = document.getNumberOfPages();
        if (count > PdfParser.MAX_PAGES || page < 0 || page >= count || edge <= 0 || edge > PdfPages.MAX_EDGE) {
            throw new IOException("Недопустимый номер или размер страницы PDF");
        }
        var crop = document.getPage(page).getCropBox();
        float width = crop.getWidth();
        float height = crop.getHeight();
        if (!Float.isFinite(width) || !Float.isFinite(height) || width <= 0 || height <= 0) {
            throw new IOException("Некорректные размеры страницы PDF");
        }
        float scale = Math.min(16, edge / Math.max(width, height));
        var renderer = new PDFRenderer(document);
        renderer.setSubsamplingAllowed(true);
        var image = renderer.renderImage(page, scale, ImageType.RGB);
        if (image.getWidth() > edge || image.getHeight() > edge) {
            throw new IOException("Изображение страницы PDF превысило запрошенный размер");
        }
        try (var output = openOutput()) {
            output.writeInt(image.getWidth());
            output.writeInt(image.getHeight());
            int[] row = new int[image.getWidth()];
            byte[] encoded = new byte[row.length * Integer.BYTES];
            var ints = ByteBuffer.wrap(encoded).asIntBuffer();
            for (int y = 0; y < image.getHeight(); y++) {
                image.getRGB(0, y, row.length, 1, row, 0, row.length);
                ints.rewind().put(row);
                output.write(encoded);
            }
        }
    }

    private static DataOutputStream openOutput() {
        return new DataOutputStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out)));
    }
}
