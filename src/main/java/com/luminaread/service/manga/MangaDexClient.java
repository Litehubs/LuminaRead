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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

/**
 * Dedicated API client for MangaDex.
 */
public class MangaDexClient {

    public static final String MD_SOURCE = "MangaDex";
    private static final int FEED_PAGE_SIZE = 500;
    private static final int FEED_WINDOW = 10_000;

    private static final String USER_AGENT = "LuminaRead (+https://github.com/Litehubs/LuminaRead)";
    private static final HttpText HTTP = new HttpText(HttpClient.Redirect.NEVER);

    public List<MangaItem> search(String query) {
        List<MangaItem> list = new ArrayList<>();
        try {
            String apiUrl = "https://api.mangadex.org/manga?limit=24&includes[]=cover_art&order[followedCount]=desc";
            if (query != null && !query.trim().isEmpty()) {
                apiUrl += "&title=" + URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name());
            }
            String json = httpGet(apiUrl);
            Object root = Json.parse(json);
            if (!(root instanceof Map)) throw new IOException("Некорректный ответ MangaDex");
            Object data = ((Map<?, ?>) root).get("data");
            if (!(data instanceof List)) throw new IOException("В ответе MangaDex отсутствует список");
            for (Object o : (List<?>) data) {
                if (!(o instanceof Map)) continue;
                Map<?, ?> m = (Map<?, ?>) o;
                Object attrs = m.get("attributes");
                if (!(attrs instanceof Map)) continue;
                Map<?, ?> a = (Map<?, ?>) attrs;

                String id = str(m.get("id"));
                String title = pickTitle((Map<?, ?>) a.get("title"));
                String rusTitle = pickAltTitleRu(a.get("altTitles"));
                String desc = pickDescription(a.get("description"));
                String fileName = coverFileName(m.get("relationships"));
                String coverUrl = fileName.isEmpty() ? "" : "https://uploads.mangadex.org/covers/" + id + "/" + fileName + ".256.jpg";
                String status = statusLabel(str(a.get("status")));
                list.add(new MangaItem(id, title, rusTitle, desc, coverUrl, MD_SOURCE, status, "★ MD"));
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Не удалось выполнить поиск MangaDex", ex);
        }
        return list;
    }

    public String fetchDescription(MangaItem manga) {
        if (manga == null) return "Описание отсутствует.";
        return (manga.description != null && !manga.description.isEmpty()) ? manga.description : "Описание отсутствует.";
    }

    public List<MangaChapter> fetchChapters(MangaItem manga) {
        if (manga == null) return List.of();
        try {
            return readFeed(manga.id, this::httpGet);
        } catch (IOException | IllegalArgumentException ex) {
            throw new IllegalStateException("Не удалось загрузить главы MangaDex", ex);
        }
    }

