package com.luminaread.service.manga;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.manga.MangaItem;
import com.luminaread.util.HtmlSanitizer;
import com.luminaread.util.HttpText;
import com.luminaread.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

public class MangaLibClient {
    private static final String MGL_API_PRIMARY = "https://api.cdnlibs.org/api";
    private static final String MGL_API_SECONDARY = "https://api.imglib.info/api";
    private static final String MGL_ORIGIN = "https://mangalib.me";
    private static final String DEFAULT_DOWNLOAD_SERVER = "https://img3.cdnlibs.org";
    public static final String MGL_SOURCE = "MangaLib (RU)";

    private static final String BROWSER_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36";
    private static final HttpText HTTP = new HttpText(HttpClient.Redirect.NORMAL);

    private final List<String> knownImageServers = new CopyOnWriteArrayList<>(Arrays.asList(
            "https://img3.cdnrulib.link",
            DEFAULT_DOWNLOAD_SERVER,
            "https://img4.cdnrulib.link",
            "https://img2.imglib.info",
            "https://img3.hentaicdn.org",
            "https://img2.hentaicdn.org"
    ));
    private final AtomicBoolean serversDiscovered = new AtomicBoolean(false);
    private volatile String downloadServer = DEFAULT_DOWNLOAD_SERVER;

    public List<String> getKnownImageServers() {
        return Collections.unmodifiableList(new ArrayList<>(knownImageServers));
    }

    public List<MangaItem> search(String query) {
        List<MangaItem> list = new ArrayList<>();
        try {
            ensureServersDiscovered();
            String path = "/manga?page=1&site_id[]=1";
            if (query != null && !query.trim().isEmpty()) {
                path += "&q=" + URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name());
            }
            String json = httpGetWithFailover(path, false);
            Object root = Json.parse(json);
            if (!(root instanceof Map)) throw new IOException("Некорректный ответ MangaLib");
            Object data = ((Map<?, ?>) root).get("data");
            if (!(data instanceof List)) throw new IOException("В ответе MangaLib отсутствует список");
            for (Object o : (List<?>) data) {
                if (!(o instanceof Map)) continue;
                Map<?, ?> m = (Map<?, ?>) o;
                String slugUrl = str(m.get("slug_url"));
                if (slugUrl.isEmpty()) {
                    String slug = str(m.get("slug"));
                    String id = str(m.get("id"));
                    if (!id.isEmpty() && !slug.isEmpty()) slugUrl = id + "--" + slug;
                    else slugUrl = id.isEmpty() ? slug : id;
                }
                if (slugUrl.isEmpty()) continue;
                String name = str(m.get("name"));
                String rusName = str(m.get("rus_name"));
                String title = name.isEmpty() ? rusName : name;
                String coverUrl = extractCover(m.get("cover"));
                String status = extractLabel(m.get("status"));
                String typeLabel = extractLabel(m.get("type"));
                String rating = extractRating(m.get("rating"));
                String desc = typeLabel.isEmpty() ? "Описание на странице тайтла."
                        : typeLabel + (str(m.get("releaseDateString")).isEmpty() ? "" : " • " + str(m.get("releaseDateString")));
                list.add(new MangaItem("mgl:" + slugUrl, title, rusName, desc, coverUrl, MGL_SOURCE, status, rating));
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Не удалось выполнить поиск MangaLib", ex);
        }
        return list;
    }

    public String fetchDescription(MangaItem manga) {
        if (manga == null) return "Описание отсутствует.";
        String slugUrl = manga.id != null && manga.id.startsWith("mgl:") ? manga.id.substring(4) : (manga.id != null ? manga.id : "");
        String desc = fetchDescription(slugUrl);
        return (!desc.isEmpty()) ? desc : (manga.description != null && !manga.description.isEmpty() ? manga.description : "Описание отсутствует.");
    }

