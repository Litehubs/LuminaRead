package com.luminaread.ui;

import com.luminaread.parser.PdfOcr;
import com.luminaread.parser.PdfTextLayer;
import com.luminaread.parser.PdfTextLayer.Page;
import com.luminaread.service.PdfOcrCache;
import com.luminaread.service.PdfSource;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.luminaread.service.PdfOcrCache.MAX_RANGES;
import static com.luminaread.service.PdfOcrCache.MAX_TEXT_CHARS;

/** Loads the embedded layer and recognizes missing pages one at a time for the open PDF. */
final class PdfTextDocument {
    private static final Logger LOG = Logger.getLogger(PdfTextDocument.class.getName());

    private final Runnable changed;
    private final PdfOcrCache cache;
    private final LatestSwingRequest<Loaded> layer = new LatestSwingRequest<>();
    private final LatestSwingRequest<Recognized> ocr = new LatestSwingRequest<>();
    private final BitSet recognized = new BitSet();
    private PdfSource.Session file;
    private PdfSource source;
    private String fingerprint;
    private CacheAccess cacheAccess;
    private int count;
    private List<Page> pages = List.of();
    private boolean loading;
    private boolean restricted;
    private boolean batch;
    private boolean limitReached;
    private boolean cacheFailed;
    private int priority = -1;
    private int active = -1;
    private int chars;
    private int ranges;
    private int revision;
    private String error = "";

    PdfTextDocument(Runnable changed, PdfOcrCache cache) {
        this.changed = changed;
        this.cache = cache;
    }

    void open(PdfSource.Session session, int pages) {
        file = session;
        count = pages;
    }

    void close() {
        layer.cancel();
        ocr.cancel();
        file = null;
        source = null;
        fingerprint = null;
        cacheAccess = null;
        pages = List.of();
        loading = restricted = batch = limitReached = cacheFailed = false;
        active = priority = -1;
        chars = ranges = revision = 0;
        error = "";
        recognized.clear();
    }

