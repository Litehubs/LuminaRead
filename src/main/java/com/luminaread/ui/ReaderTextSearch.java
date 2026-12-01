package com.luminaread.ui;

import com.luminaread.model.Chapter;
import com.luminaread.model.ReaderSettings;
import com.luminaread.parser.PaginationEngine;
import com.luminaread.util.WeightedCache;

import javax.swing.text.BadLocationException;
import javax.swing.text.Document;
import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Searches continuous chapter text and maps hits to the reader's current layout. */
final class ReaderTextSearch {
    private static final long CACHE_BYTES = 8L * 1024 * 1024;
    private static final WeightedCache<String, String> CHAPTER_TEXT = new WeightedCache<>(12, CACHE_BYTES);
    private static final WeightedCache<IndexKey, ReaderAnchors> PAGE_INDEX = new WeightedCache<>(8, CACHE_BYTES);

    enum Direction { FORWARD, BACKWARD }
    record Page(int chapter, int index) {}
    record Match(Page page, int occurrence, Range visible, boolean continues, boolean wrapped) {
        private Match wrapped(boolean value) {
            return new Match(page, occurrence, visible, continues, value);
        }
    }
    record Range(int start, int end) {}
    private record ChapterMatches(Match next, Match wrapped) {}
    private record IndexKey(String html, Layout layout) {}

    record Layout(ReaderSettings.ReadingMode mode, int charsPerPage, boolean twoColumnSpread) {
        static Layout from(ReaderSettings settings) {
            if (settings.getReadingMode() == ReaderSettings.ReadingMode.SCROLL) {
                return new Layout(ReaderSettings.ReadingMode.SCROLL, 0, false);
            }
            return new Layout(settings.getReadingMode(), settings.getCharsPerPage(), settings.isTwoColumnSpread());
        }

        List<String> pages(Chapter chapter) {
            if (mode == ReaderSettings.ReadingMode.SCROLL) return List.of(chapter.getHtmlContent());
            return PaginationEngine.paginateChapter(chapter, charsPerPage, twoColumnSpread);
        }
    }

    private ReaderTextSearch() {}

    static Pattern query(String input) {
        return Pattern.compile(normalized(input), Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    static Match find(List<Chapter> chapters, Layout layout, Pattern query, Page start,
                      int previousOccurrence, Direction direction) throws IOException, BadLocationException {
        if (chapters.isEmpty() || query.pattern().isEmpty()) return null;
        ReaderHtmlKit kit = new ReaderHtmlKit();
        var first = findInChapter(chapters.get(start.chapter()), kit, layout, query, start, previousOccurrence, direction);
        if (first.next() != null) return first.next();
        int step = direction == Direction.FORWARD ? 1 : -1;
        int entry = direction == Direction.FORWARD ? -1 : Integer.MAX_VALUE;
        for (int i = 1; i < chapters.size(); i++) {
            checkCancelled();
            int rawChapter = start.chapter() + i * step;
            int chapter = Math.floorMod(rawChapter, chapters.size());
            var matches = findInChapter(chapters.get(chapter), kit, layout, query, new Page(chapter, entry), -1, direction);
            if (matches.next() != null) return matches.next().wrapped(rawChapter != chapter);
        }
        return first.wrapped() == null ? null : first.wrapped().wrapped(true);
    }

    private static ChapterMatches findInChapter(Chapter chapter, ReaderHtmlKit kit, Layout layout, Pattern query,
                                                 Page start, int previous, Direction direction)
            throws IOException, BadLocationException {
        String text = chapterText(kit, chapter.getHtmlContent());
        Matcher hits = query.matcher(text);
        if (!hits.find()) return new ChapterMatches(null, null);
        ReaderAnchors index = pageIndex(chapter, layout);
        int previousPage = -1;
        int occurrence = 0;
        int position = 0;
        int offset = 0;
        Match next = null;
        Match wrapped = null;
        do {
            checkCancelled();
            offset += ReaderAnchors.weight(text, position, hits.start());
            position = hits.start();
            var location = index == null ? new ReaderAnchors.Target(0, offset) : index.locate(offset);
            if (location == null) break;
            int page = location.page();
            int end = location.offset() + ReaderAnchors.weight(text, hits.start(), hits.end());
            int limit = index == null ? end : index.pageLength(page);
            occurrence = page == previousPage ? occurrence + 1 : 0;
            previousPage = page;
            var hit = new Match(new Page(start.chapter(), page), occurrence,
                    new Range(location.offset(), Math.min(end, limit)), end > limit, false);

            if (direction == Direction.FORWARD) {
                if (page > start.index() || page == start.index() && occurrence > previous) {
                    return new ChapterMatches(hit, wrapped);
                }
                if (wrapped == null) wrapped = hit;
            } else if (page < start.index() || page == start.index() && (previous < 0 || occurrence < previous)) {
                next = hit;
            } else {
                wrapped = hit;
            }
        } while (hits.find());
        return new ChapterMatches(next, wrapped);
    }

    private static String chapterText(ReaderHtmlKit kit, String html) throws IOException, BadLocationException {
        var cached = CHAPTER_TEXT.get(html);
        if (cached != null) return cached;
        Document document = readPage(kit, html);
        String text = normalized(document.getText(0, document.getLength()));
        CHAPTER_TEXT.put(html, text, 2L * (html.length() + (long) text.length()) + 128);
        return text;
    }

    private static ReaderAnchors pageIndex(Chapter chapter, Layout layout) throws IOException, BadLocationException {
        if (layout.mode() == ReaderSettings.ReadingMode.SCROLL) return null;
        var key = new IndexKey(chapter.getHtmlContent(), layout);
        var cached = PAGE_INDEX.get(key);
        if (cached != null) return cached;
        List<String> pages = layout.pages(chapter);
        if (pages.size() <= 1) return null;
        var index = new ReaderAnchors(pages).index();
        long size = 2L * key.html().length() + 128;
        for (String page : pages) size += 2L * page.length() + 64;
        PAGE_INDEX.put(key, index, size);
        return index;
    }

    private static String normalized(String input) {
        var text = new StringBuilder(input.length());
        boolean space = false;
        for (int index = 0; index < input.length(); index++) {
            if ((index & 4095) == 0) checkCancelled();
            char character = input.charAt(index);
            if (ReaderAnchors.isWhitespace(character)) {
                space = !text.isEmpty();
            } else {
                if (space) text.append(' ');
                text.append(character);
                space = false;
            }
        }
        return text.toString();
    }

    static javax.swing.text.html.HTMLDocument readPage(ReaderHtmlKit kit, String fragment)
            throws IOException, BadLocationException {
        checkCancelled();
        var document = (javax.swing.text.html.HTMLDocument) kit.createDefaultDocument();
        try (StringReader input = new StringReader(ReaderHtmlKit.pageHtml(ReaderHtmlKit.preparePage(fragment)))) {
            kit.read(input, document, 0);
        }
        checkCancelled();
        return document;
    }

    static Range locate(Document document, Range visible) throws BadLocationException {
        return ReaderAnchors.documentRange(document.getText(0, document.getLength()), visible.start(), visible.end());
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }
}