    public String fetchDescription(String slugUrl) {
        if (slugUrl == null || slugUrl.isBlank()) return "";
        try {
            String json = httpGetWithFailover("/manga/" + slashEncode(slugUrl) + "?fields[]=summary", true);
            Object root = Json.parse(json);
            if (root instanceof Map) {
                Object dataObj = ((Map<?, ?>) root).get("data");
                if (dataObj instanceof Map) {
                    String text = docText(((Map<?, ?>) dataObj).get("summary"));
                    if (!text.isEmpty()) return cleanDescription(text);
                }
            }
        } catch (Exception ex) {
            java.util.logging.Logger.getLogger(MangaLibClient.class.getName())
                    .log(java.util.logging.Level.FINE, "Полное описание MangaLib недоступно", ex);
        }
        return "";
    }

    public List<MangaChapter> fetchChapters(MangaItem manga) {
        if (manga == null) return new ArrayList<>();
        String slugUrl = manga.id != null && manga.id.startsWith("mgl:") ? manga.id.substring(4) : (manga.id != null ? manga.id : "");
        return fetchChapters(slugUrl);
    }

    public List<MangaChapter> fetchChapters(String slugUrl) {
        List<MangaChapter> chapters = new ArrayList<>();
        if (slugUrl == null || slugUrl.isBlank()) return chapters;
        try {
            String json = httpGetWithFailover("/manga/" + slashEncode(slugUrl) + "/chapters", true);
            Object root = Json.parse(json);
            if (!(root instanceof Map) || !(((Map<?, ?>) root).get("data") instanceof List))
                throw new IOException("Некорректный список глав MangaLib");
            if (root instanceof Map) {
                Object data = ((Map<?, ?>) root).get("data");
                if (data instanceof List) {
                    for (Object o : (List<?>) data) {
                        if (!(o instanceof Map)) continue;
                        Map<?, ?> c = (Map<?, ?>) o;
                        String vol = str(c.get("volume"));
                        String num = str(c.get("number"));
                        if (num.isEmpty()) num = str(c.get("item_number"));
                        if (num.isEmpty()) continue;
                        String chTitle = str(c.get("name"));
                        Branch branch = selectBranch(c.get("branches"));
                        String chId = slugUrl + "|" + vol + "|" + num + "|" + branch.id();
                        boolean availableOffline = branch.availableOffline() && !explicitlyRestricted(c);
                        chapters.add(new MangaChapter(chId, vol, num, chTitle, "ru", MGL_SOURCE, availableOffline));
                    }
                }
            }
        } catch (CancellationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Не удалось загрузить главы MangaLib", ex);
        }
        return chapters;
    }

    public List<String> fetchPageUrls(MangaChapter chapter) {
        if (chapter == null) return new ArrayList<>();
        return fetchPageUrls(chapter.id);
    }

    public List<String> fetchPageUrls(String chapterId) {
        return fetchPageUrls(chapterId, false);
    }

    public List<String> fetchDownloadPageUrls(MangaChapter chapter) {
        if (chapter == null) return List.of();
        if (!chapter.availableOffline) throw new IllegalStateException("Глава закрыта источником.");
        return fetchPageUrls(chapter.id, true);
    }

