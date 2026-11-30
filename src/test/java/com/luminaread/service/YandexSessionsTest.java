package com.luminaread.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class YandexSessionsTest {
    @Test void storesOneCredentialBoundToTheClientAndClearsItWithoutTheClientId() throws Exception {
        var vault = new MemoryVault();
        var sessions = YandexSessions.using(vault);
        var saved = new YandexSessions.Saved("fake:token!With-Symbols", Instant.ofEpochSecond(2_000_000_000L));

        assertNull(sessions.load("first-client"));
        sessions.save("first-client", saved);
        assertEquals(saved, sessions.load("first-client"));
        assertNull(sessions.load("second-client"));
        assertFalse(saved.toString().contains(saved.token()));

        sessions.delete();
        assertNull(sessions.load("first-client"));
        sessions.delete();
    }

    @Test void malformedSecretsFailWithSanitizedErrors() {
        var vault = new MemoryVault();
        vault.data = "fake-secret==invalid";
        var sessions = YandexSessions.using(vault);

        IOException error = assertThrows(IOException.class, () -> sessions.load("client"));
        assertFalse(error.getMessage().contains("fake-secret"));
        assertNull(error.getCause());
        assertThrows(IllegalArgumentException.class,
                () -> new YandexSessions.Saved("line\nbreak", Instant.EPOCH));
        assertFalse(new VaultCommand.Result(0, "fake-secret", false).toString().contains("fake-secret"));
    }

    @Test void anUnavailableVaultProvidesNoFallbackCredentialFile() throws Exception {
        var sessions = YandexSessions.disabled();
        assertFalse(sessions.available());
        assertNull(sessions.load("client"));
        sessions.delete();
        assertThrows(IOException.class,
                () -> sessions.save("client", new YandexSessions.Saved("fake", Instant.EPOCH)));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void windowsCredentialManagerRoundTrip(@TempDir Path directory) throws Exception {
        var sessions = YandexSessions.system(directory);
        assertTrue(sessions.available());
        var saved = new YandexSessions.Saved("test-value", Instant.ofEpochSecond(2_000_000_000L));
        try {
            sessions.save("test-client", saved);
            assertEquals(saved, sessions.load("test-client"));
        } finally {
            sessions.delete();
        }
        assertNull(sessions.load("test-client"));
    }

    private static final class MemoryVault implements SystemSessionVault {
        private String data;

        @Override public boolean available() { return true; }
        @Override public String read() { return data; }
        @Override public void write(String value) { data = value; }
        @Override public void remove() { data = null; }
    }
}
