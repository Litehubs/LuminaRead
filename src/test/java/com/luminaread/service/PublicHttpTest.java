package com.luminaread.service;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class PublicHttpTest {
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    private static final String LOCAL_HOST = "catalog-transport-test.local";

    @Test void onlyExplicitLocalDestinationsQualifyForTheLocalOrigin() {
        for (String host : List.of("localhost", "books.localhost", "books.local", "127.0.0.1", "192.168.1.50",
                "10.1.2.3", "172.16.0.2", "169.254.1.2", "[::1]", "[fd00::1]", "[fe80::1]")) {
            assertNotNull(PublicHttp.localOrigin(URI.create("http://" + host + ":8080/opds")), host);
        }
        for (String url : List.of("https://catalog.example/opds", "http://8.8.8.8/opds", "http://0.0.0.0/",
                "http://[::]/", "http://239.1.1.1/", "ftp://books.local/", "http://user@books.local/")) {
            assertNull(PublicHttp.localOrigin(URI.create(url)), url);
        }
        URI origin = URI.create("http://Books.Local/opds");
        assertTrue(PublicHttp.sameOrigin(origin, URI.create("http://books.local:80/book")));
        assertFalse(PublicHttp.sameOrigin(origin, URI.create("http://books.local:8080/book")));
        assertFalse(PublicHttp.sameOrigin(origin, URI.create("https://books.local/book")));
        assertFalse(PublicHttp.sameOrigin(origin, URI.create("http://other.local/book")));
    }

    @Test void keepsThePathOnQueryOnlyRedirectsAndRejectsHttpsDowngrades() throws Exception {
        URI from = URI.create("https://catalog.example/opds/index?sort=new");
        assertEquals(URI.create("https://catalog.example/opds/index?sort=title"),
                ImageUrlPolicy.redirect(from, "?sort=title"));
        assertThrows(IOException.class, () -> ImageUrlPolicy.redirect(from, "http://catalog.example/opds/index"));
    }

    @Test void pinsEachHopAndKeepsTheHostWithoutReplayingCookies() throws Exception {
        HttpServer server = localServer();
        var host = new AtomicReference<String>();
        var accept = new AtomicReference<String>();
        var cookie = new AtomicReference<String>();
        server.createContext("/index", exchange -> {
            exchange.getResponseHeaders().set("Set-Cookie", "fixture=1; Path=/");
            redirect(exchange, "feed?q=books");
        });
        server.createContext("/feed", exchange -> {
            host.set(exchange.getRequestHeaders().getFirst("Host"));
            accept.set(exchange.getRequestHeaders().getFirst("Accept"));
            cookie.set(exchange.getRequestHeaders().getFirst("Cookie"));
            exchange.getResponseHeaders().set("Content-Type", "application/atom+xml");
            exchange.sendResponseHeaders(200, 1);
            try (var body = exchange.getResponseBody()) {
                body.write(42);
            }
        });
        server.start();
        try {
            List<String> lookups = new ArrayList<>();
            var client = new PublicHttp(name -> {
                lookups.add(name);
                return new InetAddress[]{LOOPBACK};
            });
            URI index = url(server, LOCAL_HOST, "/index");
            var request = HttpRequest.newBuilder(index).timeout(Duration.ofSeconds(5))
                    .header("Accept", "application/atom+xml").GET().build();
            try (var response = client.get(request, PublicHttp.localOrigin(index))) {
                assertEquals(200, response.statusCode());
                assertEquals(url(server, LOCAL_HOST, "/feed?q=books"), response.uri());
                assertEquals("application/atom+xml", response.headers().firstValue("content-type").orElseThrow());
                assertArrayEquals(new byte[]{42}, response.body().readAllBytes());
            }
            assertEquals(List.of(LOCAL_HOST, LOCAL_HOST), lookups);
            assertEquals(index.getAuthority(), host.get());
            assertEquals("application/atom+xml", accept.get());
            assertNull(cookie.get());
        } finally {
            server.stop(0);
        }
    }

    @Test void keepsLocalPermissionWithinTheGrantedOriginAndValidatesEveryAddress() throws Exception {
        HttpServer server = localServer();
        HttpServer otherPort = localServer();
        var requests = new AtomicInteger();
        server.createContext("/to-port", exchange -> redirect(exchange, url(otherPort, LOCAL_HOST, "/ignored").toString()));
        server.createContext("/to-host", exchange -> redirect(exchange, url(server, "different.local", "/ignored").toString()));
        HttpHandler ignored = exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        };
        server.createContext("/ignored", ignored);
        otherPort.createContext("/ignored", ignored);
        server.start();
        otherPort.start();
        try {
            URI origin = url(server, LOCAL_HOST, "/");
            var resolved = new AtomicReference<String>();
            var client = new PublicHttp(name -> {
                resolved.set(name);
                return new InetAddress[]{LOOPBACK};
            });
            assertThrows(IOException.class, () -> client.get(request(origin.resolve("ignored")), null));
            assertThrows(IOException.class, () -> client.get(request(origin.resolve("to-port")), origin));
            assertThrows(IOException.class, () -> client.get(request(origin.resolve("to-host")), origin));

            URI publicName = url(server, "catalog.example", "/ignored");
            assertThrows(IOException.class, () -> client.get(request(publicName), publicName));
            assertEquals("catalog.example", resolved.get(), "Public hosts on alternate ports must still be resolved");

            InetAddress unspecified = InetAddress.getByAddress(new byte[4]);
            var mixedResults = new PublicHttp(name -> new InetAddress[]{LOOPBACK, unspecified});
            assertThrows(IOException.class, () -> mixedResults.get(request(origin.resolve("ignored")), origin));
            assertEquals(0, requests.get());
        } finally {
            otherPort.stop(0);
            server.stop(0);
        }
    }

    @Test void returnsAStreamingBodyAndCancelsARead() throws Exception {
        var release = new CountDownLatch(1);
        HttpServer server = streamingServer(release);
        try {
            var client = new PublicHttp(name -> new InetAddress[]{LOOPBACK});
            URI origin = url(server, LOCAL_HOST, "/");
            try (var response = client.get(request(origin), origin)) {
                assertEquals(17, response.body().read());
                var started = new CountDownLatch(1);
                var finished = new CountDownLatch(1);
                Thread reader = new Thread(() -> {
                    started.countDown();
                    try {
                        response.body().read();
                    } catch (IOException expected) {
                        // Cancelling a streaming response can close the socket while a read is in progress.
                    } finally {
                        finished.countDown();
                    }
                });
                reader.setDaemon(true);
                reader.start();
                assertTrue(started.await(2, TimeUnit.SECONDS));
                response.cancel();
                assertTrue(finished.await(2, TimeUnit.SECONDS), "Cancelling must release a body reader");
            }
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test void closingAnUnreadBodyAbortsTheStream() throws Exception {
        var release = new CountDownLatch(1);
        HttpServer server = streamingServer(release);
        try {
            var client = new PublicHttp(name -> new InetAddress[]{LOOPBACK});
            URI origin = url(server, LOCAL_HOST, "/");
            try (var response = client.get(request(origin), origin)) {
                try {
                    assertTimeoutPreemptively(Duration.ofSeconds(2), response.body()::close);
                } finally {
                    release.countDown();
                }
            }
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test void requestDeadlineIncludesDnsResolution() {
        var release = new CountDownLatch(1);
        var client = new PublicHttp(name -> {
            await(release);
            return new InetAddress[]{LOOPBACK};
        });
        URI uri = URI.create("http://catalog.example/index");
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofMillis(200)).GET().build();
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(3),
                    () -> assertThrows(HttpTimeoutException.class, () -> client.get(request, null)));
        } finally {
            release.countDown();
        }
    }

    @Test void interruptionCancelsAPendingRequest() throws Exception {
        HttpServer server = localServer();
        var arrived = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        server.createContext("/", exchange -> {
            arrived.countDown();
            await(release);
            exchange.close();
        });
        server.start();
        try {
            var client = new PublicHttp(name -> new InetAddress[]{LOOPBACK});
            URI origin = url(server, LOCAL_HOST, "/");
            var result = new AtomicReference<Throwable>();
            var worker = new Thread(() -> {
                try (var ignored = client.get(request(origin), origin)) {
                    result.set(new AssertionError("Expected the pending request to be interrupted"));
                } catch (Exception ex) {
                    result.set(ex);
                }
            });
            worker.setDaemon(true);
            worker.start();
            assertTrue(arrived.await(3, TimeUnit.SECONDS));
            worker.interrupt();
            worker.join(2_000);
            assertFalse(worker.isAlive());
            assertInstanceOf(InterruptedException.class, result.get());
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    private static HttpServer localServer() throws IOException {
        return HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
    }

    private static HttpServer streamingServer(CountDownLatch release) throws IOException {
        HttpServer server = localServer();
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var body = exchange.getResponseBody()) {
                body.write(17);
                body.flush();
                await(release);
            }
        });
        server.start();
        return server;
    }

    private static URI url(HttpServer server, String host, String path) {
        return URI.create("http://" + host + ":" + server.getAddress().getPort() + path);
    }

    private static HttpRequest request(URI url) {
        return HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(8)).GET().build();
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
