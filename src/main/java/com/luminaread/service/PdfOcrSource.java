package com.luminaread.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Tracks the same PDF through extraction, hashing and per-page recognition. */
public final class PdfOcrSource {
    public static final class Changed extends IOException {
        private Changed() {
            super("PDF изменился во время чтения. Откройте его снова.");
        }
    }

    private final Path original;
    private final Path file;
    private final Stamp stamp;

    private PdfOcrSource(Path original, Path file, Stamp stamp) {
        this.original = original;
        this.file = file;
        this.stamp = stamp;
    }

    public static PdfOcrSource open(Path source) throws IOException {
        Path original = source.toAbsolutePath();
        Path file = original.toRealPath();
        return new PdfOcrSource(original, file, Stamp.read(file));
    }

    public Path file() {
        return file;
    }

    /** Rehashes the bytes of this revision, including when a replacement has the old timestamps. */
    public String fingerprint() throws IOException {
        verify();
        String hash = BookFingerprint.read(file, stamp.size(), NOFOLLOW_LINKS);
        verify();
        return hash;
    }

    public void verify() throws IOException {
        if (!original.toRealPath().equals(file) || !stamp.equals(Stamp.read(file))) throw new Changed();
    }

    /** Filesystems without a change timestamp need a content check before publishing OCR. */
    public void verifyForCache(String expectedFingerprint) throws IOException {
        if (stamp.changed() != null) verify();
        else if (!fingerprint().equals(expectedFingerprint)) throw new Changed();
    }

    private record Stamp(long size, FileTime modified, FileTime created, Object key, FileTime changed) {
        static Stamp read(Path file) throws IOException {
            var info = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (!info.isRegularFile()) throw new IOException("PDF недоступен для чтения.");
            return new Stamp(info.size(), info.lastModifiedTime(), info.creationTime(), info.fileKey(), changeTime(file));
        }

        private static FileTime changeTime(Path file) throws IOException {
            try {
                return (FileTime) Files.getAttribute(file, "unix:ctime", NOFOLLOW_LINKS);
            } catch (UnsupportedOperationException | IllegalArgumentException noChangeTime) {
                return null;
            }
        }
    }
}
