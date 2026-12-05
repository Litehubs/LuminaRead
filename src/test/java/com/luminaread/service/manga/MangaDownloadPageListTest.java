package com.luminaread.service.manga;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.util.Json;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MangaDownloadPageListTest {
    @Test void offlineDownloadsUseTheAdvertisedDownloadServerAfterCatalogDiscovery() throws IOException {
        var client = new MangaLibClient();
        String defaultDownload = client.imageServer(true);
        client.applyImageServers(Json.parse("""
                {"data":{"imageServers":[
                  {"id":"main","url":"https://read.example","site_ids":[1,3]},
                  {"id":"download","url":"https://other-site.example","site_ids":[2]},
                  {"id":"download","url":"https://broken url","site_ids":[1]},
                  {"id":"compress","url":"https://files.example","site_ids":[1]},
                  {"id":"download","url":"https://files.example/","site_ids":[1,3]}
                ]}}
                """));
        assertEquals("https://read.example", client.imageServer(false));
        assertEquals("https://files.example", client.imageServer(true));

        client.applyImageServers(Json.parse("""
                {"data":{"imageServers":[{"id":"main","url":"https://read.example","site_ids":[1]}]}}
                """));
        assertEquals(defaultDownload, client.imageServer(true));
    }

    @Test void mangaLibAndRemangaRejectIncompleteListsOnlyForDownload() throws IOException {
        var mangaLib = Json.parse("""
                {"data":{"pages":[{"url":"/one.jpg"},{"url":null},{"url":"/three.jpg"}]}}
                """);
        assertEquals(List.of("/one.jpg", "/three.jpg"), MangaLibClient.parsePagePaths(mangaLib, false));
        assertThrows(IOException.class, () -> MangaLibClient.parsePagePaths(mangaLib, true));

        var remanga = Json.parse("""
                {"pages":[[{"link":"/one.jpg"},{"link":7}],[{"link":"//remanga.org/three.jpg"}]]}
                """);
        assertEquals(3, RemangaClient.parsePageUrls(remanga, false).size());
        assertThrows(IOException.class, () -> RemangaClient.parsePageUrls(remanga, true));
        assertEquals(List.of("https://remanga.org/one.jpg", "https://remanga.org/two.jpg"),
                RemangaClient.parsePageUrls(Json.parse("""
                        {"pages":[[{"link":"/one.jpg"}],{"link":"//remanga.org/two.jpg"}]}
                        """), true));
    }

    @Test void explicitAccessRestrictionsAreRespectedWhenSaving() throws IOException {
        var branches = Json.parse("""
                [{"id":7,"is_open":false},{"id":8,"is_open":false}]
                """);
        var selected = MangaLibClient.selectBranch(branches);
        assertEquals("7", selected.id());
        assertFalse(selected.availableOffline());
        assertThrows(IllegalStateException.class, () -> new MangaLibClient().fetchDownloadPageUrls(
                new MangaChapter("chapter", "1", "1", "", "ru", "MangaLib", false)));

        var mangaLib = Json.parse("""
                {"data":{"is_open":false,"pages":[{"url":"/one.jpg"}]}}
                """);
        var remanga = Json.parse("""
                {"is_paid":true,"pages":[{"link":"/one.jpg"}]}
                """);
        assertThrows(IOException.class, () -> MangaLibClient.parsePagePaths(mangaLib, true));
        assertThrows(IOException.class, () -> RemangaClient.parsePageUrls(remanga, true));
        assertEquals(1, MangaLibClient.parsePagePaths(mangaLib, false).size());
        assertEquals(1, RemangaClient.parsePageUrls(remanga, false).size());
    }

    @Test void mangaDexRejectsTruncatedSaverAndUsesCorrectPathForFullPages() throws IOException {
        assertThrows(IOException.class, () -> MangaDexClient.parsePageUrls(Json.parse("""
                {"baseUrl":"https://mangadex.org","chapter":{"hash":"hash","data":["1.jpg","2.jpg"],"dataSaver":["1.webp"]}}
                """), true));
        assertEquals(List.of("https://mangadex.org/data/hash/1.jpg"), MangaDexClient.parsePageUrls(Json.parse("""
                {"baseUrl":"https://mangadex.org","chapter":{"hash":"hash","data":["1.jpg"],"dataSaver":[]}}
                """), true));
    }
}
