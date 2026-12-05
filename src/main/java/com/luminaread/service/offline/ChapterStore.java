package com.luminaread.service.offline;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardOpenOption.READ;

/** Stores complete, immutable chapter versions. Each chapter appears only after every part has been written. */
public final class ChapterStore {
    private static final Logger LOG = Logger.getLogger(ChapterStore.class.getName());
    private static final int MAGIC = 0x4c524301;
    private static final int MAX_CHAPTERS = 2_000;
    public static final int MAX_PARTS = 600;
    public static final int MAX_PART_BYTES = 20 * 1024 * 1024;
    private static final int MAX_FIELDS = 32;
    private static final int MAX_FIELD_CHARS = 4_096;
    private static final int MAX_MANIFEST = 64 * 1024;
    private static final long MAX_CHAPTER = 128L * 1024 * 1024;
    private static final long MAX_STORE = 2L * 1024 * 1024 * 1024;
    private static final Pattern SLOT = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern TEMP = Pattern.compile("(partial|discarded)-[0-9]+");
    private static final String MANIFEST = "chapter.bin";

    private final Path root;
    private final ReentrantLock downloads = new ReentrantLock();

    public ChapterStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public static ChapterStore forProfile(String kind) {
        if (!"manga".equals(kind) && !"ranobe".equals(kind)) throw new IllegalArgumentException("Тип главы");
        return new ChapterStore(Path.of(System.getProperty("user.home"), ".luminaread", "offline", kind));
    }

    public record Key(String titleId, String chapterId) {
        public Key {
            if (!validId(titleId) || !validId(chapterId)) {
                throw new IllegalArgumentException("Некорректный идентификатор главы.");
            }
        }

        private static boolean validId(String id) {
            return id != null && !id.isBlank() && id.length() <= MAX_FIELD_CHARS
                    && id.codePoints().noneMatch(value -> value >= Character.MIN_SURROGATE
                    && value <= Character.MAX_SURROGATE);
        }
    }

    public record Entry(Key key, String title, String label, Map<String, String> metadata, int parts, long bytes) {
        public Entry {
            metadata = Map.copyOf(metadata);
        }
    }

    @FunctionalInterface
    public interface Writer {
        void write(PartWriter output) throws Exception;
    }

    @FunctionalInterface
    public interface PartWriter {
        void add(byte[] bytes) throws IOException;
    }

    public synchronized List<Entry> list() throws IOException {
        return inventory(false).entries();
    }

    public synchronized Optional<Entry> find(Key key) throws IOException {
        if (!checkedRoot(false)) return Optional.empty();
        return recoverableManifest(key).map(Manifest::entry);
    }

    public synchronized byte[] read(Key key, int index) throws IOException {
        if (!checkedRoot(false)) throw missing();
        Manifest manifest = findManifest(key).orElseThrow(ChapterStore::missing);
        if (index < 0 || index >= manifest.parts().size()) throw new IOException("Такой части главы нет.");
        Part part = manifest.parts().get(index);
        byte[] bytes = readFile(partPath(slot(key), index), MAX_PART_BYTES);
        if (bytes.length != part.size() || checksum(bytes) != part.crc()) {
            throw new IOException("Файл скачанной главы повреждён.");
        }
        return bytes;
    }

    public Entry save(Key key, String title, String label, Map<String, String> metadata, Writer writer) throws Exception {
        Objects.requireNonNull(writer);
        var fields = Map.copyOf(metadata);
        field(title);
        field(label);
        if (fields.size() > MAX_FIELDS) throw new IOException("Слишком много свойств главы.");
        for (var field : fields.entrySet()) {
            field(field.getKey());
            field(field.getValue());
        }

        downloads.lockInterruptibly();
        Path staging = null;
        Path trash = null;
        try {
            Path target = slot(key);
            long available;
            synchronized (this) {
                checkedRoot(true);
                var existing = recoverableManifest(key);
                if (existing.isPresent()) return existing.get().entry();
                available = availableSpace(target, true);
                staging = Files.createTempDirectory(root, "partial-");
            }
            var output = new Draft(staging, Math.min(MAX_CHAPTER, available));
            writer.write(output::add);
            checkCancelled();
            if (output.parts.isEmpty()) throw new IOException("Глава не содержит данных для чтения.");
            var entry = new Entry(key, title, label, fields, output.parts.size(), output.bytes);
            Files.write(staging.resolve(MANIFEST), encode(new Manifest(entry, output.parts)));
            synchronized (this) {
                checkCancelled();
                checkedRoot(false);
                var existing = recoverableManifest(key);
                if (existing.isPresent()) return existing.get().entry();
                if (entry.bytes() > availableSpace(target, false)) throw noSpace();
                // Only an unreadable chapter can be replaced, after its replacement is complete.
                if (attributes(target) != null) trash = quarantine(target);
                try {
                    Files.move(staging, target, ATOMIC_MOVE);
                    staging = null;
                } catch (IOException | RuntimeException ex) {
                    if (trash != null) {
                        try {
                            Files.move(trash.resolve("chapter"), target, ATOMIC_MOVE);
                        } catch (IOException | RuntimeException rollback) {
                            ex.addSuppressed(rollback);
                            trash = null; // Preserve the quarantined data if rollback also fails.
                        }
                    }
                    throw ex;
                }
            }
            return entry;
        } finally {
            try {
                discard(staging);
                discard(trash);
            } finally {
                downloads.unlock();
            }
        }
    }

