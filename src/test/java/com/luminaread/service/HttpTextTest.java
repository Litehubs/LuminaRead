package com.luminaread.service;

import com.luminaread.util.HttpText;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class HttpTextTest {
    private final HttpText http = new HttpText(HttpClient.Redirect.NEVER, 2000, 2000);
    private HttpServer server;
    private String base;

    @BeforeEach void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.start();
    }

    @AfterEach void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test void successfulResponsePreservesText() throws Exception {
        String text = "{\n\"title\":\"Книга\"\n}";
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        server.createContext("/catalog", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        assertEquals(text, readCatalog());
    }

    @Test void oversizedResponseWithoutLengthIsRejected() {
        byte[] chunk = new byte[64 * 1024];
        server.createContext("/catalog", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                for (int i = 0; i <= 64; i++) exchange.getResponseBody().write(chunk);
            }
        });
        assertEquals("Ответ сервера слишком большой.", assertThrows(IOException.class, this::readCatalog).getMessage());
    }

    @Test void serverErrorBodyIsNotExposed() {
        byte[] body = "secret-from-server".getBytes(StandardCharsets.UTF_8);
        server.createContext("/catalog", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(500, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        assertEquals("HTTP 500", assertThrows(IOException.class, this::readCatalog).getMessage());
    }

    @Test void acceptsRedirectsOnlyWhenConfigured() throws Exception {
        server.createContext("/catalog", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Location", "/final");
                exchange.sendResponseHeaders(302, -1);
            }
        });
        server.createContext("/final", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(204, -1);
            }
        });
        assertEquals("HTTP 302", assertThrows(IOException.class, this::readCatalog).getMessage());
        assertEquals("", new HttpText(HttpClient.Redirect.NORMAL, 2000, 2000)
                .get(base + "/catalog", "User-Agent", "LuminaRead Test"));
    }

    private String readCatalog() throws IOException {
        return http.get(base + "/catalog", "User-Agent", "LuminaRead Test");
    }
}
