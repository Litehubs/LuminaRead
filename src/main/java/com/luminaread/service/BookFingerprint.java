package com.luminaread.service;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

final class BookFingerprint {
    private BookFingerprint() {}

    static String read(Path file) throws IOException {
        return read(file, Long.MAX_VALUE);
    }

    static String read(Path file, long limit, OpenOption... options) throws IOException {
        MessageDigest digest = sha256();
        try (var input = new DigestInputStream(Files.newInputStream(file, options), digest)) {
            byte[] buffer = new byte[64 * 1024];
            for (int count; (count = input.read(buffer)) != -1; ) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Чтение отменено.");
                if (count > limit) throw new IOException("Файл вырос во время чтения.");
                limit -= count;
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required by Java", ex);
        }
    }
}
