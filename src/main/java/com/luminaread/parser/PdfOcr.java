package com.luminaread.parser;

import javax.imageio.ImageIO;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/** Recognizes one rendered PDF page offline. Call from a worker thread after checking PDF text permissions. */
public final class PdfOcr {
    public static final boolean BUILTIN_AVAILABLE = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("mac");

    public static final class Unavailable extends IOException {
        private Unavailable(String message) { super(message); }
        private Unavailable(String message, IOException cause) { super(message, cause); }
    }

    private static final String VISION_RUNNER = "/usr/bin/osascript";
    private static final String VISION_HEADER = "LUMINAREAD_VISION_TSV_1";
    private static final String VISION_UNAVAILABLE = "LUMINAREAD_VISION_UNAVAILABLE";
    private static final String TESSERACT_HEADER =
            "level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext";
    private static final Duration OCR_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration LANGUAGE_CHECK_TIMEOUT = Duration.ofSeconds(10);
    private static final int OCR_OUTPUT_LIMIT = 1024 * 1024;
    private static final int LANGUAGE_OUTPUT_LIMIT = 16 * 1024;
    private static final Semaphore WORKER_SLOT = new Semaphore(1, true);

    private PdfOcr() {}

    public static PdfTextLayer.Page recognize(Path pdf, int zeroBasedPage) throws IOException, InterruptedException {
        WORKER_SLOT.acquire();
        Path directory = null;
        Path png = null;
        try {
            Path tesseract = BUILTIN_AVAILABLE ? null : findTesseract();
            directory = Files.createTempDirectory("luminaread-pdf-ocr-");
            png = directory.resolve("page.png");
            if (tesseract == null) {
                writePage(pdf, zeroBasedPage, png);
                return recognizeWithVision(png);
            }
            String languages = tesseractLanguages(tesseract, directory);
            RasterSize raster = writePage(pdf, zeroBasedPage, png);
            String result = run(List.of(tesseract.toString(), png.getFileName().toString(), "stdout", "-l",
                    languages, "tsv"), directory, OCR_OUTPUT_LIMIT, OCR_TIMEOUT);
            return parseTesseract(result, raster.width(), raster.height());
        } finally {
            PdfWorkerProcess.deleteTemporaryFile(png);
            PdfWorkerProcess.deleteTemporaryFile(directory);
            WORKER_SLOT.release();
        }
    }

    private static RasterSize writePage(Path pdf, int page, Path png) throws IOException, InterruptedException {
        var image = PdfPages.renderForExtraction(pdf, page, PdfPages.MAX_EDGE);
        if (Thread.interrupted()) throw new InterruptedException();
        if (!ImageIO.write(image, "png", png.toFile())) throw new IOException("Нет кодировщика PNG");
        return new RasterSize(image.getWidth(), image.getHeight());
    }

    private static PdfTextLayer.Page recognizeWithVision(Path png) throws IOException, InterruptedException {
        if (!Files.isExecutable(Path.of(VISION_RUNNER))) throw new Unavailable("Apple Vision недоступен");
        String script;
        try (var source = PdfOcr.class.getResourceAsStream("/pdf-vision-ocr.js")) {
            if (source == null) throw new IOException("Не найден сценарий Apple Vision");
            script = new String(source.readAllBytes(), StandardCharsets.UTF_8);
        }
        var command = new ArrayList<>(List.of(VISION_RUNNER, "-l", "JavaScript", "-e", script, png.toString()));
        command.addAll(preferredLanguages("ru-RU", "en-US"));
        return parseVision(run(command, png.getParent(), OCR_OUTPUT_LIMIT, OCR_TIMEOUT));
    }

    private static Path findTesseract() throws Unavailable {
        String executable = PdfWorkerProcess.WINDOWS ? "tesseract.exe" : "tesseract";
        String path = System.getenv().getOrDefault("PATH", "");
        for (String directory : path.split(Pattern.quote(File.pathSeparator))) {
            Path candidate = executableIn(directory, executable);
            if (candidate != null) return candidate;
        }
        if (PdfWorkerProcess.WINDOWS) {
            for (String variable : List.of("ProgramFiles", "ProgramFiles(x86)")) {
                Path candidate = executableIn(System.getenv(variable), "Tesseract-OCR/" + executable);
                if (candidate != null) return candidate;
            }
        }
        throw new Unavailable("Не найден Tesseract");
    }

    private static Path executableIn(String directory, String executable) {
        if (directory == null || directory.isBlank()) return null;
        try {
            Path candidate = Path.of(directory).resolve(executable);
            if (candidate.isAbsolute() && Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate;
            }
        } catch (InvalidPathException ex) {
            return null;
        }
        return null;
    }

