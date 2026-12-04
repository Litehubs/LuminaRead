package com.luminaread.parser;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Semaphore;

/** Reads searchable text and selection geometry for physical PDF pages. Call from a worker thread. */
public final class PdfTextLayer {
    static final int MAX_RANGES = 2_000_000;
    private static final int DOCUMENT_HEADER_BYTES = Integer.BYTES + Byte.BYTES;
    private static final int PAGE_HEADER_BYTES = 2 * Integer.BYTES;
    private static final int RANGE_BYTES = 2 * Integer.BYTES + 4 * Float.BYTES;
    private static final Semaphore WORKER_SLOT = new Semaphore(1, true);
    private static final Duration WORKER_TIMEOUT = Duration.ofSeconds(PdfWorkerProcess.WINDOWS ? 75 : 30);

    /** A rectangle as fractions of the rendered crop, measured from its top-left corner. */
    public record Box(double x, double y, double width, double height) {
        public Box {
            if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0 || y < 0
                    || !(width > 0) || !(height > 0) || x + width > 1 || y + height > 1) {
                throw new IllegalArgumentException("Некорректная область текста PDF");
            }
        }
    }

    /** A range of UTF-16 offsets in the page text, including start and excluding end. */
    public record Range(int start, int end, Box box) {
        public Range {
            if (start < 0 || end <= start) throw new IllegalArgumentException("Некорректный диапазон текста PDF");
            Objects.requireNonNull(box);
        }
    }

    /** Extracted text and its ordered, non-overlapping ranges. Inserted separators have no range. */
    public record Page(String text, List<Range> ranges) {
        public Page {
            Objects.requireNonNull(text);
            ranges = List.copyOf(ranges);
            int previousEnd = 0;
            for (var range : ranges) {
                if (range.start() < previousEnd || range.end() > text.length()) {
                    throw new IllegalArgumentException("Некорректные диапазоны текста страницы PDF");
                }
                previousEnd = range.end();
            }
        }
    }

    /** Text extraction permission and pages in physical order. */
    public record Document(boolean extractAllowed, List<Page> pages) {
        public Document {
            pages = List.copyOf(pages);
        }
    }

    private PdfTextLayer() {}

    /** Returns immutable results in physical page order, including empty pages. */
    public static Document read(Path source, int expectedCount) throws IOException, InterruptedException {
        if (expectedCount < 1 || expectedCount > PdfParser.MAX_PAGES) {
            throw new IllegalArgumentException("Недопустимое число страниц PDF");
        }
        WORKER_SLOT.acquire();
        Path output = null;
        try {
            output = Files.createTempFile("luminaread-pdf-layer-", ".bin");
            long limit = DOCUMENT_HEADER_BYTES + (long) expectedCount * PAGE_HEADER_BYTES
                    + PdfParser.MAX_EXTRACTED_TEXT_BYTES + (long) MAX_RANGES * RANGE_BYTES;
            PdfWorkerProcess.run(PdfTextLayerWorker.class, source, output, limit, WORKER_TIMEOUT,
                    Integer.toString(expectedCount));
            return readPages(output, expectedCount);
        } finally {
            PdfWorkerProcess.deleteTemporaryFile(output);
            WORKER_SLOT.release();
        }
    }

    private static Document readPages(Path output, int expectedCount) throws IOException, InterruptedException {
        long remaining = Files.size(output) - DOCUMENT_HEADER_BYTES;
        long textBudget = PdfParser.MAX_EXTRACTED_TEXT_BYTES;
        int rangeBudget = MAX_RANGES;
        var pages = new ArrayList<Page>(expectedCount);
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(output)))) {
            if (input.readInt() != expectedCount) throw new IOException("Некорректное число страниц PDF");
            int permission = input.readUnsignedByte();
            if (permission > 1) throw new IOException("Некорректное разрешение на извлечение текста PDF");
            for (int page = 0; page < expectedCount; page++) {
                if (Thread.interrupted()) throw new InterruptedException();
                int textBytes = input.readInt();
                int rangeCount = input.readInt();
                long pageBytes = PAGE_HEADER_BYTES + (long) textBytes + (long) rangeCount * RANGE_BYTES;
                if (textBytes < 0 || textBytes > textBudget || rangeCount < 0 || rangeCount > rangeBudget
                        || permission == 0 && (textBytes != 0 || rangeCount != 0)
                        || pageBytes > remaining) {
                    throw new IOException("Повреждены данные текстового слоя PDF");
                }
                var bytes = new byte[textBytes];
                input.readFully(bytes);
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                if (rangeCount > text.length()) throw new IOException("Некорректное число диапазонов текста PDF");
                var ranges = new ArrayList<Range>(rangeCount);
                for (int i = 0; i < rangeCount; i++) {
                    if (Thread.interrupted()) throw new InterruptedException();
                    ranges.add(readRange(input));
                }
                pages.add(new Page(text, ranges));
                remaining -= pageBytes;
                textBudget -= textBytes;
                rangeBudget -= rangeCount;
            }
            if (remaining != 0 || input.read() != -1) throw new IOException("Повреждены данные текстового слоя PDF");
            return new Document(permission == 1, pages);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Повреждены данные текстового слоя PDF", ex);
        }
    }

    private static Range readRange(DataInputStream input) throws IOException {
        int start = input.readInt();
        int end = input.readInt();
        double left = input.readFloat();
        double top = input.readFloat();
        double right = input.readFloat();
        double bottom = input.readFloat();
        return new Range(start, end, new Box(left, top, right - left, bottom - top));
    }
}
