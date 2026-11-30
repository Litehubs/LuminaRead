package com.luminaread.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;

/** Stores only the credential required for a resumed login. The vault belongs to the OS account. */
interface YandexSessions {
    record Saved(String token, Instant expiresAt) {
        public Saved {
            Objects.requireNonNull(expiresAt);
            if (!validToken(token)) throw new IllegalArgumentException("Некорректный токен Яндекс ID");
        }

        @Override public String toString() {
            return "Saved[expiresAt=" + expiresAt + "]";
        }

        private static boolean validToken(String token) {
            return token != null && !token.isEmpty() && token.length() <= 1800
                    && token.chars().allMatch(ch -> ch > 0x20 && ch <= 0x7e);
        }
    }

    boolean available();
    Saved load(String clientId) throws IOException;
    void save(String clientId, Saved saved) throws IOException;
    /** Returns false when the system vault cannot be invoked. */
    boolean delete() throws IOException;

    static YandexSessions system(Path profileDir) {
        String slot = fingerprint(profileDir.toAbsolutePath().normalize().toString());
        return using(SystemSessionVault.forPlatform(slot));
    }

    static YandexSessions disabled() {
        return using(SystemSessionVault.unavailable());
    }

    static YandexSessions using(SystemSessionVault vault) {
        return new YandexSessions() {
            @Override public boolean available() {
                return vault.available();
            }

            @Override public Saved load(String clientId) throws IOException {
                if (!available()) return null;
                String data = vault.read();
                if (data == null) return null;
                try {
                    String decoded = new String(Base64.getUrlDecoder().decode(data), StandardCharsets.US_ASCII);
                    String[] fields = decoded.split(":", 4);
                    if (fields.length != 4 || !"1".equals(fields[0])) {
                        throw new IllegalArgumentException();
                    }
                    if (!fingerprint(clientId).equals(fields[1])) return null;
                    return new Saved(fields[3], Instant.ofEpochSecond(Long.parseLong(fields[2])));
                } catch (IllegalArgumentException | DateTimeException ex) {
                    // Decoder exceptions may quote part of the input. Keep vault data out of logs.
                    throw new IOException("Некорректная сохранённая сессия Яндекс ID");
                }
            }

            @Override public void save(String clientId, Saved saved) throws IOException {
                if (!available()) throw new IOException("Системное хранилище учётных данных недоступно");
                String data = "1:" + fingerprint(clientId) + ":" + saved.expiresAt().getEpochSecond() + ":" + saved.token();
                vault.write(Base64.getUrlEncoder().withoutPadding().encodeToString(data.getBytes(StandardCharsets.US_ASCII)));
            }

            @Override public boolean delete() throws IOException {
                if (!available()) return false;
                vault.remove();
                return true;
            }
        };
    }

    private static String fingerprint(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 недоступен", ex);
        }
    }
}
