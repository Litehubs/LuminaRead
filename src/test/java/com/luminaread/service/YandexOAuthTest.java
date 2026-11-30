package com.luminaread.service;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class YandexOAuthTest {
    private static final URI REDIRECT = URI.create("http://127.0.0.1:49321/oauth/yandex/callback");

    @Test void sessionRetainsExpiryAndOmitsSecretsFromDiagnostics() throws Exception {
        try (var server = new Provider(request -> {
            if ("/token".equals(request.getRequestURI().getPath())) {
                reply(request, 200, "{\"access_token\":\"session-marker\",\"expires_in\":300}");
            } else {
                reply(request, 200, "{\"id\":\"account-marker\",\"client_id\":\"client\"}");
            }
        })) {
            Instant before = Instant.now();
            var session = server.oauth(Duration.ofSeconds(5)).exchange("code", "verifier", REDIRECT);
            assertEquals("account-marker", session.profile().id());
            assertEquals("session-marker", session.token());
            assertFalse(session.expiresAt().isBefore(before.plusSeconds(300)));
            assertFalse(session.toString().contains("session-marker"));
            assertFalse(session.toString().contains("account-marker"));
        }
    }

    @Test void providerErrorHasSafeMetadataAndAnActionableReason() throws Exception {
        try (var server = new Provider(request -> {
            String error = request.getRequestURI().getPath().equals("/token") ? "secret-code-marker" : "invalid_token";
            reply(request, request.getRequestURI().getPath().equals("/token") ? 400 : 401,
                    "{\"error\":\"" + error + "\",\"error_description\":\"secret-description-marker\"}");
        })) {
            var oauth = server.oauth(Duration.ofSeconds(5));
            var rejected = assertThrows(YandexAuthException.class, () -> oauth.exchange("code", "verifier", REDIRECT));
            assertEquals(YandexAuthException.Reason.PROVIDER, rejected.reason());
            assertEquals(400, rejected.providerStatus());
            assertEquals("unknown_error", rejected.providerCode());
            assertFalse(rejected.toString().contains("secret"));
            var expired = assertThrows(YandexAuthException.class, () -> oauth.validate("session-marker"));
            assertEquals(YandexAuthException.Reason.REAUTH_REQUIRED, expired.reason());
            assertEquals(401, expired.providerStatus());
            assertEquals("invalid_token", expired.providerCode());
        }
    }

    @Test void stalledResponseBodyIsAlsoATimeout() throws Exception {
        var release = new CountDownLatch(1);
        var bodyStarted = new CountDownLatch(1);
        try (var server = new Provider(request -> {
            try (request) {
                request.sendResponseHeaders(200, 128);
                request.getResponseBody().write('{');
                request.getResponseBody().flush();
                bodyStarted.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test response was not released");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        })) {
            try {
                var oauth = server.oauth(Duration.ofSeconds(2));
                var failure = assertThrows(YandexAuthException.class, () -> oauth.exchange("code", "verifier", REDIRECT));
                assertEquals(0, bodyStarted.getCount());
                assertEquals(YandexAuthException.Reason.TIMEOUT, failure.reason());
            } finally {
                release.countDown();
            }
        }
    }

    private static void reply(HttpExchange request, int status, String body) throws IOException {
        try (request) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            request.sendResponseHeaders(status, bytes.length);
            request.getResponseBody().write(bytes);
        }
    }

    private static final class Provider implements AutoCloseable {
        private final HttpServer server;

        Provider(HttpHandler reply) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", reply);
            server.start();
        }

        YandexOAuth oauth(Duration timeout) {
            var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            return new YandexOAuth("client", base.resolve("/token"), base.resolve("/info"), timeout);
        }

        @Override public void close() {
            server.stop(0);
        }
    }
}
