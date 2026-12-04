package com.luminaread.service;

import com.luminaread.parser.PdfTextLayer;
import com.luminaread.util.AtomicFile;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Local, disposable OCR results. A profile shares one cache between readers and settings. */
public final class PdfOcrCache {
    public static final int MAX_TEXT_CHARS = 4_000_000;
    public static final int MAX_RANGES = 500_000;

    private static final int MAGIC = 0x4c4f4301;
    private static final int HASH_BYTES = 32;
    private static final int FIXED_BYTES = HASH_BYTES + 6 * Integer.BYTES;
    private static final int RANGE_BYTES = 2 * Integer.BYTES + 4 * Double.BYTES;
    private static final int MAX_PAGES = 5_000;
    private static final int MAX_RECORD_BYTES = 1024 * 1024;
    private static final long MAX_DOCUMENT_BYTES = 32L * 1024 * 1024;
    private static final long MAX_CACHE_BYTES = 128L * 1024 * 1024;
    private static final int MAX_FILES = 12_000;
    private static final int MAX_SCAN_ENTRIES = 2 * MAX_FILES;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern RECORD = Pattern.compile("(v1-[0-9a-f]{64}-([1-9][0-9]{0,3}))-(0|[1-9][0-9]{0,3})\\.bin");
    private static final Pattern TEMPORARY = Pattern.compile("\\.luminaread-[0-9]+\\.tmp");
    private static final Set<PosixFilePermission> PRIVATE_DIRECTORY = PosixFilePermissions.fromString("rwx------");

    private final Path root;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile Generation generation = new Generation();
    private Inventory inventory;

    public PdfOcrCache(Path root) {
        this.root = root.toAbsolutePath().normalize();
        if (this.root.getParent() == null) throw new IllegalArgumentException("Нужна папка кэша PDF OCR");
    }

    public Session open(String sha256, int pageCount) {
        if (!SHA256.matcher(sha256).matches() || pageCount < 1 || pageCount > MAX_PAGES) {
            throw new IllegalArgumentException("Некорректный ключ кэша PDF OCR");
        }
        return new Session(sha256, pageCount, generation);
    }

    public void clear() throws IOException {
        try {
            lock.lockInterruptibly();
            try {
                generation = new Generation();
                inventory = null;
                if (!checkRoot(false)) return;
                int visited = 0;
                try (var files = Files.newDirectoryStream(root)) {
                    for (Path file : files) {
                        checkInterrupted();
                        if (++visited > MAX_SCAN_ENTRIES) throw scanLimitExceeded();
                        String name = file.getFileName().toString();
                        if (documentKey(name) != null || TEMPORARY.matcher(name).matches()) deleteRecord(file);
                    }
                } catch (DirectoryIteratorException ex) {
                    throw ex.getCause();
                }
            } finally {
                lock.unlock();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            var failure = new InterruptedIOException("Очистка кэша PDF OCR прервана");
            failure.initCause(ex);
            throw failure;
        }
    }

    private static final class Generation {}

    public final class Session {
        private final String key;
        private final byte[] hash;
        private final int pageCount;
        private final Generation openedGeneration;

        private Session(String sha256, int pageCount, Generation openedGeneration) {
            this.key = "v1-" + sha256 + "-" + pageCount;
            this.hash = HexFormat.of().parseHex(sha256);
            this.pageCount = pageCount;
            this.openedGeneration = openedGeneration;
        }

        public Map<Integer, PdfTextLayer.Page> load() throws IOException, InterruptedException {
            lock.lockInterruptibly();
            try {
                if (openedGeneration != generation || !checkRoot(false)) return Map.of();
                var pages = new HashMap<Integer, PdfTextLayer.Page>();
                long remainingBytes = MAX_DOCUMENT_BYTES;
                int remainingChars = MAX_TEXT_CHARS;
                int remainingRanges = MAX_RANGES;
                for (int index = 0; index < pageCount; index++) {
                    checkInterrupted();
                    try {
                        Path file = pagePath(index);
                        var attrs = attributes(file);
                        if (attrs == null || !attrs.isRegularFile() || attrs.size() < FIXED_BYTES
                                || attrs.size() > MAX_RECORD_BYTES || attrs.size() > remainingBytes) continue;
                        remainingBytes -= attrs.size();
                        byte[] bytes;
                        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                            bytes = input.readNBytes((int) attrs.size() + 1);
                        }
                        if (bytes.length != attrs.size()) continue;
                        var page = decode(bytes, index, remainingChars, remainingRanges);
                        if (page == null) continue;
                        pages.put(index, page);
                        remainingChars -= page.text().length();
                        remainingRanges -= page.ranges().size();
                    } catch (IOException | IllegalArgumentException ignored) {
                        checkInterrupted();
                        // Damaged or inaccessible records are cache misses.
                    }
                }
                return Map.copyOf(pages);
            } finally {
                lock.unlock();
            }
        }

        public void save(int index, PdfTextLayer.Page page) throws IOException, InterruptedException {
            Objects.checkIndex(index, pageCount);
            if (openedGeneration != generation) return;
            byte[] bytes = encode(index, page);
            lock.lockInterruptibly();
            try {
                if (openedGeneration != generation) return;
                checkRoot(true);
                Path file = pagePath(index);
                var attrs = attributes(file);
                if (attrs != null && !attrs.isRegularFile()) throw invalidCache();
                if (inventory == null) inventory = scan();
                inventory.reserve(key, file, bytes.length);
                AtomicFile.write(file, bytes.length, output -> output.write(bytes));
                inventory.put(key, file, bytes.length, FileTime.fromMillis(System.currentTimeMillis()));
            } catch (IOException ex) {
                inventory = null;
                checkInterrupted();
                throw ex;
            } finally {
                lock.unlock();
            }
        }

        private Path pagePath(int index) {
            return root.resolve(key + "-" + index + ".bin");
        }

        private byte[] encode(int index, PdfTextLayer.Page page) throws IOException, InterruptedException {
            checkInterrupted();
            int rangeCount = page.ranges().size();
            long minimumSize = FIXED_BYTES + (long) rangeCount * RANGE_BYTES + page.text().length();
            if (minimumSize > MAX_RECORD_BYTES) throw invalidRecord();
            ByteBuffer text = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(page.text()));
            int size = FIXED_BYTES + rangeCount * RANGE_BYTES + text.remaining();
            if (size > MAX_RECORD_BYTES) throw invalidRecord();
            var data = ByteBuffer.allocate(size);
            data.putInt(MAGIC).put(hash).putInt(pageCount).putInt(index);
            data.putInt(text.remaining()).putInt(rangeCount).put(text);
            for (var range : page.ranges()) {
                checkInterrupted();
                var box = range.box();
                data.putInt(range.start()).putInt(range.end());
                data.putDouble(box.x()).putDouble(box.y()).putDouble(box.width()).putDouble(box.height());
            }
            data.putInt(checksum(data.array()));
            return data.array();
        }