    private List<String> fetchPageUrls(String chapterId, boolean complete) {
        List<String> pages = new ArrayList<>();
        if (chapterId == null || chapterId.isBlank()) return pages;
        try {
            if (!complete) ensureServersDiscovered();
            String[] parts = chapterId.split("\\|", -1);
            String slugUrl = parts.length > 0 ? parts[0] : "";
            String vol = parts.length > 1 ? parts[1] : "";
            String num = parts.length > 2 ? parts[2] : "";
            String branch = parts.length > 3 ? parts[3] : "";

            List<String> relPaths = fetchRelPaths(slugUrl, num, vol, branch, complete);
            if (!complete && relPaths.isEmpty() && !branch.isEmpty()) {
                relPaths = fetchRelPaths(slugUrl, num, vol, "", false);
            }

            if (!relPaths.isEmpty()) {
                String primaryServer = imageServer(complete);
                for (String rel : relPaths) {
                    String clean = rel.replaceFirst("^//", "").replaceFirst("^/", "");
                    pages.add(primaryServer + "/" + clean);
                }
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Не удалось загрузить страницы MangaLib", ex);
        }
        return pages;
    }

    private List<String> fetchRelPaths(String slugUrl, String num, String vol, String branch, boolean complete) {
        try {
            String path = "/manga/" + slashEncode(slugUrl) + "/chapter?number=" + urlEnc(num) + "&volume=" + urlEnc(vol);
            if (branch != null && !branch.isEmpty()) path += "&branch_id=" + urlEnc(branch);
            String json = complete ? executeGet(MGL_API_PRIMARY + path, true) : httpGetWithFailover(path, true);
            return parsePagePaths(Json.parse(json), complete);
        } catch (Exception ex) {
            throw new IllegalStateException("Не удалось получить страницы MangaLib", ex);
        }
    }

    static List<String> parsePagePaths(Object root, boolean complete) throws IOException {
        List<String> paths = new ArrayList<>();
        if (!(root instanceof Map<?, ?> response) || !(response.get("data") instanceof Map<?, ?> data)) return paths;
        if (complete && explicitlyRestricted(data)) throw new IOException("Глава закрыта источником.");
        if (!(data.get("pages") instanceof List<?> pages)) return paths;
        for (Object page : pages) {
            Object value = page instanceof Map<?, ?> details ? details.get("url") : null;
            if (complete && (!(value instanceof String path) || path.isBlank())) {
                throw new IOException("MangaLib вернул неполный список страниц главы");
            }
            String path = str(value);
            if (!path.isEmpty()) paths.add(path);
        }
        return paths;
    }

    private void ensureServersDiscovered() {
        if (!serversDiscovered.compareAndSet(false, true)) return;
        Thread discovery = new Thread(() -> {
            try {
                String json = httpGetWithFailover("/constants?fields[]=imageServers", true);
                applyImageServers(Json.parse(json));
            } catch (Exception ex) {
                java.util.logging.Logger.getLogger(MangaLibClient.class.getName())
                        .log(java.util.logging.Level.FINE, "Не удалось обнаружить дополнительный сервер изображений", ex);
            }
        }, "MangaLibServerDiscovery");
        discovery.setDaemon(true);
        discovery.start();
    }

    String imageServer(boolean download) {
        return download ? downloadServer : knownImageServers.get(0);
    }

    void applyImageServers(Object root) {
        if (!(root instanceof Map<?, ?> response) || !(response.get("data") instanceof Map<?, ?> data)
                || !(data.get("imageServers") instanceof List<?> servers)) return;
        var discovered = new LinkedHashSet<String>();
        String download = null;
        for (Object item : servers) {
            if (!(item instanceof Map<?, ?> server) || !(server.get("site_ids") instanceof List<?> sites)
                    || sites.stream().noneMatch(site -> "1".equals(str(site)))) continue;
            String url = imageServerUrl(server.get("url"));
            if (url == null) continue;
            discovered.add(url);
            if (download == null && "download".equals(server.get("id"))) download = url;
        }
        downloadServer = download == null ? DEFAULT_DOWNLOAD_SERVER : download;
        var ordered = new ArrayList<>(discovered);
        for (int index = ordered.size() - 1; index >= 0; index--) {
            String url = ordered.get(index);
            knownImageServers.remove(url);
            knownImageServers.add(0, url);
        }
    }

    private static String imageServerUrl(Object value) {
        if (!(value instanceof String url)) return null;
        try {
            URI address = URI.create(url);
            if ("https".equalsIgnoreCase(address.getScheme()) && address.getHost() != null
                    && address.getRawUserInfo() == null && address.getRawQuery() == null
                    && address.getRawFragment() == null) return url.replaceFirst("/+$", "");
        } catch (IllegalArgumentException invalidUrl) {
            // Ignore malformed items while retaining the other advertised servers.
        }
        return null;
    }

    private String httpGetWithFailover(String path, boolean siteScoped) throws IOException {
        String primaryUrl = MGL_API_PRIMARY + path;
        try {
            return executeGet(primaryUrl, siteScoped);
        } catch (IOException exPrimary) {
            String secondaryUrl = MGL_API_SECONDARY + path;
            return executeGet(secondaryUrl, siteScoped);
        }
    }

    private String executeGet(String urlStr, boolean siteScoped) throws IOException {
        if (siteScoped) {
            return HTTP.get(urlStr, "User-Agent", BROWSER_UA, "Referer", MGL_ORIGIN + "/",
                    "Origin", MGL_ORIGIN, "Site-Id", "1");
        }
        return HTTP.get(urlStr, "User-Agent", BROWSER_UA, "Referer", MGL_ORIGIN + "/", "Origin", MGL_ORIGIN);
    }

    private static String extractCover(Object coverObj) {
        if (coverObj instanceof Map) {
            Map<?, ?> c = (Map<?, ?>) coverObj;
            for (String k : new String[]{"default", "md", "thumbnail"}) {
                String v = str(c.get(k));
                if (!v.isEmpty()) {
                    if (v.startsWith("//")) return "https:" + v;
                    if (v.startsWith("/")) return "https://cover.imglib.info" + v;
                    return v;
                }
            }
        }
        return "";
    }

    private static String extractLabel(Object obj) {
        if (obj instanceof Map) return str(((Map<?, ?>) obj).get("label"));
        if (obj instanceof List) {
            StringBuilder sb = new StringBuilder();
            for (Object o : (List<?>) obj) {
                String l = extractLabel(o);
                if (!l.isEmpty()) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(l);
                }
            }
            return sb.toString();
        }
        return str(obj);
    }

