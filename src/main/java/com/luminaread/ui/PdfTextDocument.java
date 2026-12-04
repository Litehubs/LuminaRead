package com.luminaread.ui;

import com.luminaread.parser.PdfOcr;
import com.luminaread.parser.PdfTextLayer;
import com.luminaread.parser.PdfTextLayer.Page;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Loads the embedded layer and recognizes missing pages one at a time for the open PDF. */
final class PdfTextDocument {
    private static final Logger LOG = Logger.getLogger(PdfTextDocument.class.getName());
    private static final int OCR_CHAR_LIMIT = 4_000_000;
    private static final int OCR_RANGE_LIMIT = 500_000;

    private final Runnable changed;
    private final LatestSwingRequest<PdfTextLayer.Document> layer = new LatestSwingRequest<>();
    private final LatestSwingRequest<Page> ocr = new LatestSwingRequest<>();
    private final BitSet recognized = new BitSet();
    private Path file;
    private int count;
    private List<Page> pages = List.of();
    private boolean loading;
    private boolean restricted;
    private boolean batch;
    private boolean limitReached;
    private int priority = -1;
    private int active = -1;
    private int chars;
    private int ranges;
    private int revision;
    private String error = "";

    PdfTextDocument(Runnable changed) {
        this.changed = changed;
    }

    void open(Path path, int pages) {
        file = path;
        count = pages;
    }

    void close() {
        layer.cancel();
        ocr.cancel();
        file = null;
        pages = List.of();
        loading = restricted = batch = limitReached = false;
        active = priority = -1;
        chars = ranges = revision = 0;
        error = "";
        recognized.clear();
    }

    void load() {
        if (file == null || loading || ready()) return;
        Path source = file;
        int pageCount = count;
        error = "";
        loading = true;
        changed.run();
        layer.start(() -> PdfTextLayer.read(source, pageCount), document -> {
            loading = false;
            pages = new ArrayList<>(document.pages());
            restricted = !document.extractAllowed();
            revision++;
            if (restricted) batch = false;
            startNext();
        }, ex -> {
            LOG.log(Level.WARNING, "Не удалось прочитать текстовый слой PDF", ex);
            loading = batch = false;
            priority = -1;
            error = "Не удалось прочитать текст PDF";
            changed.run();
        });
    }

    boolean ready() { return !pages.isEmpty(); }
    boolean restricted() { return restricted; }
    boolean scanning() { return active >= 0; }
    int revision() { return revision; }

    Page page(int index) {
        return ready() && index >= 0 && index < count ? pages.get(index) : null;
    }

    List<Page> snapshot() {
        return List.copyOf(pages);
    }

    boolean canRecognize() {
        return ready() && !restricted && !limitReached && remainingPage() >= 0;
    }

    void prioritize(int index) {
        if (active == index || index < 0 || !error.isEmpty()) return;
        priority = index;
        if (ready()) startNext();
        else load();
    }

    void recognizeAll() {
        if (!canRecognize()) return;
        error = "";
        batch = true;
        startNext();
    }

    void stopRecognition() {
        ocr.cancel();
        batch = false;
        active = priority = -1;
        changed.run();
    }

    String status() {
        if (loading) return "Читаю текст PDF…";
        if (restricted) return "Документ ограничивает извлечение текста";
        if (!error.isEmpty()) return error;
        if (scanning()) return "Распознаю страницу " + (active + 1) + " / " + count + "…";
        return "";
    }

    private int remainingPage() {
        for (int page = 0; page < pages.size(); page++) {
            if (needsRecognition(page)) return page;
        }
        return -1;
    }

    private boolean needsRecognition(int page) {
        return page >= 0 && page < pages.size() && !recognized.get(page) && pages.get(page).text().isBlank();
    }

    private void startNext() {
        if (active >= 0 || !ready() || restricted) {
            changed.run();
            return;
        }
        int next = needsRecognition(priority) ? priority : batch ? remainingPage() : -1;
        priority = -1;
        if (next < 0) {
            batch = false;
            changed.run();
            return;
        }
        Path source = file;
        active = next;
        changed.run();
        ocr.start(() -> PdfOcr.recognize(source, next), page -> acceptPage(next, page), ex -> {
            LOG.log(Level.WARNING, "Не удалось распознать страницу PDF", ex);
            active = priority = -1;
            batch = false;
            if (ex instanceof PdfOcr.Unavailable) {
                error = PdfOcr.BUILTIN_AVAILABLE ? "Распознавание Vision недоступно"
                        : "Для распознавания нужен Tesseract с языковыми данными";
            } else {
                error = "Не удалось распознать страницу " + (next + 1);
            }
            changed.run();
        });
    }

    private void acceptPage(int index, Page page) {
        active = -1;
        if (page.text().length() > OCR_CHAR_LIMIT - chars || page.ranges().size() > OCR_RANGE_LIMIT - ranges) {
            batch = false;
            limitReached = true;
            error = "Достигнут предел распознавания для этого документа";
            changed.run();
            return;
        }
        recognized.set(index);
        pages.set(index, page);
        chars += page.text().length();
        ranges += page.ranges().size();
        revision++;
        startNext();
    }
}
