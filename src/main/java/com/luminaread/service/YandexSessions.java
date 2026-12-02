package com.luminaread.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** Removes credentials created before LuminaRead switched to profile-only persistence. */
@FunctionalInterface
interface YandexSessions {
    /** Returns false when the system vault cannot be invoked. */
    boolean delete() throws IOException;

    static YandexSessions system(Path profileDir) {
        String slot = fingerprint(profileDir.toAbsolutePath().normalize().toString());
        return () -> {
            var vault = SystemSessionVault.forPlatform(slot);
            if (!vault.available()) return false;
            vault.remove();
            return true;
        };
    }

    static YandexSessions disabled() {
        return () -> false;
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
