package com.luminaread.parser;

import com.luminaread.model.BookContent;
import com.luminaread.model.Chapter;
import com.luminaread.util.CharsetDetector;
import com.luminaread.util.HtmlSanitizer;
import com.luminaread.util.ZipDirectory;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

public class EpubParser implements BookParser {
    private static final long MAX_ARCHIVE_BYTES = 128L * 1024 * 1024;
    private static final long MAX_ENTRY_BYTES = 64L * 1024 * 1024;
    private static final long MAX_EXPANDED_BYTES = 128L * 1024 * 1024;
    private static final int MAX_ENTRIES = 10000;

    private static final class ArchiveLimitException extends IOException {
        ArchiveLimitException(String message) { super(message); }
    }

    private static final class ArchiveBudget {
        private long total;
        private int entries;

        void entry() throws ArchiveLimitException {
            if (++entries > MAX_ENTRIES) throw new ArchiveLimitException("Слишком много файлов в EPUB");
        }

        byte[] read(InputStream input) throws IOException {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            long size = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > MAX_ENTRY_BYTES - size || count > MAX_EXPANDED_BYTES - total)
                    throw new ArchiveLimitException("Размер распакованного EPUB превышает допустимый предел");
                output.write(buffer, 0, count);
                size += count;
                total += count;
            }
            return output.toByteArray();
        }
    }
    private static final Pattern IMG_SRC_PATTERN =
            Pattern.compile("(<img[^>]+src\\s*=\\s*[\"'])([^\"']+)([\"'][^>]*>)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SVG_IMAGE_PATTERN =
            Pattern.compile("<image[^>]+(?:xlink:href|href)\\s*=\\s*[\"']([^\"']+)[\"'][^>]*/?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern H1_H3_PATTERN =
            Pattern.compile("<h[1-4][^>]*>(.*?)</h[1-4]>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    @Override
    public boolean supports(File file, String formatHint) {
        if (formatHint != null && "EPUB".equalsIgnoreCase(formatHint)) {
            return true;
        }
        if (file != null && file.getName().toLowerCase(Locale.ROOT).endsWith(".epub")) {
            return true;
        }
        return false;
    }

    @Override
    public String getSupportedFormat() {
        return "EPUB";
    }

    @Override
    public BookContent parse(File file) throws Exception {
        Map<String, byte[]> zipEntries = readZipEntriesRobust(file);

        if (zipEntries.isEmpty()) {
            return new TxtMarkdownParser().parse(file);
        }

        BookContent content = new BookContent();
        content.setTitle(stripExt(file.getName()));
        content.setAuthor("Неизвестный автор");

        Map<String, String> imageUriByEntryPath = new HashMap<>();
        for (Map.Entry<String, byte[]> e : zipEntries.entrySet()) {
            String path = e.getKey();
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                    || lower.endsWith(".gif") || lower.endsWith(".svg") || lower.endsWith(".webp")) {
                if (!lower.endsWith(".svg")) {
                    if (content.getCoverImage() == null) content.setCoverImage(e.getValue());
                    if (content.getCoverImage() == null && lower.contains("cover")) {
                        content.setCoverImage(e.getValue());
                    }
                }
                if (!lower.endsWith(".svg")) {
                    byte[] bytes = e.getValue();
                    String extension = lower.substring(lower.lastIndexOf('.'));
                    if (extension.equals(".webp")) {
                        var image = com.luminaread.service.MediaCacheService.getInstance().decodeBytes(bytes);
                        if (image != null) {
                            var output = new ByteArrayOutputStream();
                            if (javax.imageio.ImageIO.write(image, "png", output)) {
                                bytes = output.toByteArray();
                                extension = ".png";
                            }
                        }
                    }
                    imageUriByEntryPath.put(path, BookImages.save(bytes, extension).toUri().toString());
                }
            }
        }

        String opfPath = findOpfPath(zipEntries);
        List<String> spineFiles = new ArrayList<>();
        Map<String, String> tocTitlesByHref = new HashMap<>();

        if (opfPath != null && zipEntries.containsKey(opfPath)) {
            String opfDir = getParentDir(opfPath);
            String opfXml = cleanXmlProlog(CharsetDetector.decodeBytes(zipEntries.get(opfPath)));
            parseOpf(opfXml, opfDir, zipEntries, content, spineFiles, tocTitlesByHref);
        }

        if (spineFiles.isEmpty()) {
            for (String path : zipEntries.keySet()) {
                String lower = path.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm")
                        || (lower.endsWith(".xml") && !lower.endsWith("container.xml") && !lower.contains(".opf"))) {
                    if (!lower.contains("toc") && !lower.contains("nav")) {
                        spineFiles.add(path);
                    }
                }
            }
        }

        int chapterIndex = 0;
        // Different spelling/case can resolve to the same archive entry.
        java.util.Set<byte[]> processedEntries = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        var queuedPaths = new java.util.HashSet<>(spineFiles);
        for (int next = 0; next < spineFiles.size(); next++) {
            String chapterPath = spineFiles.get(next);
            byte[] chBytes = findEntryBytesFlexible(zipEntries, chapterPath);
            if (chBytes == null || !processedEntries.add(chBytes)) continue;

            String rawXhtml = CharsetDetector.decodeBytes(chBytes);
            String chapterDir = getParentDir(chapterPath);

            rawXhtml = convertSvgImagesToImgTags(rawXhtml);
            String bodyHtml = HtmlSanitizer.sanitizeBodyFragment(rawXhtml);
            HtmlPages.checkDepth(bodyHtml);
            bodyHtml = rewriteBookLinks(rewriteImageSources(bodyHtml, chapterDir, imageUriByEntryPath),
                    chapterDir, target -> {
                        if (zipEntries.containsKey(target) && queuedPaths.add(target)) spineFiles.add(target);
                    });

            String plainText = HtmlSanitizer.htmlToPlainText(bodyHtml);
            boolean hasImg = bodyHtml.toLowerCase(Locale.ROOT).contains("<img");
            if (plainText.isBlank() && !hasImg) {
                continue;
            }

            String chTitle = tocTitlesByHref.get(chapterPath);
            if (chTitle == null || chTitle.isBlank()) {
                chTitle = extractHeadingFromHtml(rawXhtml);
            }
            if (chTitle == null || chTitle.isBlank()) {
                chTitle = "Глава " + (chapterIndex + 1);
            }

            if (plainText.isBlank() && hasImg) {
                plainText = "[" + chTitle + " — Иллюстрация]";
            }

            content.addChapter(new Chapter(chapterIndex++, chTitle, bodyHtml, plainText, chapterPath));
        }

        if (content.getChapters().isEmpty()) {
            for (Map.Entry<String, byte[]> entry : zipEntries.entrySet()) {
                String lower = entry.getKey().toLowerCase(Locale.ROOT);
                if (lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xml")) {
                    if (lower.endsWith("container.xml") || lower.endsWith(".opf") || lower.endsWith(".ncx")) continue;
                    String raw = convertSvgImagesToImgTags(CharsetDetector.decodeBytes(entry.getValue()));
                    String body = rewriteImageSources(HtmlSanitizer.sanitizeBodyFragment(raw), getParentDir(entry.getKey()), imageUriByEntryPath);
                    HtmlPages.checkDepth(body);
                    String plain = HtmlSanitizer.htmlToPlainText(body);
                    if (!plain.isBlank() || body.toLowerCase(Locale.ROOT).contains("<img")) {
                        content.addChapter(new Chapter(chapterIndex++, "Раздел " + (chapterIndex), body,
                                plain.isBlank() ? "Иллюстрация" : plain, entry.getKey()));
                    }
                }
            }
        }

        if (content.getChapters().isEmpty() && !imageUriByEntryPath.isEmpty()) {
            List<String> sortedImgPaths = new ArrayList<>(imageUriByEntryPath.keySet());
            sortedImgPaths.sort(String.CASE_INSENSITIVE_ORDER);
            for (String imgKey : sortedImgPaths) {
                String uri = imageUriByEntryPath.get(imgKey);
                String pageTitle = "Страница " + (chapterIndex + 1);
                String html = "<div style='text-align:center; margin:10px 0;'><img src='" + uri + "'/></div>";
                content.addChapter(new Chapter(chapterIndex++, pageTitle, html, pageTitle));
            }
        }

        return content;
    }

    private Map<String, byte[]> readZipEntriesRobust(File file) throws IOException {
        if (Files.size(file.toPath()) > MAX_ARCHIVE_BYTES)
            throw new ArchiveLimitException("Размер файла EPUB превышает допустимый предел");

        ZipDirectory.check(file.toPath(), MAX_ENTRIES);
        Charset[] charsetsToTry = {
                StandardCharsets.UTF_8,
                Charset.isSupported("CP866") ? Charset.forName("CP866") : StandardCharsets.ISO_8859_1,
                Charset.isSupported("windows-1251") ? Charset.forName("windows-1251") : StandardCharsets.ISO_8859_1
        };

        for (Charset cs : charsetsToTry) {
            Map<String, byte[]> zipEntries = new LinkedHashMap<>();
            ArchiveBudget budget = new ArchiveBudget();
            try (ZipFile zf = new ZipFile(file, cs)) {
                Enumeration<? extends ZipEntry> entries = zf.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    budget.entry();
                    if (!entry.isDirectory()) {
                        try (InputStream is = zf.getInputStream(entry)) {
                            zipEntries.put(normalizePath(entry.getName()), budget.read(is));
                        }
                    }
                }
                if (!zipEntries.isEmpty()) {
                    return zipEntries;
                }
            } catch (ArchiveLimitException ex) {
                throw ex;
            } catch (Exception ex) {
                java.util.logging.Logger.getLogger(EpubParser.class.getName())
                        .log(java.util.logging.Level.FINE, "Не удалось прочитать EPUB в выбранной кодировке имён", ex);
            }
        }

        Map<String, byte[]> zipEntries = new LinkedHashMap<>();
        ArchiveBudget budget = new ArchiveBudget();
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(file))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                budget.entry();
                byte[] bytes = budget.read(zis);
                if (!entry.isDirectory()) zipEntries.put(normalizePath(entry.getName()), bytes);
            }
        } catch (ArchiveLimitException ex) {
            throw ex;
        } catch (Exception ex) {
            java.util.logging.Logger.getLogger(EpubParser.class.getName())
                    .log(java.util.logging.Level.FINE, "Не удалось прочитать EPUB как поток ZIP", ex);
        }
        return zipEntries;
    }

    private byte[] findEntryBytesFlexible(Map<String, byte[]> zipEntries, String path) {
        byte[] exact = zipEntries.get(path);
        if (exact != null) return exact;
        for (Map.Entry<String, byte[]> e : zipEntries.entrySet()) {
            if (e.getKey().equalsIgnoreCase(path) || e.getKey().endsWith("/" + path)) {
                return e.getValue();
            }
        }
        return null;
    }

    private String convertSvgImagesToImgTags(String rawHtml) {
        if (rawHtml == null || !rawHtml.toLowerCase(Locale.ROOT).contains("<image")) {
            return rawHtml;
        }
        return SVG_IMAGE_PATTERN.matcher(rawHtml).replaceAll("<img src=\"$1\" />");
    }

    private String findOpfPath(Map<String, byte[]> zipEntries) {
        byte[] containerBytes = findEntryBytesFlexible(zipEntries, "META-INF/container.xml");
        if (containerBytes != null) {
            try {
                String xml = cleanXmlProlog(CharsetDetector.decodeBytes(containerBytes));
                Document doc = parseXml(xml);
                List<Element> rootfiles = findElementsByLocalName(doc.getDocumentElement(), "rootfile");
                if (!rootfiles.isEmpty()) {
                    String fullPath = rootfiles.get(0).getAttribute("full-path");
                    if (fullPath != null && !fullPath.isBlank()) {
                        return normalizePath(fullPath);
                    }
                }
            } catch (Exception ex) {
                java.util.logging.Logger.getLogger(EpubParser.class.getName())
                        .log(java.util.logging.Level.FINE, "Не удалось прочитать указатель EPUB; ищем файл книги", ex);
            }
        }
        for (String key : zipEntries.keySet()) {
            if (key.toLowerCase(Locale.ROOT).endsWith(".opf")) {
                return key;
            }
        }
        return null;
    }

    private void parseOpf(String opfXml, String opfDir, Map<String, byte[]> zipEntries,
                          BookContent content, List<String> spineFiles, Map<String, String> tocTitlesByHref) {
        try {
            Document doc = parseXml(opfXml);
            Element root = doc.getDocumentElement();

            String title = findTagTextByLocalName(root, "title");
            if (!title.isBlank()) content.setTitle(title);

            String creator = findTagTextByLocalName(root, "creator");
            if (!creator.isBlank()) content.setAuthor(creator);

            String desc = findTagTextByLocalName(root, "description");
            if (!desc.isBlank()) content.setDescription(HtmlSanitizer.htmlToPlainText(desc));

            String lang = findTagTextByLocalName(root, "language");
            if (!lang.isBlank()) content.setLanguage(lang);

            Map<String, String> manifestById = new HashMap<>();
            String ncxPath = null;
            List<Element> items = findElementsByLocalName(root, "item");
            for (Element itemEl : items) {
                String id = itemEl.getAttribute("id");
                String href = itemEl.getAttribute("href");
                String mediaType = itemEl.getAttribute("media-type");
                String props = itemEl.getAttribute("properties");
                if (id != null && href != null && !href.isBlank()) {
                    int hashIdx = href.indexOf('#');
                    String cleanHref = hashIdx >= 0 ? href.substring(0, hashIdx) : href;
                    String resolved = resolveRelativePath(opfDir, decodeUrlPath(cleanHref));
                    manifestById.put(id, resolved);

                    if ("application/x-dtbncx+xml".equalsIgnoreCase(mediaType) || resolved.toLowerCase(Locale.ROOT).endsWith(".ncx")) {
                        ncxPath = resolved;
                    }
                    if (props != null && props.contains("cover-image")) {
                        byte[] cov = findEntryBytesFlexible(zipEntries, resolved);
                        if (cov != null) content.setCoverImage(cov);
                    }
                }
            }

            List<Element> itemrefs = findElementsByLocalName(root, "itemref");
            for (Element refEl : itemrefs) {
                String idref = refEl.getAttribute("idref");
                String targetPath = manifestById.get(idref);
                if (targetPath != null && !spineFiles.contains(targetPath)) {
                    spineFiles.add(targetPath);
                }
            }

            if (ncxPath != null) {
                byte[] ncxBytes = findEntryBytesFlexible(zipEntries, ncxPath);
                if (ncxBytes != null) {
                    parseNcxToc(cleanXmlProlog(CharsetDetector.decodeBytes(ncxBytes)), getParentDir(ncxPath), tocTitlesByHref);
                }
            }
        } catch (Exception ex) {
            java.util.logging.Logger.getLogger(EpubParser.class.getName())
                    .log(java.util.logging.Level.FINE, "Не удалось прочитать метаданные EPUB", ex);
        }
    }

    private void parseNcxToc(String ncxXml, String ncxDir, Map<String, String> tocTitlesByHref) {
        try {
            Document doc = parseXml(ncxXml);
            List<Element> navPoints = findElementsByLocalName(doc.getDocumentElement(), "navPoint");
            for (Element np : navPoints) {
                String label = findTagTextByLocalName(np, "text");
                List<Element> contents = findElementsByLocalName(np, "content");
                if (!contents.isEmpty()) {
                    String src = contents.get(0).getAttribute("src");
                    if (src != null && !src.isBlank()) {
                        int hash = src.indexOf('#');
                        String cleanSrc = hash >= 0 ? src.substring(0, hash) : src;
                        String fullPath = resolveRelativePath(ncxDir, decodeUrlPath(cleanSrc));
                        if (!label.isBlank() && !tocTitlesByHref.containsKey(fullPath)) {
                            tocTitlesByHref.put(fullPath, label);
                        }
                    }
                }
            }
        } catch (Exception ex) {
            java.util.logging.Logger.getLogger(EpubParser.class.getName())
                    .log(java.util.logging.Level.FINE, "Не удалось прочитать оглавление EPUB", ex);
        }
    }

    private List<Element> findElementsByLocalName(Element root, String localName) {
        List<Element> matched = new ArrayList<>();
        if (root == null) return matched;
        NodeList all = root.getElementsByTagName("*");
        String suffix = ":" + localName.toLowerCase(Locale.ROOT);
        for (int i = 0; i < all.getLength(); i++) {
            Node n = all.item(i);
            if (n instanceof Element el) {
                String tag = el.getTagName().toLowerCase(Locale.ROOT);
                if (tag.equals(localName.toLowerCase(Locale.ROOT)) || tag.endsWith(suffix)) {
                    matched.add(el);
                }
            }
        }
        return matched;
    }

    private String findTagTextByLocalName(Element root, String localName) {
        List<Element> els = findElementsByLocalName(root, localName);
        for (Element el : els) {
            String txt = HtmlSanitizer.normalizeInlineWhitespace(el.getTextContent()).trim();
            if (!txt.isEmpty()) {
                return txt;
            }
        }
        return "";
    }

    private static final Pattern BOOK_LINK = Pattern.compile(
            "(?i)(<a\\b[^>]*?\\s+href\\s*=\\s*)(['\"])(.*?)\\2");

    private String rewriteBookLinks(String html, String directory, java.util.function.Consumer<String> include) {
        return BOOK_LINK.matcher(html).replaceAll(match -> {
            String href = HtmlSanitizer.decodeBasicEntities(match.group(3));
            int hash = href.indexOf('#');
            if (hash <= 0 || hash == href.length() - 1) return Matcher.quoteReplacement(match.group());
            String path = href.substring(0, hash);
            if (path.contains(":") || path.startsWith("/") || path.contains("\\") || path.contains("?")) {
                return Matcher.quoteReplacement(match.group());
            }
            String destination = resolveRelativePath(directory, decodeUrlPath(path));
            String lower = destination.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".xhtml") && !lower.endsWith(".html") && !lower.endsWith(".htm")) {
                return Matcher.quoteReplacement(match.group());
            }
            include.accept(destination);
            var encoder = java.util.Base64.getUrlEncoder().withoutPadding();
            var utf8 = java.nio.charset.StandardCharsets.UTF_8;
            String reference = encoder.encodeToString(destination.getBytes(utf8)) + "."
                    + encoder.encodeToString(href.substring(hash + 1).getBytes(utf8));
            return Matcher.quoteReplacement(match.group(1) + "'#epub:" + reference + "'");
        });
    }

    private String rewriteImageSources(String html, String chapterDir, Map<String, String> imageUriByEntryPath) {
        Matcher m = IMG_SRC_PATTERN.matcher(html);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String rawSrc = m.group(2);
            String resolved = resolveRelativePath(chapterDir, decodeUrlPath(rawSrc));
            String fileUri = imageUriByEntryPath.get(resolved);
            if (fileUri == null) {
                String fileNameOnly = resolved.contains("/") ? resolved.substring(resolved.lastIndexOf('/') + 1) : resolved;
                for (Map.Entry<String, String> entry : imageUriByEntryPath.entrySet()) {
                    if (entry.getKey().endsWith(fileNameOnly)) {
                        fileUri = entry.getValue();
                        break;
                    }
                }
            }
            if (fileUri != null) {
                String replacement = "<div style='text-align:center; margin:10px 0;'><img src='" + fileUri + "'/></div>";
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            } else {
                m.appendReplacement(sb, "");
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private String extractHeadingFromHtml(String html) {
        Matcher m = H1_H3_PATTERN.matcher(html);
        if (m.find()) {
            String h = HtmlSanitizer.htmlToPlainText(m.group(1));
            if (!h.isBlank() && h.length() <= 120) {
                return h;
            }
        }
        return "";
    }

    private String cleanXmlProlog(String xml) {
        if (xml == null) return "";
        int firstLt = xml.indexOf('<');
        return firstLt > 0 ? xml.substring(firstLt) : xml;
    }

    private Document parseXml(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        factory.setValidating(false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new InputSource(new StringReader(xml)));
    }

    private String normalizePath(String path) {
        if (path == null) return "";
        String p = path.replace('\\', '/');
        while (p.startsWith("/")) p = p.substring(1);
        List<String> parts = new ArrayList<>();
        for (String seg : p.split("/")) {
            if (seg.isEmpty() || ".".equals(seg)) continue;
            if ("..".equals(seg)) {
                if (!parts.isEmpty()) parts.remove(parts.size() - 1);
            } else {
                parts.add(seg);
            }
        }
        return String.join("/", parts);
    }

    private String getParentDir(String path) {
        int slash = path.lastIndexOf('/');
        return slash > 0 ? path.substring(0, slash) : "";
    }

    private String resolveRelativePath(String baseDir, String relativeHref) {
        if (baseDir == null || baseDir.isEmpty()) {
            return normalizePath(relativeHref);
        }
        return normalizePath(baseDir + "/" + relativeHref);
    }

    private String decodeUrlPath(String raw) {
        if (raw == null) return "";
        try {
            return java.net.URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return raw;
        }
    }

    private String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
