package com.luminaread.service.manga;

import com.luminaread.model.manga.MangaChapter;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ChapterFeedTest {
    @Test void mangaDexCountsExternalEntriesInThePageOffset() throws IOException {
        List<MangaChapter> chapters = MangaDexClient.readFeed("title", url -> {
            if (url.endsWith("&offset=0")) {
                return """
                        {"offset":0,"total":3,"data":[
                          {"id":"external","attributes":{"externalUrl":"https://example.org"}},
                          {"id":"one","attributes":{"chapter":"1","translatedLanguage":"en"}}
                        ]}
                        """;
            }
            assertTrue(url.endsWith("&offset=2"), url);
            return """
                    {"offset":2,"total":3,"data":[
                      {"id":"two","attributes":{"chapter":"2","translatedLanguage":"ru"}}
                    ]}
                    """;
        });
        assertEquals(List.of("one", "two"), chapters.stream().map(chapter -> chapter.id).toList());
    }

    @Test void mangaDexRejectsIncompleteOrRepeatedPages() {
        assertThrows(IOException.class, () -> MangaDexClient.readFeed("title",
                url -> "{\"offset\":0,\"total\":4,\"data\":[]}"));
        assertThrows(IOException.class, () -> MangaDexClient.readFeed("title", url -> """
                {"offset":%s,"total":2,"data":[{"id":"one","attributes":{"chapter":"1"}}]}
                """.formatted(url.endsWith("&offset=0") ? 0 : 1)));
    }

    @Test void remangaLoadsChaptersBeyondThePreviousFivePageLimit() throws IOException {
        List<MangaChapter> chapters = RemangaClient.readFeed(Set.of("3"), url -> {
            int page = Integer.parseInt(url.substring(url.lastIndexOf('=') + 1));
            int first = 50 * (page - 1) + 1;
            return remangaPage(first, page == 11 ? 1 : 50, page == 11 ? "null" : String.valueOf(page + 1));
        });
        assertEquals(501, chapters.size());
        assertEquals("501", chapters.get(500).number);
    }

    @Test void remangaRejectsARepeatedFullPage() {
        assertThrows(IOException.class, () -> RemangaClient.readFeed(Set.of("3"), url -> remangaPage(1, 50, url.endsWith("page=1") ? "2" : "null")));
    }

    @Test void remangaRequestsEachTranslationSeparately() throws IOException {
        List<MangaChapter> chapters = RemangaClient.readFeed(Set.of("3", "7"), url -> {
            assertTrue(url.contains("/api/v2/titles/chapters/"), url);
            if (url.contains("branch_id=3&")) return remangaPage(1, 1, "null");
            assertTrue(url.contains("branch_id=7&"), url);
            return remangaPage(5, 1, "null");
        });
        assertEquals(Set.of("remc:1", "remc:5"), chapters.stream().map(chapter -> chapter.id).collect(Collectors.toSet()));
    }

    private static String remangaPage(int start, int size, String next) {
        return IntStream.range(start, start + size).mapToObj(i -> "{\"id\":" + i + ",\"chapter\":" + i + "}")
                .collect(Collectors.joining(",", "{\"next\":" + next + ",\"results\":[", "]}"));
    }
}