    static List<MangaChapter> readFeed(String id, ChapterResponse response) throws IOException {
        List<MangaChapter> chapters = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        String url = "https://api.mangadex.org/manga/" + id
                + "/feed?translatedLanguage[]=ru&translatedLanguage[]=en&order[chapter]=asc&includes[]=scanlation_group";
        for (int offset = 0; offset < FEED_WINDOW; ) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            int limit = Math.min(FEED_PAGE_SIZE, FEED_WINDOW - offset);
            Object root = Json.parse(response.get(url + "&limit=" + limit + "&offset=" + offset));
            if (!(root instanceof Map<?, ?> data) || !(data.get("data") instanceof List<?> page)
                    || !(data.get("total") instanceof Number total)
                    || !(data.get("offset") instanceof Number pageOffset) || pageOffset.intValue() != offset
                    || page.size() > limit || total.longValue() < 0) {
                throw new IOException("Некорректная страница глав MangaDex");
            }
            for (Object item : page) {
                if (!(item instanceof Map<?, ?> chapter) || !(chapter.get("attributes") instanceof Map<?, ?> attributes)) {
                    throw new IOException("Некорректная глава MangaDex");
                }
                String chapterId = str(chapter.get("id"));
                if (chapterId.isEmpty() || !ids.add(chapterId)) {
                    throw new IOException("MangaDex вернул главу с отсутствующим или повторным идентификатором");
                }
                if (str(attributes.get("externalUrl")).isEmpty()) {
                    chapters.add(readChapter(chapterId, attributes, chapter.get("relationships")));
                }
            }
            offset += page.size();
            if (offset >= total.longValue()) return chapters;
            if (page.isEmpty()) break;
        }
        throw new IOException("MangaDex вернул неполный список глав");
    }

    private static MangaChapter readChapter(String id, Map<?, ?> attributes, Object relationships) {
        String number = str(attributes.get("chapter"));
        String volume = str(attributes.get("volume"));
        String title = str(attributes.get("title"));
        String language = str(attributes.get("translatedLanguage"));
        String group = extractScanlationGroupName(relationships);
        if (!group.isEmpty()) title = title.isEmpty() ? "[" + group + "]" : title + " [" + group + "]";
        return new MangaChapter(id, volume, number, title, language, MD_SOURCE);
    }

    public List<String> fetchPageUrls(MangaChapter chapter) {
        return fetchPageUrls(chapter, false);
    }

    public List<String> fetchDownloadPageUrls(MangaChapter chapter) {
        return fetchPageUrls(chapter, true);
    }

    private List<String> fetchPageUrls(MangaChapter chapter, boolean complete) {
        if (chapter == null) return new ArrayList<>();
        try {
            String json = httpGet("https://api.mangadex.org/at-home/server/" + chapter.id);
            return parsePageUrls(Json.parse(json), complete);
        } catch (Exception ex) {
            throw new IllegalStateException("Не удалось загрузить страницы MangaDex", ex);
        }
    }

    static List<String> parsePageUrls(Object root, boolean complete) throws IOException {
        List<String> pages = new ArrayList<>();
        if (!(root instanceof Map<?, ?> response) || !(response.get("chapter") instanceof Map<?, ?> chapter)) return pages;
        Object baseUrl = response.get("baseUrl");
        Object hash = chapter.get("hash");
        List<?> saver = chapter.get("dataSaver") instanceof List<?> list ? list : List.of();
        List<?> full = chapter.get("data") instanceof List<?> list ? list : List.of();
        boolean usesSaver = !saver.isEmpty();
        List<?> files = usesSaver ? saver : full;
        if (complete && (!nonemptyString(baseUrl) || !nonemptyString(hash)
                || usesSaver && !full.isEmpty() && saver.size() != full.size())) {
            throw new IOException("MangaDex вернул неполный список страниц главы");
        }
        String mode = usesSaver ? "/data-saver/" : "/data/";
        for (Object file : files) {
            if (complete && !nonemptyString(file)) throw new IOException("MangaDex вернул неполный список страниц главы");
            pages.add(str(baseUrl) + mode + str(hash) + "/" + str(file));
        }
        return pages;
    }

    private static boolean nonemptyString(Object value) {
        return value instanceof String text && !text.isBlank();
    }

    private static String pickTitle(Map<?, ?> titleMap) {
        if (titleMap == null || titleMap.isEmpty()) return "Без названия";
        for (String p : new String[]{"en", "ru", "ja", "ko"}) {
            Object v = titleMap.get(p);
            if (v != null && !v.toString().trim().isEmpty()) return v.toString();
        }
        for (Object v : titleMap.values()) {
            if (v != null && !v.toString().trim().isEmpty()) return v.toString();
        }
        return "Без названия";
    }

    private static String pickAltTitleRu(Object altTitles) {
        if (altTitles instanceof List) {
            for (Object at : (List<?>) altTitles) {
                if (at instanceof Map) {
                    Object v = ((Map<?, ?>) at).get("ru");
                    if (v != null && !v.toString().trim().isEmpty()) return v.toString();
                }
            }
        }
        return "";
    }

    private static String pickDescription(Object descObj) {
        if (descObj instanceof Map) {
            Map<?, ?> descMap = (Map<?, ?>) descObj;
            for (String p : new String[]{"ru", "en"}) {
                Object v = descMap.get(p);
                if (v != null && !v.toString().trim().isEmpty()) {
                    return cleanDescription(v.toString());
                }
            }
            for (Object v : descMap.values()) {
                if (v != null && !v.toString().trim().isEmpty()) {
                    return cleanDescription(v.toString());
                }
            }
        }
        return "Описание отсутствует.";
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

    private static String coverFileName(Object relationships) {
        if (relationships instanceof List) {
            for (Object r : (List<?>) relationships) {
                if (r instanceof Map) {
                    Map<?, ?> rm = (Map<?, ?>) r;
                    if ("cover_art".equals(str(rm.get("type")))) {
                        Object attrs = rm.get("attributes");
                        if (attrs instanceof Map) {
                            String fn = str(((Map<?, ?>) attrs).get("fileName"));
                            if (!fn.isEmpty()) return fn;
                        }
                    }
                }
            }
        }
        return "";
    }

    private static String extractScanlationGroupName(Object relationships) {
        if (relationships instanceof List) {
            for (Object r : (List<?>) relationships) {
                if (r instanceof Map) {
                    Map<?, ?> rm = (Map<?, ?>) r;
                    if ("scanlation_group".equals(str(rm.get("type")))) {
                        Object attrs = rm.get("attributes");
                        if (attrs instanceof Map) {
                            String name = str(((Map<?, ?>) attrs).get("name"));
                            if (!name.isEmpty()) return name;
                        }
                    }
                }
            }
        }
        return "";
    }

    private static String statusLabel(String s) {
        if (s == null) return "";
        switch (s) {
            case "ongoing": return "Онгоинг";
            case "completed": return "Завершён";
            case "hiatus": return "Хиатус";
            case "cancelled": return "Отменён";
            default: return s;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString();
    }

    private String httpGet(String urlStr) throws IOException {
        return HTTP.get(urlStr, "User-Agent", USER_AGENT);
    }
}
