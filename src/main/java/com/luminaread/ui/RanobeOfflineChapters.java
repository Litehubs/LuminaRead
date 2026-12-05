package com.luminaread.ui;

import com.luminaread.model.ranobe.RanobeChapter;
import com.luminaread.model.ranobe.RanobeChapterContent;
import com.luminaread.model.ranobe.RanobeItem;
import com.luminaread.service.IRanobeService;
import com.luminaread.service.offline.ChapterStore;
import com.luminaread.service.offline.ChapterStore.Entry;
import com.luminaread.service.offline.ChapterStore.Key;
import com.luminaread.util.HtmlSanitizer;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Translates between stored chapters and the online reader's existing models. */
final class RanobeOfflineChapters {
    private static final Comparator<String> CHAPTER_NUMBER = Comparator
            .comparing(RanobeOfflineChapters::numeric, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Comparator.naturalOrder());

    private final ChapterStore store;
    private final IRanobeService source;

    RanobeOfflineChapters(ChapterStore store, IRanobeService source) {
        this.store = store;
        this.source = source;
    }

    Entry download(RanobeItem title, RanobeChapter chapter) throws Exception {
        if (!chapter.availableOffline) throw new IOException("Глава закрыта источником.");
        var metadata = Map.of("volume", chapter.volume, "number", chapter.number, "name", chapter.title,
                "branch", chapter.branchId, "team", chapter.teamName, "originalTitle", title.title,
                "russianTitle", title.rusTitle);
        return store.save(new Key(title.id, chapter.id), title.getDisplayTitle(), chapter.toString(), metadata, writer -> {
            RanobeChapterContent content = source.fetchChapterTextForOffline(chapter, title.id);
            if (content == null || content.plainTextContent.isBlank()) throw noText();
            String html = RanobeReaderRenderer.textOnlyHtml(content.rawHtmlContent.isBlank()
                    ? "<p>" + HtmlSanitizer.escapeHtml(content.plainTextContent) + "</p>" : content.rawHtmlContent);
            writer.add(html.getBytes(StandardCharsets.UTF_8));
        });
    }

    RanobeChapterContent read(Entry entry) throws Exception {
        RanobeChapter chapter = chapter(entry);
        String html = RanobeReaderRenderer.textOnlyHtml(new String(store.read(entry.key(), 0), StandardCharsets.UTF_8));
        return new RanobeChapterContent(chapter.title, chapter.volume, chapter.number, html,
                HtmlSanitizer.htmlToPlainText(html), List.of());
    }

    List<Entry> list() throws IOException {
        return store.list().stream().sorted(Comparator.comparing(Entry::title, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(entry -> entry.key().titleId())
                .thenComparing(entry -> entry.metadata().getOrDefault("volume", ""), CHAPTER_NUMBER)
                .thenComparing(entry -> entry.metadata().getOrDefault("number", ""), CHAPTER_NUMBER)
                .thenComparing(entry -> entry.key().chapterId())).toList();
    }

    void remove(Entry entry) throws IOException {
        store.remove(entry.key());
    }

    Optional<Selection> resume(String titleId, ChapterProgress progress) throws IOException {
        if (!progress.chapterId().isBlank() && store.find(new Key(titleId, progress.chapterId())).isEmpty()) {
            return Optional.empty();
        }
        List<Entry> entries = forTitle(list(), titleId);
        Entry entry = progress.find(entries, saved -> saved.key().chapterId(), saved -> saved.metadata().get("number"));
        return entry == null ? Optional.empty() : Optional.of(new Selection(entry, entries));
    }

    static List<Entry> forTitle(List<Entry> entries, String titleId) {
        return entries.stream().filter(entry -> entry.key().titleId().equals(titleId)).toList();
    }

    static RanobeChapter chapter(Entry entry) {
        var fields = entry.metadata();
        return new RanobeChapter(entry.key().chapterId(), fields.get("volume"), fields.get("number"),
                fields.get("name"), fields.get("branch"), fields.get("team"));
    }

    static RanobeItem title(Entry entry) {
        var fields = entry.metadata();
        return new RanobeItem(entry.key().titleId(), fields.getOrDefault("originalTitle", entry.title()),
                fields.get("russianTitle"), "", "", "", "", "", List.of(), List.of());
    }

    static IOException noText() {
        return new IOException("Источник не вернул текст главы.");
    }

    private static BigDecimal numeric(String value) {
        if (!value.matches("[0-9]{1,12}(?:[.,][0-9]{1,12})?")) return null;
        return new BigDecimal(value.replace(',', '.'));
    }

    record Selection(Entry entry, List<Entry> chapters) {}
}