        private PdfTextLayer.Page decode(byte[] bytes, int index, int remainingChars, int remainingRanges)
                throws IOException, InterruptedException {
            var data = ByteBuffer.wrap(bytes);
            if (data.getInt() != MAGIC || data.getInt(bytes.length - Integer.BYTES) != checksum(bytes)) {
                throw invalidRecord();
            }
            for (byte expected : hash) {
                if (data.get() != expected) throw invalidRecord();
            }
            if (data.getInt() != pageCount || data.getInt() != index) throw invalidRecord();
            int textSize = data.getInt();
            int rangeCount = data.getInt();
            if (textSize < 0 || rangeCount < 0 || FIXED_BYTES + (long) textSize + (long) rangeCount * RANGE_BYTES
                    != bytes.length) throw invalidRecord();
            if (rangeCount > remainingRanges) return null;
            String text = StandardCharsets.UTF_8.newDecoder().decode(data.slice(data.position(), textSize)).toString();
            if (rangeCount > text.length()) throw invalidRecord();
            if (text.length() > remainingChars) return null;
            data.position(data.position() + textSize);
            var ranges = new ArrayList<PdfTextLayer.Range>(rangeCount);
            for (int i = 0; i < rangeCount; i++) {
                checkInterrupted();
                int start = data.getInt();
                int end = data.getInt();
                var box = new PdfTextLayer.Box(data.getDouble(), data.getDouble(), data.getDouble(), data.getDouble());
                ranges.add(new PdfTextLayer.Range(start, end, box));
            }
            return new PdfTextLayer.Page(text, ranges);
        }
    }

    private boolean checkRoot(boolean create) throws IOException {
        var parent = attributes(root.getParent());
        if (parent == null && !create) return false;
        if (parent == null || !parent.isDirectory()) throw invalidCache();
        var attrs = attributes(root);
        if (attrs == null && !create) return false;
        if (attrs != null && !attrs.isDirectory()) throw invalidCache();
        var posix = Files.getFileAttributeView(root, PosixFileAttributeView.class, NOFOLLOW_LINKS);
        if (attrs == null) {
            if (posix == null) Files.createDirectory(root);
            else Files.createDirectory(root, PosixFilePermissions.asFileAttribute(PRIVATE_DIRECTORY));
        } else if (posix != null && !posix.readAttributes().permissions().equals(PRIVATE_DIRECTORY)) {
            posix.setPermissions(PRIVATE_DIRECTORY);
        }
        return true;
    }

    private Inventory scan() throws IOException, InterruptedException {
        var result = new Inventory();
        int visited = 0;
        try (var files = Files.newDirectoryStream(root)) {
            for (Path file : files) {
                checkInterrupted();
                if (++visited > MAX_SCAN_ENTRIES) throw scanLimitExceeded();
                String name = file.getFileName().toString();
                String key = documentKey(name);
                if (key != null) {
                    var attrs = attributes(file);
                    if (attrs != null && attrs.isRegularFile()) {
                        result.put(key, file, Math.min(attrs.size(), MAX_CACHE_BYTES + 1), attrs.lastModifiedTime());
                    }
                } else if (TEMPORARY.matcher(name).matches()) {
                    deleteRecord(file);
                }
            }
        } catch (DirectoryIteratorException ex) {
            throw ex.getCause();
        }
        return result;
    }

    private static String documentKey(String filename) {
        var match = RECORD.matcher(filename);
        if (!match.matches()) return null;
        int pageCount = Integer.parseInt(match.group(2));
        int index = Integer.parseInt(match.group(3));
        return pageCount <= MAX_PAGES && index < pageCount ? match.group(1) : null;
    }

    private record Entry(long size, FileTime modified) {}

    private static final class DocumentUsage {
        private final Map<Path, Entry> pages = new HashMap<>();
        private long bytes;
        private FileTime newest = FileTime.fromMillis(Long.MIN_VALUE);
    }

    private static final class Inventory {
        private final Map<String, DocumentUsage> documents = new HashMap<>();
        private long bytes;
        private int files;

        private void put(String key, Path file, long size, FileTime modified) {
            var document = documents.computeIfAbsent(key, ignored -> new DocumentUsage());
            var previous = document.pages.put(file, new Entry(size, modified));
            if (previous == null) files++;
            long delta = size - (previous == null ? 0 : previous.size());
            document.bytes += delta;
            bytes += delta;
            if (modified.compareTo(document.newest) > 0) document.newest = modified;
        }

        private void reserve(String key, Path target, int size) throws IOException, InterruptedException {
            var current = documents.get(key);
            var previous = current == null ? null : current.pages.get(target);
            long delta = size - (previous == null ? 0 : previous.size());
            int newFiles = previous == null ? 1 : 0;
            if (current != null && current.bytes + delta > MAX_DOCUMENT_BYTES) {
                var oldest = current.pages.entrySet().stream()
                        .filter(page -> !page.getKey().equals(target))
                        .sorted(Map.Entry.comparingByValue(Comparator.comparing(Entry::modified))).toList();
                for (var page : oldest) {
                    if (current.bytes + delta <= MAX_DOCUMENT_BYTES) break;
                    remove(current, page.getKey());
                }
            }
            if (bytes + delta <= MAX_CACHE_BYTES && files + newFiles <= MAX_FILES) return;
            var oldest = documents.entrySet().stream().filter(doc -> !doc.getKey().equals(key))
                    .sorted(Map.Entry.comparingByValue(Comparator.comparing(doc -> doc.newest))).toList();
            for (var entry : oldest) {
                if (bytes + delta <= MAX_CACHE_BYTES && files + newFiles <= MAX_FILES) break;
                var document = entry.getValue();
                for (Path file : new ArrayList<>(document.pages.keySet())) remove(document, file);
                documents.remove(entry.getKey());
            }
            if (bytes + delta > MAX_CACHE_BYTES || files + newFiles > MAX_FILES) throw invalidCache();
        }

        private void remove(DocumentUsage document, Path file) throws IOException, InterruptedException {
            checkInterrupted();
            deleteRecord(file);
            long size = document.pages.remove(file).size();
            document.bytes -= size;
            bytes -= size;
            files--;
        }
    }

    private static void deleteRecord(Path file) throws IOException {
        var attrs = attributes(file);
        if (attrs != null && attrs.isRegularFile()) Files.deleteIfExists(file);
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        } catch (NoSuchFileException ignored) {
            return null;
        }
    }

    private static int checksum(byte[] bytes) {
        var crc = new CRC32();
        crc.update(bytes, 0, bytes.length - Integer.BYTES);
        return (int) crc.getValue();
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
    }

    private static IOException invalidRecord() {
        return new IOException("Некорректная запись кэша PDF OCR");
    }

    private static IOException invalidCache() {
        return new IOException("Недоступна папка кэша PDF OCR");
    }

    private static IOException scanLimitExceeded() {
        return new IOException("Слишком много записей в папке кэша PDF OCR");
    }
}
