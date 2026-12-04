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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;

/** Reads page dimensions and renders physical PDF pages. Call from a worker thread. */
public final class PdfPages {
    public static final int MAX_EDGE = 3072;
    public static final long MAX_SOURCE_BYTES = 512L * 1024 * 1024;
    private static final Semaphore WORKER_SLOTS = new Semaphore(2, true);
    private static final Duration WORKER_TIMEOUT = Duration.ofSeconds(PdfWorkerProcess.WINDOWS ? 75 : 30);

    /** Crop box dimensions in PDF units after page rotation. */
    public record PageSize(double width, double height) {
        public PageSize {
            if (!Double.isFinite(width) || !Double.isFinite(height) || width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Некорректные размеры страницы PDF");
            }
        }
    }

    private PdfPages() {}

    /** Returns immutable dimensions in physical-page order, using a letter-size placeholder for an invalid page box. */
    public static List<PageSize> sizes(Path source, int expectedCount) throws IOException, InterruptedException {
        if (expectedCount < 1 || expectedCount > PdfParser.MAX_PAGES) {
            throw new IllegalArgumentException("Недопустимое число страниц PDF");
        }
        WORKER_SLOTS.acquire();
        Path output = null;
        try {
            output = Files.createTempFile("luminaread-pdf-sizes-", ".bin");
            long length = Integer.BYTES + (long) expectedCount * 2 * Double.BYTES;
            PdfWorkerProcess.run(PdfPageWorker.class, source, output, length, WORKER_TIMEOUT,
                    "sizes", Integer.toString(expectedCount));
            return readSizes(output, expectedCount, length);
        } finally {
            PdfWorkerProcess.deleteTemporaryFile(output);
            WORKER_SLOTS.release();
        }
    }

    public static BufferedImage render(Path path, int pageIndex, int maxEdge) throws IOException, InterruptedException {
        return render(path, pageIndex, maxEdge, false);
    }

    static BufferedImage renderForExtraction(Path path, int pageIndex, int maxEdge) throws IOException, InterruptedException {
        return render(path, pageIndex, maxEdge, true);
    }

    private static BufferedImage render(Path path, int pageIndex, int maxEdge, boolean extract)
            throws IOException, InterruptedException {
        if (pageIndex < 0 || pageIndex >= PdfParser.MAX_PAGES || maxEdge <= 0 || maxEdge > MAX_EDGE) {
            throw new IllegalArgumentException("Недопустимый номер или размер страницы PDF");
        }
        WORKER_SLOTS.acquire();
        Path output = null;
        try {
            output = Files.createTempFile("luminaread-pdf-page-", ".rgb");
            long limit = bytes(maxEdge, maxEdge);
            PdfWorkerProcess.run(PdfPageWorker.class, path, output, limit, WORKER_TIMEOUT, Integer.toString(pageIndex),
                    Integer.toString(maxEdge), Boolean.toString(extract));
            return readImage(output, maxEdge);
        } finally {
            PdfWorkerProcess.deleteTemporaryFile(output);
            WORKER_SLOTS.release();
        }
    }

    private static List<PageSize> readSizes(Path path, int count, long length) throws IOException, InterruptedException {
        if (Files.size(path) != length) throw new IOException("Повреждены данные о размерах страниц PDF");
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            if (input.readInt() != count) throw new IOException("Некорректное число размеров страниц PDF");
            var sizes = new ArrayList<PageSize>(count);
            for (int i = 0; i < count; i++) {
                if (Thread.interrupted()) throw new InterruptedException();
                sizes.add(new PageSize(input.readDouble(), input.readDouble()));
            }
            if (input.read() != -1) throw new IOException("Повреждены данные о размерах страниц PDF");
            return List.copyOf(sizes);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Некорректные размеры страниц PDF", ex);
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
