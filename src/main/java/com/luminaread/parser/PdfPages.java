package com.luminaread.parser;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Semaphore;

/** Renders one physical PDF page. Call from a worker thread. */
public final class PdfPages {
    public static final int MAX_EDGE = 3072;
    private static final Semaphore RENDER_SLOTS = new Semaphore(2, true);

    private PdfPages() {}

    public static BufferedImage render(Path path, int pageIndex, int maxEdge) throws IOException, InterruptedException {
        if (pageIndex < 0 || pageIndex >= PdfParser.MAX_PAGES || maxEdge <= 0 || maxEdge > MAX_EDGE) {
            throw new IllegalArgumentException("Недопустимый номер или размер страницы PDF");
        }
        RENDER_SLOTS.acquire();
        Path output = null;
        try {
            output = Files.createTempFile("luminaread-pdf-page-", ".rgb");
            long limit = bytes(maxEdge, maxEdge);
            PdfWorkerProcess.run(PdfPageWorker.class, path, output, limit,
                    Duration.ofSeconds(PdfWorkerProcess.WINDOWS ? 75 : 30), Integer.toString(pageIndex),
                    Integer.toString(maxEdge));
            return readImage(output, maxEdge);
        } finally {
            PdfWorkerProcess.deleteTemporaryFile(output);
            RENDER_SLOTS.release();
        }
    }

    private static long bytes(int width, int height) {
        return 2L * Integer.BYTES + (long) width * height * Integer.BYTES;
    }

    private static BufferedImage readImage(Path path, int edge) throws IOException, InterruptedException {
        long length = Files.size(path);
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            int width = input.readInt();
            int height = input.readInt();
            if (width <= 0 || height <= 0 || width > edge || height > edge || length != bytes(width, height)) {
                throw new IOException("Повреждено изображение страницы PDF");
            }
            var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
            byte[] row = new byte[width * Integer.BYTES];
            var ints = ByteBuffer.wrap(row).asIntBuffer();
            for (int y = 0; y < height; y++) {
                if (Thread.interrupted()) throw new InterruptedException();
                input.readFully(row);
                ints.rewind().get(pixels, y * width, width);
            }
            return image;
        }
    }
}
