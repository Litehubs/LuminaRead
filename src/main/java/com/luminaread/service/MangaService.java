package com.luminaread.service;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.manga.MangaItem;
import com.luminaread.model.manga.MangaSearchResult;
import com.luminaread.service.catalog.CatalogPreferences;
import com.luminaread.service.manga.MangaDexClient;
import com.luminaread.service.manga.MangaLibClient;
import com.luminaread.service.manga.MangaPageData;
import com.luminaread.service.manga.MangaStateRepository;
import com.luminaread.service.manga.RemangaClient;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Facade coordinating manga source clients (MangaLib, Remanga, MangaDex),
 * disk state persistence, and media cache decoding.
 */
public class MangaService implements IMangaService {

    private final MangaLibClient mangaLibClient;
    private final RemangaClient remangaClient;
    private final MangaDexClient mangaDexClient;
    private final MangaStateRepository stateRepository;
    private final IMediaCacheService mediaCacheService;

    public MangaService() {
        this(new MangaLibClient(), new RemangaClient(), new MangaDexClient(),
                new MangaStateRepository(), MediaCacheService.getInstance());
    }

    public MangaService(IMediaCacheService mediaCacheService) {
        this(new MangaLibClient(), new RemangaClient(), new MangaDexClient(),
                new MangaStateRepository(), mediaCacheService);
    }

    public MangaService(MangaLibClient mangaLibClient,
                        RemangaClient remangaClient,
                        MangaDexClient mangaDexClient,
                        MangaStateRepository stateRepository,
                        IMediaCacheService mediaCacheService) {
        this.mangaLibClient = mangaLibClient != null ? mangaLibClient : new MangaLibClient();
        this.remangaClient = remangaClient != null ? remangaClient : new RemangaClient();
        this.mangaDexClient = mangaDexClient != null ? mangaDexClient : new MangaDexClient();
        this.stateRepository = stateRepository != null ? stateRepository : new MangaStateRepository();
        this.mediaCacheService = mediaCacheService != null ? mediaCacheService : MediaCacheService.getInstance();
    }

    @Override
    public List<MangaItem> searchManga(String query, String sourceFilter) {
        MangaSearchResult result = searchMangaDetailed(query, sourceFilter);
        if (!result.failedSources().isEmpty()) {
            throw new IllegalStateException("Не удалось выполнить поиск: " + String.join(", ", result.failedSources()));
        }
        return result.items();
    }

    @Override
    public MangaSearchResult searchMangaDetailed(String query, String sourceFilter) {
        List<MangaItem> results = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        String q = (query == null || query.trim().isEmpty()) ? "" : query.trim();
        boolean all = sourceFilter == null || "Все источники".equals(sourceFilter);

        if (all || sourceFilter.contains("MangaLib")) {
            searchSource("MangaLib", () -> mangaLibClient.search(q), results, failures);
        }
        if (all || sourceFilter.contains("Remanga")) {
            searchSource("Remanga", () -> remangaClient.search(q), results, failures);
        }
        if (all || sourceFilter.contains("MangaDex")) {
            searchSource("MangaDex", () -> mangaDexClient.search(q), results, failures);
        }
        return new MangaSearchResult(results, failures);
    }

    private static void searchSource(String name, java.util.function.Supplier<List<MangaItem>> request,
                                     List<MangaItem> results, List<String> failures) {
        try {
            results.addAll(request.get());
        } catch (RuntimeException ex) {
            java.util.logging.Logger.getLogger(MangaService.class.getName())
                    .log(java.util.logging.Level.WARNING, "Ошибка поиска в " + name, ex);
            failures.add(name);
        }
    }

    @Override
    public String fetchDescription(MangaItem manga) {
        if (manga == null) return "Описание отсутствует.";
        if (manga.source.startsWith("MangaLib")) {
            return mangaLibClient.fetchDescription(manga);
        } else if (manga.source.startsWith("Remanga")) {
            return remangaClient.fetchDescription(manga);
        } else if ("MangaDex".equals(manga.source)) {
            return mangaDexClient.fetchDescription(manga);
        }
        return manga.description != null && !manga.description.isEmpty() ? manga.description : "Описание отсутствует.";
    }

