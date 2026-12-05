package com.luminaread.service.manga;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.manga.MangaItem;
import com.luminaread.util.HtmlSanitizer;
import com.luminaread.util.HttpText;
import com.luminaread.util.Json;

import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

/**
 * Dedicated API client for Remanga (RU).
 */
public class RemangaClient {

    private static final String REM_API = "https://api.remanga.org/api/v2";
    public static final String REM_SOURCE = "Remanga (RU)";
    private static final int FEED_PAGE_SIZE = 100;
    private static final int MAX_FEED_PAGES = 50;

    private static final String USER_AGENT = "LuminaRead (+https://github.com/Litehubs/LuminaRead)";
    private static final HttpText HTTP = new HttpText(HttpClient.Redirect.NEVER);

    public List<MangaItem> search(String query) {
        List<MangaItem> list = new ArrayList<>();
        try {
            String term = query == null ? "" : query.strip();
            String url = term.isEmpty() ? REM_API + "/search/catalog/?count=24&ordering=-rating"
                    : REM_API + "/search/?count=24&query=" + URLEncoder.encode(term, StandardCharsets.UTF_8);
            Object root = Json.parse(httpGet(url));
            if (!(root instanceof Map<?, ?> result) || !(result.get("results") instanceof List<?> items)) {
                throw new IOException("В ответе Remanga отсутствует список");
            }
            for (Object item : items) {
                if (!(item instanceof Map<?, ?> manga)) continue;
                String dir = str(manga.get("dir"));
                if (dir.isEmpty()) continue;
                String rusName = str(manga.get("main_name"));
                String otherName = str(manga.get("secondary_name"));
                String title = otherName.isEmpty() ? rusName : otherName;
                String coverUrl = remangaCover(manga.get("cover"));
                String status = name(manga.get("status"));
                String typeLabel = name(manga.get("type"));
                String rating = str(manga.get("avg_rating"));
                StringBuilder desc = new StringBuilder();
                if (!typeLabel.isEmpty()) desc.append(typeLabel);
                String year = str(manga.get("issue_year"));
                if (!year.isEmpty() && !"0".equals(year)) desc.append(desc.length() > 0 ? " • " : "").append(year);
                String chapters = str(manga.get("count_chapters"));
                if (!chapters.isEmpty() && !"0".equals(chapters)) desc.append(desc.length() > 0 ? " • " : "").append("глав: ").append(chapters);
                list.add(new MangaItem("rem:" + dir, title, title.equals(rusName) ? "" : rusName, desc.length() == 0 ? "Описание на странице тайтла." : desc.toString(),
                        coverUrl, REM_SOURCE, status, rating.isEmpty() ? "★ —" : "★ " + rating));
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Не удалось выполнить поиск Remanga", ex);
        }
        return list;
    }

    public String fetchDescription(MangaItem manga) {
        if (manga == null) return "Описание отсутствует.";
        try {
            String text = str(readTitle(manga).get("description"));
            if (!text.isEmpty()) return cleanDescription(text);
        } catch (Exception ex) {
            java.util.logging.Logger.getLogger(RemangaClient.class.getName())
                    .log(java.util.logging.Level.FINE, "Полное описание Remanga недоступно", ex);
        }
        return manga.description != null && !manga.description.isEmpty() ? manga.description : "Описание отсутствует.";
    }

    private Map<?, ?> readTitle(MangaItem manga) throws IOException {
        String dir = manga.id.startsWith("rem:") ? manga.id.substring(4) : manga.id;
        Object root = Json.parse(httpGet(REM_API + "/titles/" + encodeSegment(dir) + "/"));
        if (root instanceof Map<?, ?> title) return title;
        throw new IOException("Некорректные данные произведения Remanga");
    }

    public List<MangaChapter> fetchChapters(MangaItem manga) {
        if (manga == null) return List.of();
        try {
            if (!(readTitle(manga).get("branches") instanceof List<?> branches)) {
                throw new IOException("Remanga не вернул список переводов");
            }
            Set<String> branchIds = new LinkedHashSet<>();
            for (Object branch : branches) {
                if (!(branch instanceof Map<?, ?> value) || !(value.get("id") instanceof Long id) || id <= 0) {
                    throw new IOException("Remanga вернул некорректный идентификатор перевода");
                }
                branchIds.add(id.toString());
            }
            return readFeed(branchIds, this::httpGet);
        } catch (IOException | IllegalArgumentException ex) {
            throw new IllegalStateException("Не удалось загрузить главы Remanga", ex);
        }
    }

    static List<MangaChapter> readFeed(Set<String> branches, ChapterResponse response) throws IOException {
        List<MangaChapter> chapters = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        int remainingPages = MAX_FEED_PAGES;
        for (String branch : branches) {
            for (int page = 1; ; page++) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                if (remainingPages-- == 0) throw new IOException("Remanga вернул слишком много страниц глав");
                String url = REM_API + "/titles/chapters/?branch_id=" + branch
                        + "&count=" + FEED_PAGE_SIZE + "&ordering=index&page=" + page;
                Object root = Json.parse(response.get(url));
                if (!(root instanceof Map<?, ?> data) || !(data.get("results") instanceof List<?> entries)
                        || entries.size() > FEED_PAGE_SIZE || !data.containsKey("next")) {
                    throw new IOException("Некорректная страница глав Remanga");
                }
                for (Object entry : entries) {
                    if (!(entry instanceof Map<?, ?> chapter)) throw new IOException("Некорректная глава Remanga");
                    String id = str(chapter.get("id"));
                    if (id.isEmpty() || !ids.add(id)) throw new IOException("Remanga вернул повторную или неполную главу");
                    String number = str(chapter.get("chapter"));
                    if (number.isEmpty()) number = str(chapter.get("index"));
                    if (!number.isEmpty()) {
                        chapters.add(new MangaChapter("remc:" + id, number, str(chapter.get("name")), "ru", REM_SOURCE));
                    }
                }
                Object next = data.get("next");
                if (next == null) break;
                if (entries.isEmpty() || !(next instanceof Long nextPage) || nextPage != page + 1L) {
                    throw new IOException("Некорректный номер следующей страницы глав Remanga");
                }
            }
        }
        return chapters;
    }