    private static String extractRating(Object ratingObj) {
        if (ratingObj instanceof Map) {
            String avg = str(((Map<?, ?>) ratingObj).get("average"));
            if (avg.isEmpty()) avg = str(((Map<?, ?>) ratingObj).get("averageFormated"));
            if (!avg.isEmpty()) return "★ " + avg;
        }
        return "★ —";
    }

    record Branch(String id, boolean availableOffline) {}

    static Branch selectBranch(Object value) {
        if (value instanceof List<?> branches) {
            String firstClosed = null;
            for (Object branch : branches) {
                if (!(branch instanceof Map<?, ?> fields)) continue;
                String id = str(fields.get("branch_id"));
                if (id.isEmpty()) id = str(fields.get("id"));
                if (id.isEmpty()) continue;
                Object open = fields.get("is_open");
                if (open == null || Boolean.TRUE.equals(open)) return new Branch(id, !explicitlyRestricted(fields));
                if (firstClosed == null) firstClosed = id;
            }
            if (firstClosed != null) return new Branch(firstClosed, false);
        }
        return new Branch("", true);
    }

    private static boolean explicitlyRestricted(Map<?, ?> fields) {
        return Boolean.FALSE.equals(fields.get("is_open")) || Boolean.TRUE.equals(fields.get("is_paid"));
    }

    private static String docText(Object node) {
        StringBuilder sb = new StringBuilder();
        collectDocText(node, sb);
        return sb.toString().trim();
    }

    private static void collectDocText(Object node, StringBuilder sb) {
        if (node instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) node;
            if ("text".equals(str(m.get("type")))) {
                String t = str(m.get("text"));
                if (!t.isEmpty()) {
                    if (sb.length() > 0 && !sb.toString().endsWith(" ")) sb.append(' ');
                    sb.append(t);
                }
            }
            Object content = m.get("content");
            if (content != null) collectDocText(content, sb);
            if ("paragraph".equals(str(m.get("type"))) || "hardBreak".equals(str(m.get("type")))) {
                sb.append(' ');
            }
        } else if (node instanceof List) {
            for (Object o : (List<?>) node) collectDocText(o, sb);
        }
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

    private static String slashEncode(String s) {
        if (s == null) return "";
        try {
            return URLEncoder.encode(s, "UTF-8").replace("%2F", "/").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    private static String urlEnc(String s) {
        if (s == null) return "";
        try {
            return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return s;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString();
    }
}