    @Override
    public List<MangaChapter> fetchChapters(MangaItem manga) {
        if (manga == null) return new ArrayList<>();
        if ("MangaDex".equals(manga.source)) {
            return mangaDexClient.fetchChapters(manga);
        } else if (manga.source.startsWith("MangaLib")) {
            return mangaLibClient.fetchChapters(manga);
        } else if (manga.source.startsWith("Remanga")) {
            return remangaClient.fetchChapters(manga);
        }
        return new ArrayList<>();
    }

    @Override
    public List<String> fetchPageUrls(MangaChapter chapter) {
        if (chapter == null) return new ArrayList<>();
        if ("MangaDex".equals(chapter.source)) {
            return mangaDexClient.fetchPageUrls(chapter);
        } else if (chapter.source.startsWith("MangaLib")) {
            return mangaLibClient.fetchPageUrls(chapter);
        } else if (chapter.source.startsWith("Remanga")) {
            return remangaClient.fetchPageUrls(chapter);
        }
        return new ArrayList<>();
    }

    @Override
    public List<String> fetchDownloadPageUrls(MangaChapter chapter) {
        if (chapter == null) return List.of();
        if ("MangaDex".equals(chapter.source)) return mangaDexClient.fetchDownloadPageUrls(chapter);
        if (chapter.source.startsWith("MangaLib")) return mangaLibClient.fetchDownloadPageUrls(chapter);
        if (chapter.source.startsWith("Remanga")) return remangaClient.fetchDownloadPageUrls(chapter);
        return List.of();
    }

    @Override
    public byte[] fetchDownloadPage(MangaChapter chapter, String url) throws IOException {
        if (!(mediaCacheService instanceof MediaCacheService media)) {
            return MangaPageData.encode(mediaCacheService.downloadAndDecode(url));
        }
        return media.downloadImageBytes(url, null);
    }

    @Override
    public BufferedImage loadImageCached(String urlStr) {
        return mediaCacheService.loadImageCached(urlStr, mangaLibClient.getKnownImageServers());
    }

    @Override
    public BufferedImage loadMangaPageCached(String urlStr) {
        return mediaCacheService.loadMangaPageCached(urlStr, mangaLibClient.getKnownImageServers());
    }

    @Override
    public synchronized void saveMangaState(Map<String, MangaItem> favorites,
                                           Map<String, MangaItem> history,
                                           Map<String, String> lastReadChapterMap) {
        stateRepository.saveState(favorites, history, lastReadChapterMap, null);
    }

    @Override
    public synchronized void saveMangaState(Map<String, MangaItem> favorites,
                                           Map<String, MangaItem> history,
                                           Map<String, String> lastReadChapterMap,
                                           Map<String, String> readerPrefs) {
        stateRepository.saveState(favorites, history, lastReadChapterMap, readerPrefs);
    }

    @Override
    public synchronized void loadMangaState(Map<String, MangaItem> favorites,
                                           Map<String, MangaItem> history,
                                           Map<String, String> lastReadChapterMap) {
        stateRepository.loadState(favorites, history, lastReadChapterMap, null);
    }

    @Override
    public synchronized void loadMangaState(Map<String, MangaItem> favorites,
                                           Map<String, MangaItem> history,
                                           Map<String, String> lastReadChapterMap,
                                           Map<String, String> readerPrefs) {
        stateRepository.loadState(favorites, history, lastReadChapterMap, readerPrefs);
    }

    @Override public CatalogPreferences preferences() {
        return new CatalogPreferences(stateRepository.getStateFilePath());
    }

    public MangaLibClient getMangaLibClient() {
        return mangaLibClient;
    }

    public RemangaClient getRemangaClient() {
        return remangaClient;
    }

    public MangaDexClient getMangaDexClient() {
        return mangaDexClient;
    }

    public MangaStateRepository getStateRepository() {
        return stateRepository;
    }

    public IMediaCacheService getMediaCacheService() {
        return mediaCacheService;
    }
}
