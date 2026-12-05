package com.luminaread.ui;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.manga.MangaItem;
import com.luminaread.service.IMangaService;
import com.luminaread.service.manga.MangaPageData;
import com.luminaread.service.offline.ChapterStore;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

final class MangaOfflineChapter {
    private static final Pattern CHAPTER_NUMBER = Pattern.compile("[0-9]{1,12}(?:[.,][0-9]{1,12})?");
    private static final Comparator<String> CHAPTER_ORDER = Comparator
            .comparing(MangaOfflineChapter::number, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Comparator.naturalOrder());

    private MangaOfflineChapter() {}

    static ChapterStore.Entry download(ChapterStore store, IMangaService service, MangaItem manga,
                                       MangaChapter chapter, BooleanSupplier isCurrent) throws Exception {
        var key = new ChapterStore.Key(manga.id, chapter.id);
        var fields = Map.of("title", bounded(manga.title), "rusTitle", bounded(manga.rusTitle),
                "source", bounded(manga.source), "volume", bounded(chapter.volume),
                "number", bounded(chapter.number), "chapterTitle", bounded(chapter.title),
                "language", bounded(chapter.language), "chapterSource", bounded(chapter.source));
        return store.save(key, bounded(manga.getDisplayTitle()), bounded(chapter.toString()), fields, output -> {
            checkCancelled(isCurrent);
            List<String> urls = service.fetchDownloadPageUrls(chapter);
            checkCancelled(isCurrent);
            if (urls == null || urls.isEmpty()) throw new IOException("Источник не предоставил страницы главы.");
            if (urls.size() > ChapterStore.MAX_PARTS) throw new IOException("В главе слишком много страниц для скачивания.");
            if (urls.stream().anyMatch(url -> url == null || url.isBlank())) {
                throw new IOException("Источник предоставил неполный список страниц главы.");
            }
            for (String url : urls) {
                checkCancelled(isCurrent);
                byte[] bytes = service.fetchDownloadPage(chapter, url);
                checkCancelled(isCurrent);
                MangaPageData.decode(bytes).flush();
                checkCancelled(isCurrent);
                output.add(bytes);
            }
            checkCancelled(isCurrent);
        });
    }

    static BufferedImage readPage(ChapterStore store, ChapterStore.Key key, int index) throws IOException {
        return MangaPageData.decode(store.read(key, index));
    }

    static MangaItem title(ChapterStore.Entry entry) {
        var fields = entry.metadata();
        return new MangaItem(entry.key().titleId(), fields.getOrDefault("title", entry.title()), fields.get("rusTitle"),
                "", "", fields.get("source"), "", null);
    }

    static MangaChapter chapter(ChapterStore.Entry entry) {
        var fields = entry.metadata();
        return new MangaChapter(entry.key().chapterId(), fields.get("volume"), fields.get("number"),
                fields.get("chapterTitle"), fields.get("language"), fields.get("chapterSource"));
    }

    static List<ChapterStore.Entry> neighbors(List<ChapterStore.Entry> entries, ChapterStore.Entry selected) {
        return entries.stream().filter(entry -> entry.key().titleId().equals(selected.key().titleId()))
                .filter(entry -> language(entry).equalsIgnoreCase(language(selected)))
                .sorted(Comparator.comparing((ChapterStore.Entry entry) -> entry.metadata().getOrDefault("volume", ""),
                                CHAPTER_ORDER)
                        .thenComparing(entry -> entry.metadata().getOrDefault("number", ""), CHAPTER_ORDER)
                        .thenComparing(entry -> entry.key().chapterId()))
                .toList();
    }

    private static String language(ChapterStore.Entry entry) {
        return entry.metadata().getOrDefault("language", "ru");
    }

    private static BigDecimal number(String value) {
        if (value.isBlank()) return BigDecimal.ZERO;
        return CHAPTER_NUMBER.matcher(value).matches() ? new BigDecimal(value.replace(',', '.')) : null;
    }

    private static void checkCancelled(BooleanSupplier isCurrent) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || !isCurrent.getAsBoolean()) {
            throw new InterruptedIOException("Скачивание главы отменено.");
        }
    }

    private static String bounded(String value) {
        return value.length() <= 1024 ? value : value.substring(0, 1024);
    }
}
