package com.luminaread.util;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CancellationException;

/** Reads bounded catalog responses and cancels the underlying request on interruption. */
public final class HttpText {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final String TOO_LARGE = "Ответ сервера слишком большой.";
    private final HttpClient client;
    private final Duration requestTimeout;

    public HttpText(HttpClient.Redirect redirects) {
        this(redirects, 8000, 20000);
    }

    public HttpText(HttpClient.Redirect redirects, int connectTimeoutMs, int requestTimeoutMs) {
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(redirects)
                .connectTimeout(Duration.ofMillis(connectTimeoutMs)).build();
        requestTimeout = Duration.ofMillis(requestTimeoutMs);
    }

    public String get(String url, String... headers) throws IOException {
        checkInterrupted();
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(requestTimeout)
                .header("Accept", "application/json").headers(headers).GET().build();
        try {
            var response = HttpRequests.send(client, request, info -> {
                int status = info.statusCode();
                if (status < 200 || status >= 300) throw new UncheckedIOException(new IOException("HTTP " + status));
                if (info.headers().firstValueAsLong("Content-Length").orElse(0) > MAX_BYTES) {
                    throw new UncheckedIOException(new IOException(TOO_LARGE));
                }
                return BoundedHttpBody.bounded(MAX_BYTES, TOO_LARGE).apply(info);
            });
            checkInterrupted();
            return new String(response.body(), StandardCharsets.UTF_8);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Загрузка отменена.");
        } catch (IOException ex) {
            checkInterrupted();
            if (ex.getCause() instanceof UncheckedIOException error) throw error.getCause();
            throw ex;
        }
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("Загрузка отменена.");
    }
}
