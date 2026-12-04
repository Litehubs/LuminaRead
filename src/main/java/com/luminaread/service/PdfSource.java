package com.luminaread.service;

import com.luminaread.parser.PdfPages;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Tracks the same PDF through extraction, hashing and page operations. */
public final class PdfSource {
    /** Page and text workers share the first observed version of the open file. */
    public static final class Session {
        private final Path path;
        private final AtomicReference<PdfSource> opened = new AtomicReference<>();

        public Session(Path path) {
            this.path = Objects.requireNonNull(path);
        }

        public PdfSource verify() throws IOException {
            PdfSource current = opened.get();
            if (current == null) {
                PdfSource captured = open(path);
                current = opened.compareAndExchange(null, captured);
                if (current == null) current = captured;
            }
            current.verify();
            return current;
        }

        public BufferedImage render(int page, int edge) throws IOException, InterruptedException {
            PdfSource source = verify();
            BufferedImage image = PdfPages.render(source.file(), page, edge);
            source.verify();
            return image;
        }

        public List<PdfPages.PageSize> sizes(int pages) throws IOException, InterruptedException {
            PdfSource source = verify();
            var sizes = PdfPages.sizes(source.file(), pages);
            source.verify();
            return sizes;
        }
    }

    public static final class Changed extends IOException {
        private Changed() {
            super("PDF изменился во время чтения. Откройте его снова.");
        }
    }

    private final Path original;
    private final Path file;
    private final Stamp stamp;

    private PdfSource(Path original, Path file, Stamp stamp) {
        this.original = original;
        this.file = file;
        this.stamp = stamp;
    }

    public static PdfSource open(Path source) throws IOException {
        Path original = source.toAbsolutePath();
        Path file = original.toRealPath();
        return new PdfSource(original, file, Stamp.read(file));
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
            if (!info.isRegularFile() || info.size() == 0 || info.size() > PdfPages.MAX_SOURCE_BYTES) {
                throw new IOException("PDF недоступен или превышает допустимый размер.");
            }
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