    public List<String> fetchPageUrls(MangaChapter chapter) {
        return fetchPageUrls(chapter, false);
    }

    public List<String> fetchDownloadPageUrls(MangaChapter chapter) {
        return fetchPageUrls(chapter, true);
    }

    private List<String> fetchPageUrls(MangaChapter chapter, boolean complete) {
        if (chapter == null) return List.of();
        try {
            String id = chapter.id.startsWith("remc:") ? chapter.id.substring(5) : chapter.id;
            Object root = Json.parse(httpGet(REM_API + "/titles/chapters/" + encodeSegment(id) + "/"));
            return parsePageUrls(root, complete);
        } catch (IOException | IllegalArgumentException ex) {
            throw new IllegalStateException("Не удалось загрузить страницы Remanga", ex);
        }
    }

    static List<String> parsePageUrls(Object root, boolean complete) throws IOException {
        if (!(root instanceof Map<?, ?> data) || !(data.get("pages") instanceof List<?> groups)) {
            throw new IOException("Remanga не вернул страницы главы");
        }
        if (complete && (Boolean.FALSE.equals(data.get("is_open")) || Boolean.TRUE.equals(data.get("is_paid")))) {
            throw new IOException("Глава закрыта источником.");
        }
        List<String> pages = new ArrayList<>();
        for (Object group : groups) {
            if (group instanceof List<?> list && (!complete || !list.isEmpty())) {
                for (Object page : list) addPage(pages, page, complete);
            } else addPage(pages, group, complete);
        }
        return pages;
    }

    private static void addPage(List<String> pages, Object page, boolean complete) throws IOException {
        Object value = page instanceof Map<?, ?> entry ? entry.get("link") : null;
        if (complete && (!(value instanceof String link) || link.isBlank())) {
            throw new IOException("Remanga вернул неполный список страниц главы");
        }
        String link = str(value);
        if (!link.isEmpty()) pages.add(normalizeRemangaUrl(link));
    }

    public static String normalizeRemangaUrl(String link) {
        if (link == null) return "";
        if (link.startsWith("http://") || link.startsWith("https://")) return link;
        if (link.startsWith("//")) return "https:" + link;
        return "https://remanga.org" + (link.startsWith("/") ? "" : "/") + link;
    }

    private static String remangaCover(Object coverObj) {
        if (coverObj instanceof Map) {
            Map<?, ?> c = (Map<?, ?>) coverObj;
            for (String k : new String[]{"mid", "high", "low"}) {
                String v = str(c.get(k));
                if (!v.isEmpty()) {
                    if (v.startsWith("http://") || v.startsWith("https://")) return v;
                    if (v.startsWith("//")) return "https:" + v;
                    return "https://remanga.org" + (v.startsWith("/") ? "" : "/") + v;
                }
            }
        }
        return "";
    }

    private static String name(Object value) {
        return value instanceof Map<?, ?> fields ? str(fields.get("name")) : str(value);
    }

    private static String cleanDescription(String raw) {
        if (raw == null) return "Описание отсутствует.";
        String text = HtmlSanitizer.htmlToPlainText(raw);
        int hr = text.indexOf("---");
        if (hr >= 0) text = text.substring(0, hr);
        text = text.replaceAll("\\[[^\\]]*\\]\\([^)]*\\)", " ");
        text = text.replaceAll("https?://\\S+", " ");
        text = text.replaceAll("\\s+", " ").trim();
        if (text.length() > 450) {
            text = text.substring(0, 450).trim() + "…";
        }
        return text.isEmpty() ? "Описание отсутствует." : text;
    }

    private static String encodeSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString();
    }

    private String httpGet(String urlStr) throws IOException {
        return HTTP.get(urlStr, "User-Agent", USER_AGENT);
    }
}
