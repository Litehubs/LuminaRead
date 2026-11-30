package com.luminaread.service;

import com.luminaread.service.YandexAuthService.Profile;
import com.luminaread.util.BoundedHttpBody;
import com.luminaread.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.luminaread.service.YandexAuthException.Reason.*;

final class YandexOAuth {
    private static final Logger LOG = Logger.getLogger(YandexOAuth.class.getName());
    private static final Duration DEADLINE = Duration.ofSeconds(10);
    private static final HttpResponse.BodyHandler<byte[]> BODY =
            BoundedHttpBody.bounded(64 * 1024, "Yandex OAuth response exceeds byte limit");
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static final String USER_AGENT = userAgent();

    private final String clientId;
    private final URI tokenUrl;
    private final URI profileUrl;
    private final Duration timeout;

    record Session(Profile profile, String token, Instant expiresAt) {
        @Override public String toString() { return "Session[expiresAt=" + expiresAt + "]"; }
    }

    YandexOAuth(String clientId) {
        this(clientId, URI.create("https://oauth.yandex.ru/token"), URI.create("https://login.yandex.ru/info?format=json"));
    }

    YandexOAuth(String clientId, URI tokenUrl, URI profileUrl) {
        this(clientId, tokenUrl, profileUrl, DEADLINE);
    }

    YandexOAuth(String clientId, URI tokenUrl, URI profileUrl, Duration timeout) {
        if (clientId == null || clientId.isBlank()) throw new IllegalArgumentException("Не задан идентификатор приложения Яндекс ID.");
        this.clientId = clientId;
        this.tokenUrl = Objects.requireNonNull(tokenUrl);
        this.profileUrl = Objects.requireNonNull(profileUrl);
        this.timeout = Objects.requireNonNull(timeout);
    }

    String clientId() { return clientId; }

    YandexPkce newPkce() {
        return YandexPkce.create(clientId);
    }

    Session exchange(String code, String verifier, URI redirect) throws IOException, InterruptedException {
        String body = "grant_type=authorization_code&code=" + form(code)
                + "&client_id=" + form(clientId) + "&code_verifier=" + form(verifier)
                + "&redirect_uri=" + form(redirect.toString());
        var response = send(HttpRequest.newBuilder(tokenUrl)
                .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
        if (response.statusCode() != 200) throw providerFailure("token", response);
        var fields = json(response);
        String token = text(fields.get("access_token"));
        if (!validToken(token)) throw new YandexAuthException(PROTOCOL);
        Instant expiresAt = expiration(fields.get("expires_in"));
        return new Session(validate(token), token, expiresAt);
    }

    Profile validate(String token) throws IOException, InterruptedException {
        if (!validToken(token)) throw new YandexAuthException(PROTOCOL);
        var response = send(HttpRequest.newBuilder(profileUrl).header("Authorization", "OAuth " + token).GET());
        if (response.statusCode() != 200) throw providerFailure("info", response);
        var fields = json(response);
        String id = text(fields.get("id"));
        if (id.isBlank() || !clientId.equals(fields.get("client_id"))) throw new YandexAuthException(PROTOCOL);
        return new Profile(id, text(fields.get("login")), text(fields.get("display_name")),
                text(fields.get("default_email")));
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        var pending = HTTP.sendAsync(request.header("User-Agent", USER_AGENT).build(), BODY);
        try {
            return pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            pending.cancel(true);
            throw new YandexAuthException(TIMEOUT, ex);
        } catch (InterruptedException ex) {
            pending.cancel(true);
            throw ex;
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof HttpTimeoutException) throw new YandexAuthException(TIMEOUT, cause);
            if (cause instanceof BoundedHttpBody.LimitExceededException) {
                throw new YandexAuthException(PROTOCOL, cause);
            }
            throw new YandexAuthException(NETWORK, cause);
        }
    }

    private static Map<?, ?> json(HttpResponse<byte[]> response) throws YandexAuthException {
        try {
            if (Json.parse(new String(response.body(), StandardCharsets.UTF_8)) instanceof Map<?, ?> fields) return fields;
        } catch (IllegalArgumentException ex) {
            throw new YandexAuthException(PROTOCOL, ex);
        }
        throw new YandexAuthException(PROTOCOL);
    }

    private static YandexAuthException providerFailure(String operation, HttpResponse<byte[]> response) {
        int status = response.statusCode();
        String code;
        IOException malformed = null;
        try {
            code = safeErrorCode(text(json(response).get("error")));
        } catch (YandexAuthException ex) {
            code = "malformed_response";
            malformed = ex;
        }
        var reason = switch (code) {
            case "invalid_grant", "invalid_token", "expired_token" -> REAUTH_REQUIRED;
            case "invalid_client", "unauthorized_client", "unsupported_grant_type", "invalid_request",
                    "basic_auth_required", "malformed_authorization" -> CONFIGURATION;
            default -> status == 401 && "info".equals(operation) ? REAUTH_REQUIRED : PROVIDER;
        };
        LOG.log(Level.FINE, "OAuth Yandex {0}: HTTP {1}, {2}", new Object[]{operation, status, code});
        return YandexAuthException.provider(reason, status, code, malformed);
    }

    private static String safeErrorCode(String value) {
        return switch (value) {
            case "invalid_client", "unauthorized_client", "invalid_grant", "invalid_request", "unsupported_grant_type",
                    "access_denied", "invalid_token", "expired_token", "insufficient_scope", "server_error",
                    "temporarily_unavailable", "invalid_scope" -> value;
            case "Basic auth required" -> "basic_auth_required";
            case "Malformed Authorization header" -> "malformed_authorization";
            case "" -> "missing_error_code";
            default -> "unknown_error";
        };
    }

    private static Instant expiration(Object value) throws YandexAuthException {
        if (value == null) return Instant.EPOCH;
        if (!(value instanceof Long seconds) || seconds <= 0) throw new YandexAuthException(PROTOCOL);
        try {
            return Instant.now().plusSeconds(seconds);
        } catch (DateTimeException | ArithmeticException ex) {
            throw new YandexAuthException(PROTOCOL, ex);
        }
    }

    private static boolean validToken(String value) {
        return value != null && !value.isEmpty() && value.chars().allMatch(ch -> ch > 0x20 && ch <= 0x7e);
    }

    private static String userAgent() {
        String version = YandexOAuth.class.getPackage().getImplementationVersion();
        return version == null ? "LuminaRead" : "LuminaRead/" + version;
    }

    private static String form(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String text(Object value) {
        return value instanceof String string ? string : "";
    }
}
