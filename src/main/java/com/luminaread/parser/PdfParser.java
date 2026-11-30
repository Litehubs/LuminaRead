package com.luminaread.parser;

import com.luminaread.model.BookContent;
import com.luminaread.model.Chapter;
import com.luminaread.util.HtmlSanitizer;
import com.luminaread.util.Json;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

public class PdfParser implements BookParser {
    static final long MAX_EXTRACTED_TEXT_BYTES = 16L * 1024 * 1024;
    static final int MAX_PAGES = 5000;
    private static final Logger LOG = Logger.getLogger(PdfParser.class.getName());
    private static final long MAX_COVER_BYTES = 1024 * 1024;
    private final boolean usePdfKit;

    public PdfParser() {
        this(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac"));
    }

    PdfParser(boolean usePdfKit) {
        this.usePdfKit = usePdfKit;
    }

    @Override
    public boolean supports(File file, String formatHint) {
        return "PDF".equalsIgnoreCase(formatHint)
                || file != null && file.getName().toLowerCase(Locale.ROOT).endsWith(".pdf");
    }

    @Override
    public String getSupportedFormat() {
        return "PDF";
    }

    @Override
    public BookContent parse(File file) throws Exception {
        if (file == null) throw new IllegalArgumentException("PDF-файл не найден");
        PdfWorkerProcess.checkSource(file.toPath());

        PdfText text = usePdfKit ? extractWithPdfKit(file) : null;
        if (text == null) text = extractWithPdfBox(file);

        BookContent content = newContent(file);
        if (text.cover() != null) content.setCoverImage(text.cover());
        try {
            addTextPages(text.pages(), content, text.pageChapters() ? 1 : 10, text.pageChapters());
        } catch (IllegalArgumentException ex) {
            LOG.log(Level.FINE, "Текст PDF превышает допустимый размер", ex);
            content = newContent(file);
            if (text.cover() != null) content.setCoverImage(text.cover());
        }
        if (!content.hasPdfText()) content.setPdfLayout(text.pageCount(), List.of(), false);
        if (content.getChapters().isEmpty()) {
            String message = content.getPdfPageCount() > 0
                    ? "Для этого PDF доступен просмотр страниц."
                    : "Не удалось извлечь текст из PDF. Возможно, файл повреждён или защищён паролем.";
            content.addChapter(new Chapter(0, "Информация о PDF", "<p>" + HtmlSanitizer.escapeHtml(message) + "</p>", message));
        }
        return content;
    }

    private record PdfText(int pageCount, List<String> pages, byte[] cover, boolean pageChapters) {}

    private static BookContent newContent(File file) {
        BookContent content = new BookContent();
        content.setTitle(stripExtension(file.getName()));
        content.setAuthor("PDF-документ");
        return content;
    }

    private PdfText extractWithPdfKit(File file) throws InterruptedException {
        Path output = null;
        Path cover = null;
        Process process = null;
        try {
            output = Files.createTempFile("luminaread-pdf-text-", ".jsonl");
            cover = Files.createTempFile("luminaread-pdf-cover-", ".png");
            String script = """
                    ObjC.import('Foundation');
                    ObjC.import('PDFKit');
                    ObjC.import('AppKit');
                    var args = $.NSProcessInfo.processInfo.arguments;
                    var pdfPath = ObjC.unwrap(args.objectAtIndex(5));
                    var coverPath = ObjC.unwrap(args.objectAtIndex(6));
                    var textLimit = Number(ObjC.unwrap(args.objectAtIndex(7)));
                    var pageLimit = Number(ObjC.unwrap(args.objectAtIndex(8)));
                    var coverLimit = Number(ObjC.unwrap(args.objectAtIndex(9)));
                    var doc = $.PDFDocument.alloc.initWithURL($.NSURL.fileURLWithPath(pdfPath));
                    if (!doc || doc.isLocked || doc.pageCount < 1 || doc.pageCount > pageLimit) throw new Error('Cannot open PDF');
                    var output = $.NSFileHandle.fileHandleWithStandardOutput;
                    var textBytes = 0;
                    for (var i = 0; i < doc.pageCount; i++) {
                        var page = doc.pageAtIndex(i);
                        var text = doc.allowsCopying && page.string ? ObjC.unwrap(page.string) : '';
                        var line = JSON.stringify([i + 1, text || '']) + '\\n';
                        var data = $(line).dataUsingEncoding($.NSUTF8StringEncoding);
                        var bytes = Number(data.length);
                        if (bytes > textLimit - textBytes) throw new Error('PDF text limit');
                        textBytes += bytes;
                        output.writeData(data);
                    }
                    try {
                        var image = doc.pageAtIndex(0).thumbnailOfSizeForBox($.NSMakeSize(360, 480), $.kPDFDisplayBoxCropBox);
                        var bitmap = $.NSBitmapImageRep.imageRepWithData(image.TIFFRepresentation);
                        var png = bitmap.representationUsingTypeProperties($.NSPNGFileType, $({}));
                        if (png && Number(png.length) <= coverLimit) png.writeToFileAtomically(coverPath, false);
                    } catch (ignored) {}
                    '';
                    """;
            process = new ProcessBuilder("/usr/bin/osascript", "-l", "JavaScript", "-e", script,
                    file.getAbsolutePath(), cover.toString(), Long.toString(MAX_EXTRACTED_TEXT_BYTES),
                    Integer.toString(MAX_PAGES), Long.toString(MAX_COVER_BYTES))
                    .redirectOutput(output.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                if (System.nanoTime() >= deadline || Files.size(output) > MAX_EXTRACTED_TEXT_BYTES) return null;
            }
            if (process.exitValue() != 0 || Files.size(output) > MAX_EXTRACTED_TEXT_BYTES) return null;

            var text = readPdfKitPages(output);
            long coverBytes = Files.size(cover);
            byte[] coverImage = coverBytes > 0 && coverBytes <= MAX_COVER_BYTES ? Files.readAllBytes(cover) : null;
            return new PdfText(text.size(), text, coverImage, true);
        } catch (IOException | IllegalArgumentException ex) {
            LOG.log(Level.FINE, "PDFKit недоступен, пробуем PDFBox", ex);
            return null;
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            PdfWorkerProcess.deleteTemporaryFile(output);
            PdfWorkerProcess.deleteTemporaryFile(cover);
        }
    }

    private static List<String> readPdfKitPages(Path path) throws IOException {
        List<String> pages = new ArrayList<>();
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                if (pages.size() == MAX_PAGES || !(Json.parse(line) instanceof List<?> record) || record.size() != 2
                        || !(record.get(0) instanceof Number number) || number.doubleValue() != pages.size() + 1
                        || !(record.get(1) instanceof String text)) {
                    throw new IOException("PDFKit вернул повреждённую запись страницы");
                }
                pages.add(text);
            }
        }
        if (pages.isEmpty()) throw new IOException("PDFKit не вернул страницы");
        return pages;
    }

    private PdfText extractWithPdfBox(File file) throws InterruptedException {
        Path output = null;
        try {
            output = Files.createTempFile("luminaread-pdf-text-", ".dat");
            boolean complete = true;
            try {
                PdfWorkerProcess.run(PdfTextWorker.class, file.toPath(), output,
                        Integer.BYTES + MAX_EXTRACTED_TEXT_BYTES, Duration.ofSeconds(PdfWorkerProcess.WINDOWS ? 75 : 30));
            } catch (IOException ex) {
                // Page count is sent immediately, so rendering can still work when text extraction fails.
                LOG.log(Level.FINE, "Не удалось извлечь текст PDF", ex);
                complete = false;
            }
            if (Files.size(output) < Integer.BYTES) return unreadable();
            try (var input = new DataInputStream(Files.newInputStream(output))) {
                int count = input.readInt();
                if (count < 1 || count > MAX_PAGES) throw new IOException("Недопустимое число страниц PDF");
                if (!complete) return new PdfText(count, List.of(), null, false);

                String text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                String[] extracted = text.split("\\f", count + 1);
                List<String> pages = new ArrayList<>(count);
                for (int page = 0; page < count; page++) {
                    pages.add(page < extracted.length ? extracted[page] : "");
                }
                return new PdfText(count, pages, null, false);
            }
        } catch (IOException | IllegalArgumentException ex) {
            LOG.log(Level.FINE, "Не удалось прочитать результат обработки PDF", ex);
            return unreadable();
        } finally {
            PdfWorkerProcess.deleteTemporaryFile(output);
        }
    }

    private static PdfText unreadable() {
        return new PdfText(0, List.of(), null, false);
    }

    private static void addTextPages(List<String> pages, BookContent content, int groupSize, boolean keepBlank) {
        List<Integer> chapterPages = new ArrayList<>();
        boolean hasText = false;
        for (int start = 0; start < pages.size(); start += groupSize) {
            int end = Math.min(start + groupSize, pages.size());
            StringBuilder html = new StringBuilder();
            StringBuilder plain = new StringBuilder();
            for (int page = start; page < end; page++) {
                String text = pages.get(page).strip();
                if (text.isEmpty() && !keepBlank) continue;
                html.append("<h3>Страница ").append(page + 1).append("</h3>\n");
                for (String paragraph : text.split("(?:\\R\\s*){2,}")) {
                    String normalized = normalizePdfParagraph(paragraph);
                    if (normalized.isBlank()) continue;
                    html.append("<p>").append(HtmlSanitizer.escapeHtml(normalized)).append("</p>\n");
                    if (!plain.isEmpty()) plain.append("\n\n");
                    plain.append(normalized);
                }
            }
            if (!plain.isEmpty()) hasText = true;
            else if (!keepBlank) continue;
            String title = start + 1 == end ? "Страница " + end : "Страницы " + (start + 1) + "–" + end;
            content.addChapter(new Chapter(chapterPages.size(), title, html.toString(), plain.toString()));
            chapterPages.add(start);
        }
        content.setPdfLayout(pages.size(), chapterPages, hasText);
    }

    private static String normalizePdfParagraph(String paragraph) {
        StringBuilder normalized = new StringBuilder();
        for (String line : paragraph.split("\\R")) {
            String trimmed = HtmlSanitizer.normalizeInlineWhitespace(line).trim();
            if (!trimmed.isEmpty()) {
                if (!normalized.isEmpty()) normalized.append(' ');
                normalized.append(trimmed);
            }
        }
        return normalized.toString();
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