    private static String tesseractLanguages(Path executable, Path directory) throws IOException, InterruptedException {
        String result;
        try {
            result = run(List.of(executable.toString(), "--list-langs"), directory, LANGUAGE_OUTPUT_LIMIT,
                    LANGUAGE_CHECK_TIMEOUT);
        } catch (IOException ex) {
            throw new Unavailable("Не удалось запустить Tesseract", ex);
        }
        var installed = result.lines().map(String::strip).toList();
        var languages = preferredLanguages("rus", "eng").stream().filter(installed::contains).toList();
        if (languages.isEmpty()) throw new Unavailable("В Tesseract отсутствуют языки rus и eng");
        return String.join("+", languages);
    }

    private static List<String> preferredLanguages(String russian, String english) {
        return "ru".equals(Locale.getDefault(Locale.Category.DISPLAY).getLanguage())
                ? List.of(russian, english) : List.of(english, russian);
    }

    private static String run(List<String> command, Path directory, int outputLimit, Duration timeout)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        Process process = new ProcessBuilder(command)
                .directory(directory.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        var output = new FutureTask<byte[]>(() -> {
            try (var stream = process.getInputStream()) {
                return stream.readNBytes(outputLimit + 1);
            }
        });
        var reader = new Thread(output, "luminaread-pdf-ocr-output");
        reader.setDaemon(true);
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            process.getOutputStream().close();
            reader.start();
            byte[] bytes = output.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            if (bytes.length > outputLimit) throw new IOException("Результат распознавания PDF слишком большой");
            if (!process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) throw new TimeoutException();
            if (process.exitValue() != 0) throw new IOException("Ошибка распознавания PDF (код " + process.exitValue() + ")");
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (TimeoutException ex) {
            throw new IOException("Превышено время распознавания PDF", ex);
        } catch (ExecutionException ex) {
            throw new IOException("Не удалось прочитать результат распознавания PDF", ex.getCause());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                try {
                    process.waitFor(2, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            output.cancel(true);
        }
    }

    static PdfTextLayer.Page parseTesseract(String result, int pageWidth, int pageHeight)
            throws IOException, InterruptedException {
        var page = new RecognizedPage();
        try (var reader = new BufferedReader(new StringReader(result))) {
            if (!TESSERACT_HEADER.equals(reader.readLine())) throw invalidResult();
            for (String row; (row = reader.readLine()) != null; ) {
                if (Thread.interrupted()) throw new InterruptedException();
                if (!row.startsWith("5\t")) continue;
                String[] fields = row.split("\t", 12);
                if (fields.length != 12) throw invalidResult();
                String line = String.join(".", fields[1], fields[2], fields[3], fields[4]);
                page.add(line, fields[11],
                        Integer.parseInt(fields[6]) / (double) pageWidth,
                        Integer.parseInt(fields[7]) / (double) pageHeight,
                        Integer.parseInt(fields[8]) / (double) pageWidth,
                        Integer.parseInt(fields[9]) / (double) pageHeight);
            }
        } catch (IllegalArgumentException ex) {
            throw invalidResult();
        }
        return page.build();
    }

    private static PdfTextLayer.Page parseVision(String result) throws IOException, InterruptedException {
        var page = new RecognizedPage();
        try (var reader = new BufferedReader(new StringReader(result))) {
            String header = reader.readLine();
            if (VISION_UNAVAILABLE.equals(header)) throw new Unavailable("Apple Vision недоступен");
            if (!VISION_HEADER.equals(header)) throw invalidResult();
            for (String row; (row = reader.readLine()) != null; ) {
                if (Thread.interrupted()) throw new InterruptedException();
                String[] fields = row.split("\t", 6);
                if (fields.length != 6) throw invalidResult();
                page.add(fields[0], fields[5], Double.parseDouble(fields[1]), Double.parseDouble(fields[2]),
                        Double.parseDouble(fields[3]), Double.parseDouble(fields[4]));
            }
        } catch (IllegalArgumentException ex) {
            throw invalidResult();
        }
        return page.build();
    }

    private static IOException invalidResult() {
        return new IOException("Некорректный результат распознавания PDF");
    }

    private record RasterSize(int width, int height) {}

    private static final class RecognizedPage {
        private final StringBuilder text = new StringBuilder();
        private final List<PdfTextLayer.Range> ranges = new ArrayList<>();
        private String previousLine;

        void add(String line, String word, double x, double y, double width, double height) {
            word = word.strip();
            if (word.isEmpty()) return;

            if (!text.isEmpty()) text.append(line.equals(previousLine) ? ' ' : '\n');
            int start = text.length();
            text.append(word);
            previousLine = line;

            double left = Math.max(0, x);
            double top = Math.max(0, y);
            double right = Math.min(1, x + width);
            double bottom = Math.min(1, y + height);
            if (right > left && bottom > top) {
                ranges.add(new PdfTextLayer.Range(start, text.length(),
                        new PdfTextLayer.Box(left, top, right - left, bottom - top)));
            }
        }

        PdfTextLayer.Page build() { return new PdfTextLayer.Page(text.toString(), ranges); }
    }
}
