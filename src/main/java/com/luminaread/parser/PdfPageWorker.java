package com.luminaread.parser;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Decodes a PDF in an expendable process and writes a bounded RGB raster. */
final class PdfPageWorker {
    private PdfPageWorker() {}

    public static void main(String[] args) throws IOException {
        var source = PdfWorkerProcess.readSource();
        int page = Integer.parseInt(args[0]);
        int edge = Integer.parseInt(args[1]);
        PdfWorkerProcess.checkSource(source);
        try (var document = Loader.loadPDF(source.toFile())) {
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
            try (var output = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out)))) {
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
    }
}
