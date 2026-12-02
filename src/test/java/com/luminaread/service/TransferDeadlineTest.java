package com.luminaread.service;

import com.luminaread.model.DownloadTask;
import com.luminaread.service.catalog.BookDownloader;
import com.luminaread.service.ranobe.RanobeLibClient;
import com.luminaread.util.BoundedHttpBody;
import com.luminaread.util.HttpRequests;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class TransferDeadlineTest {
    @TempDir Path dir;

    @Test void stalledDownloadFailsAndRemovesPartialFile() throws Exception {
        var release = new CountDownLatch(1);
        var headersSent = new CountDownLatch(1);
        var server = stalledServer(release, headersSent);
        try {
            var downloader = new BookDownloader(HttpClient.newHttpClient(), null, 1024, 1024, Duration.ofSeconds(1));
            var task = new DownloadTask("book", "TXT", url(server).toString());
            assertThrows(HttpTimeoutException.class, () -> downloader.downloadBookFileWithTask(task, dir, null));
            assertEquals(0, headersSent.getCount(), "Timeout must be exercised after the response headers");
            assertEquals(DownloadTask.Status.FAILED, task.getStatus());
            try (var files = Files.list(dir)) { assertEquals(0, files.count()); }
        } finally { release.countDown(); server.stop(0); }
    }

    @Test void bufferedResponseAlsoHasABodyDeadline() throws Exception {
        var release = new CountDownLatch(1);
        var headersSent = new CountDownLatch(1);
        var server = stalledServer(release, headersSent);
        try {
            var request = HttpRequest.newBuilder(url(server)).timeout(Duration.ofSeconds(2)).build();
            assertThrows(HttpTimeoutException.class, () -> HttpRequests.send(HttpClient.newHttpClient(), request,
                    BoundedHttpBody.bounded(1024, "too large")));
            assertEquals(0, headersSent.getCount());
        } finally { release.countDown(); server.stop(0); }
    }

    @Test void cancelledChapterFetchStopsADelayedResponseWithoutCallingTheMirror() throws Exception {
        var release = new CountDownLatch(1);
        var headersSent = new CountDownLatch(1);
        var server = stalledServer(release, headersSent);
        var mirrorRequests = new AtomicInteger();
        server.createContext("/mirror", exchange -> {
            try (exchange) {
                mirrorRequests.incrementAndGet();
                exchange.sendResponseHeaders(500, -1);
            }
        });
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        var client = new RanobeLibClient(base + "/book.txt", base + "/mirror", null, 1000, 10000);
        var completed = new CompletableFuture<Void>();
        var worker = new Thread(() -> {
            try {
                client.fetchChapters("series");
                completed.complete(null);
            } catch (RuntimeException ex) {
                completed.completeExceptionally(ex);
            }
        });
        worker.setDaemon(true);
        try {
            worker.start();
            assertTrue(headersSent.await(3, TimeUnit.SECONDS));
            worker.interrupt();
            assertThrows(CancellationException.class, () -> completed.get(3, TimeUnit.SECONDS));
            assertEquals(0, mirrorRequests.get());
        } finally {
            release.countDown();
            server.stop(0);
            worker.interrupt();
        }
    }

    @Test void chapterFetchUsesTheMirrorOnHttpFailureAndPreservesTheSiteHeader() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var siteId = new AtomicReference<String>();
        server.createContext("/primary", exchange -> {
            try (exchange) { exchange.sendResponseHeaders(503, -1); }
        });
        server.createContext("/mirror", exchange -> {
            try (exchange) {
                siteId.set(exchange.getRequestHeaders().getFirst("Site-Id"));
                byte[] body = "{\"data\":[{\"volume\":\"2\",\"number\":\"1\"}]}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var client = new RanobeLibClient(base + "/primary", base + "/mirror", null, 1000, 3000);
            var chapters = client.fetchChapters("series");
            assertEquals(1, chapters.size());
            assertEquals("2", chapters.get(0).volume);
            assertEquals("3", siteId.get());
        } finally {
            server.stop(0);
        }
    }

    private HttpServer stalledServer(CountDownLatch release, CountDownLatch headersSent) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/book.txt", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 128);
                exchange.getResponseBody().write('a');
                exchange.getResponseBody().flush();
                headersSent.countDown();
                try { release.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            }
        });
        server.start();
        return server;
    }

    private URI url(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/book.txt");
    }
}
