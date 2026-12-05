package com.luminaread.service.ranobe;

import com.luminaread.model.ranobe.RanobeChapter;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RanobeOfflineSourceTest {
    @Test void refusesKnownClosedReleasesAndSkipsImageAssetsInOpenChapters() throws Exception {
        List<String> requests = new ArrayList<>();
        var client = new RanobeLibClient("https://primary.invalid", "https://secondary.invalid", null, 8000, 8000) {
            @Override public String executeGet(String url) {
                requests.add(url);
                if (url.endsWith("/chapters")) {
                    return """
                            {"data":[{"number":"1","branches":[{"branch_id":"closed","is_open":false}]},
                            {"number":"2","branches":[{"branch_id":"closed","is_open":false},
                                                       {"branch_id":"open","is_open":true}]},
                            {"number":"3","is_paid":true}]}
                            """;
                }
                return """
                        {"data":{"name":"Глава","content":{"type":"doc","content":[
                            {"type":"paragraph","content":[{"type":"text","text":"Жирный текст","marks":[{"type":"bold"}]}]},
                            {"type":"image","attrs":{"src":"https://invalid.example/inline.png"}}
                        ]},"attachments":[{"url":"https://invalid.example/attachment.png"}]}}
                        """;
            }
        };
        var chapters = client.fetchChapters("example");
        assertEquals(3, chapters.size());
        assertFalse(chapters.get(0).availableOffline);
        assertFalse(chapters.get(2).availableOffline);
        assertThrows(IOException.class, () -> client.fetchChapterTextForOffline(chapters.get(0), "example"));
        assertThrows(IOException.class, () -> client.fetchChapterTextForOffline(chapters.get(2), "example"));
        assertEquals(1, requests.size());

        var content = client.fetchChapterTextForOffline(chapters.get(1), "example");
        assertEquals("Жирный текст", content.plainTextContent);
        assertTrue(content.rawHtmlContent.contains("<b>Жирный текст</b>"));
        assertFalse(content.rawHtmlContent.contains(".png"));
        assertTrue(content.illustrations.isEmpty());
        assertEquals(2, requests.size());
        assertTrue(requests.get(1).endsWith("branch_id=open"));
    }

    @Test void doesNotRetryAuthorizationFailureAgainstAnotherEndpoint() {
        var attempted = new ArrayList<String>();
        var client = new RanobeLibClient("https://primary.invalid", "https://secondary.invalid", null, 8000, 8000) {
            @Override public String executeGet(String url) throws IOException {
                attempted.add(url);
                if (url.startsWith("https://primary.invalid")) throw new IOException("HTTP 403");
                return "{\"data\":{\"content\":\"A chapter\"}}";
            }
        };
        var chapter = new RanobeChapter("example|1|1|", "1", "1", "Глава", "", "");
        assertThrows(IOException.class, () -> client.fetchChapterTextForOffline(chapter, "example"));
        assertEquals(1, attempted.size());
        assertTrue(attempted.get(0).startsWith("https://primary.invalid"));
    }
}