    private long availableSpace(Path target, boolean cleanStaging) throws IOException {
        boolean replacing = attributes(target) != null;
        var current = inventory(cleanStaging);
        int slots = current.slots() - (replacing ? 1 : 0);
        long occupied = current.bytes() - (replacing ? MAX_CHAPTER : 0);
        if (slots >= MAX_CHAPTERS || occupied >= MAX_STORE) throw noSpace();
        return MAX_STORE - Math.max(0, occupied);
    }

    public void remove(Key key) throws IOException {
        Path trash;
        synchronized (this) {
            if (!checkedRoot(false)) return;
            Path target = slot(key);
            if (attributes(target) == null) return;
            checkCancelled();
            trash = quarantine(target);
        }
        discard(trash);
    }

    private Path quarantine(Path target) throws IOException {
        if (!Files.isDirectory(target, NOFOLLOW_LINKS)) throw new IOException("Некорректная папка главы.");
        Path trash = Files.createTempDirectory(root, "discarded-");
        try {
            Files.move(target, trash.resolve("chapter"), ATOMIC_MOVE);
            return trash;
        } catch (IOException | RuntimeException ex) {
            discard(trash);
            throw ex;
        }
    }

    private Optional<Manifest> recoverableManifest(Key key) throws IOException {
        try {
            return findManifest(key);
        } catch (IOException ex) {
            checkCancelled();
            if (!Files.isDirectory(slot(key), NOFOLLOW_LINKS)) throw ex;
            LOG.log(Level.FINE, "Повреждённую офлайн-главу можно скачать повторно.", ex);
            return Optional.empty();
        }
    }

    private Inventory inventory(boolean cleanStaging) throws IOException {
        if (!checkedRoot(false)) return new Inventory(List.of(), 0, 0);
        var entries = new ArrayList<Entry>();
        long total = 0;
        int slots = 0;
        int seen = 0;
        try (var dirs = Files.newDirectoryStream(root)) {
            for (Path dir : dirs) {
                checkCancelled();
                if (++seen > 2 * MAX_CHAPTERS) throw new IOException("Слишком много записей в офлайн-хранилище.");
                String name = dir.getFileName().toString();
                if (SLOT.matcher(name).matches()) {
                    slots++;
                    try {
                        Manifest manifest = loadManifest(dir);
                        if (!dir.equals(slot(manifest.entry().key()))) throw new IOException("Неверная папка главы.");
                        entries.add(manifest.entry());
                        total += manifest.entry().bytes();
                    } catch (IOException ex) {
                        checkCancelled();
                        LOG.log(Level.FINE, "Повреждённая офлайн-глава пропущена.", ex);
                        // Reserve space for a broken chapter until the user removes it.
                        total += MAX_CHAPTER;
                    }
                } else if (cleanStaging && TEMP.matcher(name).matches() && Files.isDirectory(dir, NOFOLLOW_LINKS)) {
                    var modified = Files.getLastModifiedTime(dir, NOFOLLOW_LINKS);
                    if (modified.toInstant().isBefore(Instant.now().minus(Duration.ofDays(1)))) discard(dir);
                }
            }
        }
        entries.sort(Comparator.comparing(Entry::title, String.CASE_INSENSITIVE_ORDER).thenComparing(Entry::label)
                .thenComparing(entry -> entry.key().chapterId()));
        return new Inventory(List.copyOf(entries), slots, total);
    }

    private Optional<Manifest> findManifest(Key key) throws IOException {
        Path dir = slot(key);
        if (attributes(dir) == null) return Optional.empty();
        Manifest manifest = loadManifest(dir);
        if (!key.equals(manifest.entry().key())) throw new IOException("Неверный идентификатор главы.");
        return Optional.of(manifest);
    }