    void load() {
        if (file == null || loading || ready()) return;
        PdfSource.Session session = file;
        int pageCount = count;
        error = "";
        loading = true;
        changed.run();
        layer.start(() -> read(session, pageCount), loaded -> {
            loading = false;
            source = loaded.source();
            fingerprint = loaded.fingerprint();
            cacheAccess = loaded.cacheAccess();
            cacheFailed = loaded.cacheFailed();
            pages = new ArrayList<>(loaded.embedded().pages());
            restricted = !loaded.embedded().extractAllowed();
            loaded.cached().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                if (needsRecognition(entry.getKey()) && fits(entry.getValue())) keep(entry.getKey(), entry.getValue());
            });
            revision++;
            if (restricted) batch = false;
            startNext();
        }, ex -> {
            LOG.log(Level.WARNING, "Не удалось прочитать текстовый слой PDF", ex);
            loading = batch = false;
            priority = -1;
            error = ex instanceof PdfSource.Changed ? ex.getMessage() : "Не удалось прочитать текст PDF";
            changed.run();
        });
    }

    boolean ready() { return !pages.isEmpty(); }
    boolean loading() { return loading; }
    boolean restricted() { return restricted; }
    boolean scanning() { return active >= 0; }
    int revision() { return revision; }
    boolean hasRecognizedPages() { return !recognized.isEmpty(); }
    boolean cacheFailed() { return cacheFailed; }
    String fingerprint() { return fingerprint; }

    private Loaded read(PdfSource.Session session, int pageCount) throws IOException, InterruptedException {
        PdfSource version = session.verify();
        String identity = null;
        try {
            identity = version.fingerprint();
        } catch (PdfSource.Changed | InterruptedIOException ex) {
            throw ex;
        } catch (IOException | SecurityException ex) {
            LOG.log(Level.WARNING, "Не удалось определить версию PDF", ex);
        }
        var embedded = PdfTextLayer.read(version.file(), pageCount);
        version.verify();
        if (!embedded.extractAllowed()) return new Loaded(version, embedded, null, null, Map.of(), false);
        if (identity != null) {
            try {
                version.verifyForCache(identity);
            } catch (PdfSource.Changed | InterruptedIOException ex) {
                throw ex;
            } catch (IOException | SecurityException ex) {
                LOG.log(Level.WARNING, "Не удалось проверить версию PDF", ex);
                identity = null;
            }
        }
        if (embedded.pages().stream().noneMatch(page -> page.text().isBlank())) {
            return new Loaded(version, embedded, identity, null, Map.of(), false);
        }
        if (identity == null) return new Loaded(version, embedded, null, null, Map.of(), true);

        CacheAccess access = new CacheAccess(identity, cache.open(identity, pageCount));
        Map<Integer, Page> cached = Map.of();
        boolean failed = false;
        try {
            cached = access.session().load();
        } catch (InterruptedIOException ex) {
            throw ex;
        } catch (IOException | SecurityException ex) {
            LOG.log(Level.WARNING, "Не удалось прочитать кэш OCR", ex);
            failed = true;
        }
        version.verify();
        return new Loaded(version, embedded, identity, access, cached, failed);
    }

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
        PdfSource version = source;
        CacheAccess access = cacheAccess;
        int leftChars = MAX_TEXT_CHARS - chars;
        int leftRanges = MAX_RANGES - ranges;
        active = next;
        changed.run();
        ocr.start(() -> recognize(version, access, next, leftChars, leftRanges), result -> {
            cacheFailed |= result.cacheFailed();
            acceptPage(next, result.page());
        }, ex -> {
            LOG.log(Level.WARNING, "Не удалось распознать страницу PDF", ex);
            active = priority = -1;
            batch = false;
            if (ex instanceof PdfOcr.Unavailable) {
                error = PdfOcr.BUILTIN_AVAILABLE ? "Распознавание Vision недоступно"
                        : "Для распознавания нужен Tesseract с языковыми данными";
            } else if (ex instanceof PdfSource.Changed) {
                error = ex.getMessage();
            } else {
                error = "Не удалось распознать страницу " + (next + 1);
            }
            changed.run();
        });
    }

    private static Recognized recognize(PdfSource source, CacheAccess access, int index,
                                        int leftChars, int leftRanges) throws IOException, InterruptedException {
        source.verify();
        Page page = PdfOcr.recognize(source.file(), index);
        source.verify();
        if (access != null && page.text().length() <= leftChars && page.ranges().size() <= leftRanges) {
            try {
                source.verifyForCache(access.fingerprint());
                access.session().save(index, page);
            } catch (PdfSource.Changed | InterruptedIOException ex) {
                throw ex;
            } catch (IOException | SecurityException ex) {
                LOG.log(Level.WARNING, "Не удалось сохранить страницу в кэш OCR", ex);
                return new Recognized(page, true);
            }
        }
        return new Recognized(page, false);
    }

    private void acceptPage(int index, Page page) {
        active = -1;
        if (!fits(page)) {
            batch = false;
            limitReached = true;
            error = "Достигнут предел распознавания для этого документа";
            changed.run();
            return;
        }
        keep(index, page);
        revision++;
        startNext();
    }

    private boolean fits(Page page) {
        return page.text().length() <= MAX_TEXT_CHARS - chars && page.ranges().size() <= MAX_RANGES - ranges;
    }

    private void keep(int index, Page page) {
        recognized.set(index);
        pages.set(index, page);
        chars += page.text().length();
        ranges += page.ranges().size();
    }

    private record CacheAccess(String fingerprint, PdfOcrCache.Session session) {}

    private record Loaded(PdfSource source, PdfTextLayer.Document embedded, String fingerprint, CacheAccess cacheAccess,
                          Map<Integer, Page> cached, boolean cacheFailed) {}

    private record Recognized(Page page, boolean cacheFailed) {}
}