    private static Manifest loadManifest(Path dir) throws IOException {
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) throw new IOException("Некорректная папка главы.");
        byte[] data = readFile(dir.resolve(MANIFEST), MAX_MANIFEST);
        try (var in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readInt() != MAGIC) throw new IOException("Неизвестный формат офлайн-главы.");
            var key = new Key(in.readUTF(), in.readUTF());
            String title = in.readUTF();
            String label = in.readUTF();
            field(title);
            field(label);
            int fieldCount = in.readInt();
            if (fieldCount < 0 || fieldCount > MAX_FIELDS) throw new IOException("Повреждены свойства главы.");
            var metadata = new LinkedHashMap<String, String>();
            for (int i = 0; i < fieldCount; i++) {
                String name = in.readUTF();
                String value = in.readUTF();
                field(name);
                field(value);
                if (metadata.putIfAbsent(name, value) != null) throw new IOException("Повтор свойства главы.");
            }
            int count = in.readInt();
            if (count < 1 || count > MAX_PARTS) throw new IOException("Неверное число частей главы.");
            var parts = new ArrayList<Part>(count);
            long bytes = 0;
            for (int i = 0; i < count; i++) {
                int size = in.readInt();
                int crc = in.readInt();
                if (size < 1 || size > MAX_PART_BYTES || size > MAX_CHAPTER - bytes) {
                    throw new IOException("Неверный размер части главы.");
                }
                parts.add(new Part(size, crc));
                bytes += size;
            }
            if (in.read() != -1) throw new IOException("Повреждён список частей главы.");
            return new Manifest(new Entry(key, title, label, metadata, count, bytes), parts);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Повреждены свойства офлайн-главы.", ex);
        }
    }

    private static byte[] encode(Manifest manifest) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            var entry = manifest.entry();
            out.writeInt(MAGIC);
            out.writeUTF(entry.key().titleId());
            out.writeUTF(entry.key().chapterId());
            out.writeUTF(entry.title());
            out.writeUTF(entry.label());
            out.writeInt(entry.metadata().size());
            for (var field : entry.metadata().entrySet()) {
                out.writeUTF(field.getKey());
                out.writeUTF(field.getValue());
            }
            out.writeInt(entry.parts());
            for (Part part : manifest.parts()) {
                out.writeInt(part.size());
                out.writeInt(part.crc());
            }
        }
        if (bytes.size() > MAX_MANIFEST) throw new IOException("Свойства главы превышают допустимый размер.");
        return bytes.toByteArray();
    }

    private boolean checkedRoot(boolean create) throws IOException {
        var info = attributes(root);
        if (info == null && create) {
            Files.createDirectories(root);
            info = attributes(root);
        }
        if (info == null) return false;
        if (!info.isDirectory()) throw new IOException("Недоступна папка офлайн-глав.");
        return true;
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        } catch (NoSuchFileException ex) {
            return null;
        }
    }

    private Path slot(Key key) {
        var digest = sha256();
        digest.update(key.titleId().getBytes(StandardCharsets.UTF_8));
        // Hash each component separately so IDs containing any delimiter are still unambiguous.
        byte[] title = digest.digest();
        byte[] chapter = digest.digest(key.chapterId().getBytes(StandardCharsets.UTF_8));
        digest.update(title);
        return root.resolve(HexFormat.of().formatHex(digest.digest(chapter)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required by Java", ex);
        }
    }

    private static byte[] readFile(Path file, int maximum) throws IOException {
        var info = attributes(file);
        if (info == null || !info.isRegularFile() || info.size() < 1 || info.size() > maximum) {
            throw new IOException("Файл офлайн-главы недоступен или слишком велик.");
        }
        try (SeekableByteChannel input = Files.newByteChannel(file, READ, NOFOLLOW_LINKS)) {
            var buffer = ByteBuffer.allocate((int) info.size());
            while (buffer.hasRemaining()) {
                checkCancelled();
                if (input.read(buffer) < 0) throw new IOException("Файл офлайн-главы неполный.");
            }
            if (input.read(ByteBuffer.allocate(1)) != -1) throw new IOException("Файл офлайн-главы изменился.");
            return buffer.array();
        }
    }

    private static Path partPath(Path dir, int index) {
        return dir.resolve("part-" + index + ".bin");
    }

    private static int checksum(byte[] bytes) {
        var crc = new CRC32();
        crc.update(bytes);
        return (int) crc.getValue();
    }

    private static void discard(Path dir) {
        if (dir == null) return;
        try (var paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (IOException | RuntimeException ex) {
            LOG.log(Level.WARNING, "Не удалось очистить временные файлы офлайн-главы.", ex);
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Загрузка отменена.");
    }

    private static void field(String value) throws IOException {
        if (value == null || value.length() > MAX_FIELD_CHARS) throw new IOException("Некорректные свойства главы.");
    }

    private static IOException missing() {
        return new IOException("Глава отсутствует на устройстве.");
    }

    private static IOException noSpace() {
        return new IOException("Достигнут предел офлайн-хранилища. Удалите ненужные главы.");
    }

    private record Part(int size, int crc) {}
    private record Manifest(Entry entry, List<Part> parts) {}
    private record Inventory(List<Entry> entries, int slots, long bytes) {}

    private static final class Draft {
        private final Path dir;
        private final long limit;
        private final List<Part> parts = new ArrayList<>();
        private long bytes;

        private Draft(Path dir, long limit) {
            this.dir = dir;
            this.limit = limit;
        }

        void add(byte[] data) throws IOException {
            checkCancelled();
            if (data == null || data.length == 0) throw new IOException("Получена пустая часть главы.");
            if (parts.size() >= MAX_PARTS || data.length > MAX_PART_BYTES || data.length > limit - bytes) throw noSpace();
            Files.write(partPath(dir, parts.size()), data);
            parts.add(new Part(data.length, checksum(data)));
            bytes += data.length;
        }
    }
}
