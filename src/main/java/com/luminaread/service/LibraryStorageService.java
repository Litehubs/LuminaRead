package com.luminaread.service;

import com.luminaread.config.OpdsCatalogConfig;
import com.luminaread.config.ReaderDisplayConfig;
import com.luminaread.config.SettingsJsonRepository;
import com.luminaread.model.Book;
import com.luminaread.model.BookCollection;
import com.luminaread.model.BookContent;
import com.luminaread.model.Bookmark;
import com.luminaread.model.Chapter;
import com.luminaread.model.Highlight;
import com.luminaread.model.PdfNoteAnchor;
import com.luminaread.model.ReaderSettings;
import com.luminaread.parser.BookParserRegistry;
import com.luminaread.util.AtomicFile;
import com.luminaread.util.HtmlSanitizer;
import com.luminaread.util.WeightedCache;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.InterruptedIOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.io.Serializable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

public class LibraryStorageService {
    static final long MAX_STATE_BYTES = 256L * 1024 * 1024;
    private static final long MAX_COVER_BYTES = 64L * 1024 * 1024;
    private static final int MAX_STATE_ENTRIES = 1_000_000;
    private static final Set<Class<?>> STATE_CLASSES = Set.of(
            PersistentState.class, Book.class, BookCollection.class, Bookmark.class, Highlight.class, ReaderSettings.class,
            PdfNoteAnchor.class,
            ReaderDisplayConfig.class, OpdsCatalogConfig.class, ReaderDisplayConfig.TextAlignment.class,
            ReaderDisplayConfig.ReadingMode.class, ReaderSettings.TextAlignment.class,
            ReaderSettings.ReadingMode.class, ArrayList.class, String.class, Enum.class
    );

    private static ObjectInputFilter.Status filterState(ObjectInputFilter.FilterInfo input) {
        if (input.depth() > 32 || input.references() > MAX_STATE_ENTRIES || input.streamBytes() > MAX_STATE_BYTES) {
            return ObjectInputFilter.Status.REJECTED;
        }
        Class<?> type = input.serialClass();
        if (type == null) return ObjectInputFilter.Status.UNDECIDED;
        if (type == byte[].class && input.arrayLength() <= MAX_COVER_BYTES
                || type == Object[].class && input.arrayLength() <= MAX_STATE_ENTRIES
                || type == double[].class && input.arrayLength() <= 4L * PdfNoteAnchor.MAX_BOXES
                || STATE_CLASSES.contains(type)) {
            return ObjectInputFilter.Status.ALLOWED;
        }
        return ObjectInputFilter.Status.REJECTED;
    }


    static class PersistentState implements Serializable {
        private static final long serialVersionUID = 1L;
        List<Book> books = new ArrayList<>();
        List<BookCollection> collections = new ArrayList<>();
        List<Bookmark> bookmarks = new ArrayList<>();
        List<Highlight> highlights = new ArrayList<>();
        ReaderSettings settings = new ReaderSettings();
        // False for older serialized files, whose settings.json must still be imported.
        boolean settingsEmbeddedAuthoritative;
        String progressGeneration;
    }

    private final Path dataDir;
    private final Path booksDir;
    private final Path stateFile;
    private final Path pendingRestore;
    private final Object restoreLock = new Object();
    private final long stateLimit;
    private final BookCopies copies;
    private final PdfOcrCache pdfOcrCache;
    private final SettingsJsonRepository settingsJsonRepository = new SettingsJsonRepository();
    private final ProgressStore progress;
    private final Map<String, ProgressStore.Position> checkpoints = new HashMap<>();
    private final Set<String> bookIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private PersistentState state;
    private volatile RestoreStatus restoreStatus = new RestoreStatus(false, "");
    private volatile Shelf shelf;
    private final java.util.concurrent.Executor writer = new java.util.concurrent.ThreadPoolExecutor(
            0, 1, 2, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), task -> {
                Thread thread = new Thread(task, "LuminaRead-Library");
                thread.setDaemon(true);
                return thread;
            });

    private record Shelf(List<Book> books, List<Bookmark> bookmarks, List<Highlight> highlights,
                         List<BookCollection> collections) {
        Set<String> members(String collectionId) {
            if (collectionId == null) return null;
            return collections.stream().filter(collection -> collection.id().equals(collectionId))
                    .findFirst().map(collection -> Set.copyOf(collection.bookIds())).orElse(Set.of());
        }
    }

    public record RestoreStatus(boolean pending, String failure) {}

    private void publishShelf() {
        shelf = new Shelf(List.copyOf(state.books), List.copyOf(state.bookmarks), List.copyOf(state.highlights),
                List.copyOf(state.collections));
    }

    public java.util.concurrent.CompletableFuture<Void> writeAsync(Runnable command) {
        return java.util.concurrent.CompletableFuture.runAsync(command, writer);
    }

    public void awaitWrites() throws InterruptedException, java.util.concurrent.ExecutionException {
        writeAsync(() -> {}).get();
    }

    private final WeightedCache<String, ParsedBook> parsedBookCache =
            new WeightedCache<>(8, 64L * 1024 * 1024);

    private record BookFile(Path path, long size, FileTime modified, FileTime created, Object key) {
        static BookFile read(Path path) throws IOException {
            Path absolute = path.toAbsolutePath();
            var attrs = Files.readAttributes(absolute, BasicFileAttributes.class);
            if (!attrs.isRegularFile()) throw new IOException("Путь книги не указывает на файл: " + absolute);
            return new BookFile(absolute, attrs.size(), attrs.lastModifiedTime(), attrs.creationTime(), attrs.fileKey());
        }
    }

    private record ParsedBook(BookFile file, String format, BookContent content) {
        static ParsedBook read(BookFile source) throws Exception {
            return read(source, null);
        }

        static ParsedBook read(BookFile source, String savedFormat) throws Exception {
            File file = source.path().toFile();
            var parsed = BookParserRegistry.getInstance().read(file, savedFormat);
            return new ParsedBook(source, parsed.format(), parsed.content());
        }

        void checkSource() throws IOException {
            if (!file.equals(BookFile.read(file.path()))) {
                throw new IOException("Файл книги изменился во время чтения. Откройте книгу снова.");
            }
        }
    }

    private void cacheBook(Book book, ParsedBook parsed) {
        parsedBookCache.put(book.getId(), parsed, parsed.content().estimatedBytes());
    }

    public LibraryStorageService() {
        this(Path.of(System.getProperty("user.home")));
    }

    LibraryStorageService(Path home) {
        this(home, MAX_STATE_BYTES);
    }

    LibraryStorageService(Path home, long stateLimit) {
        this.stateLimit = stateLimit;
        this.dataDir = home.resolve(".luminaread");
        this.booksDir = home.resolve("LuminaRead_Books");
        this.stateFile = dataDir.resolve("library_state.bin");
        this.pendingRestore = dataDir.resolve("library-restore.bin");
        this.copies = new BookCopies(booksDir);
        this.pdfOcrCache = new PdfOcrCache(dataDir.resolve("ocr-cache"));
        initDirectories();
        this.state = applyPendingRestore();
        if (state == null) loadState();
        if (state.collections == null) state.collections = new ArrayList<>();
        var generation = state.progressGeneration;
        if (generation != null && !ProgressStore.validId(generation)) {
            throw new IllegalStateException("Некорректный каталог прогресса в профиле.");
        }
        this.progress = new ProgressStore(dataDir.resolve(generation == null ? "progress" : "progress-" + generation));
        restoreProgress();
        publishShelf();
    }

    private void initDirectories() {
        try {
            Files.createDirectories(dataDir);
            Files.createDirectories(booksDir);
            copies.recover();
        } catch (IOException ex) {
            throw new UncheckedIOException("Не удалось создать папки библиотеки", ex);
        }
    }

    private void loadState() {
        if (Files.exists(stateFile)) {
            try {
                Object obj = readState();
                if (obj instanceof PersistentState loaded) {
                    this.state = loaded;
                    if (loaded.collections == null) loaded.collections = new ArrayList<>();
                    verifyCollections(loaded, loaded.books.stream().map(Book::getId).collect(Collectors.toSet()));
                    if (this.state.settings == null) {
                        this.state.settings = new ReaderSettings();
                    }
                    Path jsonSettingsFile = dataDir.resolve("settings.json");
                    if (!this.state.settingsEmbeddedAuthoritative && Files.exists(jsonSettingsFile)) {
                        loadLegacySettings(jsonSettingsFile);
                    }
                    return;
                }
                throw new IOException("Неизвестный формат библиотеки");
            } catch (IOException | ClassNotFoundException | RuntimeException ex) {
                throw new IllegalStateException("Не удалось прочитать библиотеку: " + stateFile
                        + ". Файл сохранён без изменений.", ex);
            }
        }
        this.state = new PersistentState();
        Path jsonSettingsFile = dataDir.resolve("settings.json");
        if (Files.exists(jsonSettingsFile)) {
            loadLegacySettings(jsonSettingsFile);
        }
    }

    private Object readState() throws IOException, ClassNotFoundException {
        return readState(stateFile, stateLimit, () -> false);
    }

    static PersistentState readBackupState(Path path, BooleanSupplier cancelled) throws IOException {
        try {
            if (readState(path, MAX_STATE_BYTES, cancelled, NOFOLLOW_LINKS) instanceof PersistentState catalog) {
                return catalog;
            }
        } catch (ClassNotFoundException ex) {
            throw new IOException("Неизвестная версия библиотеки.", ex);
        }
        throw new IOException("Неизвестный формат библиотеки.");
    }

    private static Object readState(Path path, long limit, BooleanSupplier cancelled, OpenOption... options)
            throws IOException, ClassNotFoundException {
        try (var file = Files.newByteChannel(path, options)) {
            if (file.size() > limit) throw new IOException("Файл библиотеки слишком большой");
            var checked = new FilterInputStream(Channels.newInputStream(file)) {
                @Override public int read(byte[] data, int offset, int length) throws IOException {
                    LibraryBackup.checkCancelled(cancelled);
                    return in.read(data, offset, length);
                }
            };
            try (var input = new ObjectInputStream(new BufferedInputStream(checked, 32768))) {
                ObjectInputFilter filter = LibraryStorageService::filterState;
                ObjectInputFilter existing = input.getObjectInputFilter();
                input.setObjectInputFilter(existing == null ? filter : ObjectInputFilter.merge(filter, existing));
                return input.readObject();
            }
        }
    }

    synchronized PersistentState backupSnapshot(ReaderSettings settings) {
        PersistentState captured = copyCatalog(settings);
        for (Book book : captured.books) {
            byte[] cover = book.getCoverImage();
            if (cover != null) book.setCoverImage(cover.clone());
        }
        captured.bookmarks.replaceAll(Bookmark::new);
        captured.highlights.replaceAll(Highlight::new);
        return captured;
    }

    private PersistentState copyCatalog(ReaderSettings settings) {
        var copy = new PersistentState();
        Map<String, ProgressStore.Position> positions;
        synchronized (progress) {
            positions = Map.copyOf(checkpoints);
        }
        for (Book live : state.books) {
            Book book = live.copyMetadata();
            var position = positions.get(book.getId());
            if (position != null) position.apply(book);
            copy.books.add(book);
        }
        copy.collections.addAll(state.collections);
        copy.bookmarks.addAll(state.bookmarks);
        copy.highlights.addAll(state.highlights);
        copy.settings = settings;
        copy.settingsEmbeddedAuthoritative = state.settingsEmbeddedAuthoritative;
        copy.progressGeneration = state.progressGeneration;
        return copy;
    }

    synchronized LibraryMerge.Plan planMerge(PersistentState incoming, Set<String> files,
                                               Map<String, LibraryMerge.FileCheck> checks,
                                               BooleanSupplier cancelled) throws IOException {
        if (restoreStatus.pending()) throw pendingMerge();
        return LibraryMerge.plan(state, incoming, files, checks, cancelled);
    }

    static void verifyMerge(LibraryMerge.Plan plan, LibraryMerge.Changes confirmed) throws IOException {
        if (!plan.changes().equals(confirmed)) {
            throw new IOException("Библиотека изменилась. Проверьте предпросмотр повторно.");
        }
    }

    synchronized void applyMerge(PersistentState incoming, Set<String> files, LibraryMerge.Changes confirmed,
                                  Map<String, LibraryMerge.FileCheck> checks, Map<String, Path> paths,
                                  BooleanSupplier cancelled) throws IOException {
        synchronized (restoreLock) {
            if (pendingRestoreAttributes() != null || restoreStatus.pending()) throw pendingMerge();
            var plan = LibraryMerge.plan(state, incoming, files, checks, cancelled);
            verifyMerge(plan, confirmed);
            LibraryBackup.checkCancelled(cancelled);
            var summary = confirmed.summary();
            if (summary.addedBooks() == 0 && summary.addedBookmarks() == 0 && summary.addedQuotes() == 0
                    && summary.addedCollections() == 0 && summary.updatedCollections() == 0
                    && summary.recoveredFiles() == 0) return;
            checkRecoveryPaths(plan, checks);

            var merged = copyCatalog(new ReaderSettings(state.settings));
            int firstAdded = merged.books.size();
            plan.addTo(merged, paths);
            merged.settingsEmbeddedAuthoritative = true;

            // A book that was previously removed may still have a checkpoint in the old journal.
            if (!plan.books().isEmpty()) {
                for (Book book : plan.books()) progress.remove(book.getId());
                try {
                    progress.flush();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    var failure = new InterruptedIOException("Объединение отменено.");
                    failure.initCause(ex);
                    throw failure;
                } catch (UncheckedIOException ex) {
                    throw new IOException("Не удалось подготовить записи прогресса.", ex);
                }
            }

            writeMergedCatalog(merged, cancelled);
            var importedBooks = merged.books.subList(firstAdded, merged.books.size());
            // Open readers keep the live Book and ReaderSettings instances.
            for (Book book : state.books) {
                if (confirmed.recoveries().containsKey(book.getId())) {
                    book.setFilePath(paths.get(book.getId()).toString());
                    parsedBookCache.remove(book.getId());
                }
            }
            state.books.addAll(importedBooks);
            state.bookmarks = merged.bookmarks;
            state.highlights = merged.highlights;
            state.collections = merged.collections;
            state.settingsEmbeddedAuthoritative = true;
            synchronized (progress) {
                for (Book book : importedBooks) {
                    checkpoints.put(book.getId(), ProgressStore.Position.from(book));
                    bookIds.add(book.getId());
                }
            }
            publishShelf();
        }
    }

    private static void checkRecoveryPaths(LibraryMerge.Plan plan, Map<String, LibraryMerge.FileCheck> checks)
            throws IOException {
        for (String id : plan.changes().recoveries().values()) {
            if (!Files.notExists(Path.of(checks.get(id).localPath()))) {
                throw new IOException("Расположение книги изменилось. Проверьте предпросмотр повторно.");
            }
        }
    }

    private void writeMergedCatalog(PersistentState merged, BooleanSupplier cancelled) throws IOException {
        LibraryBackup.validate(merged);
        Path staged = Files.createTempFile(dataDir, ".merge-", ".bin");
        try {
            writeCatalog(staged, merged, cancelled);
            // Verify that the combined catalog fits the same deserialization limits used at startup.
            readBackupState(staged, cancelled);
            LibraryBackup.checkCancelled(cancelled);
            Files.move(staged, stateFile, ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(staged);
            } catch (IOException | RuntimeException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    private static IOException pendingMerge() {
        return new IOException("Перед объединением завершите или отмените запланированное восстановление.");
    }

    void stageRestore(PersistentState restored, boolean replace, RestoreStatus expected, BooleanSupplier cancelled)
            throws IOException {
        synchronized (restoreLock) {
            if (restoreStatus != expected) {
                throw new IOException("План восстановления изменился. Начните операцию заново.");
            }
            boolean pending = pendingRestoreAttributes() != null;
            if (replace && !pending) throw new IOException("Нет запланированного восстановления для замены.");
            if (!replace && pending) throw new IOException("Восстановление уже запланировано. Перезапустите LuminaRead.");
            restored.settingsEmbeddedAuthoritative = true;
            restored.progressGeneration = UUID.randomUUID().toString();
            Path staged = Files.createTempFile(dataDir, ".restore-", ".bin");
            try {
                writeCatalog(staged, restored, cancelled);
                LibraryBackup.checkCancelled(cancelled);
                Files.move(staged, pendingRestore, ATOMIC_MOVE, REPLACE_EXISTING);
            } catch (IOException | RuntimeException ex) {
                try {
                    Files.deleteIfExists(staged);
                } catch (IOException | RuntimeException cleanup) {
                    ex.addSuppressed(cleanup);
                }
                throw ex;
            }
            restoreStatus = new RestoreStatus(true, "");
        }
    }

    Path profileDirectory() {
        return dataDir;
    }

    public PdfOcrCache pdfOcrCache() {
        return pdfOcrCache;
    }

    public boolean hasRestoreFailure() {
        return !restoreStatus().failure().isEmpty();
    }

    public RestoreStatus restoreStatus() {
        return restoreStatus;
    }

    public void retryRestore(BooleanSupplier cancelled) throws IOException {
        synchronized (restoreLock) {
            LibraryBackup.checkCancelled(cancelled);
            if (pendingRestoreAttributes() == null) {
                restoreStatus = new RestoreStatus(false, "");
                throw new IOException("Нет запланированного восстановления.");
            }
            try {
                readPendingRestore(cancelled);
                saveBeforeRestore(cancelled);
                restoreStatus = new RestoreStatus(true, "");
            } catch (InterruptedIOException ex) {
                throw ex;
            } catch (IOException ex) {
                recordRestoreFailure(ex);
                throw ex;
            }
        }
    }

    public void cancelRestore() throws IOException {
        synchronized (restoreLock) {
            Files.deleteIfExists(pendingRestore);
            restoreStatus = new RestoreStatus(false, "");
        }
    }

    private PersistentState applyPendingRestore() {
        try {
            if (pendingRestoreAttributes() == null) return null;
            var restored = readPendingRestore(() -> false);
            saveBeforeRestore(() -> false);
            try {
                Files.move(pendingRestore, stateFile, ATOMIC_MOVE, REPLACE_EXISTING);
            } catch (IOException ex) {
                throw restoreError("Не удалось применить запланированную копию библиотеки.", ex);
            }
            return restored;
        } catch (IOException ex) {
            recordRestoreFailure(ex instanceof FileSystemException
                    ? restoreError("Не удалось открыть запланированную копию библиотеки.", ex) : ex);
            return null;
        }
    }

    private BasicFileAttributes pendingRestoreAttributes() throws IOException {
        try {
            return Files.readAttributes(pendingRestore, BasicFileAttributes.class, NOFOLLOW_LINKS);
        } catch (NoSuchFileException ex) {
            return null;
        }
    }

    private PersistentState readPendingRestore(BooleanSupplier cancelled) throws IOException {
        try {
            var attributes = pendingRestoreAttributes();
            if (attributes == null || !attributes.isRegularFile()) {
                throw new IOException("Запланированная копия недоступна.");
            }
            var restored = readBackupState(pendingRestore, cancelled);
            LibraryBackup.validate(restored);
            if (!ProgressStore.validId(restored.progressGeneration)) {
                throw new IOException("Не найден новый каталог прогресса.");
            }
            LibraryBackup.checkCancelled(cancelled);
            return restored;
        } catch (InterruptedIOException ex) {
            throw ex;
        } catch (IOException ex) {
            throw restoreError("Не удалось проверить запланированную копию библиотеки.", ex);
        }
    }

    private void saveBeforeRestore(BooleanSupplier cancelled) throws IOException {
        if (Files.notExists(stateFile)) return;
        Path previous = dataDir.resolve("library-before-restore.bin");
        try {
            if (Files.isDirectory(previous, NOFOLLOW_LINKS)) {
                throw new IOException("На месте файла отката находится папка.");
            }
            AtomicFile.write(previous, stateLimit, output -> {
                Files.copy(stateFile, cancellableOutput(output, cancelled));
                LibraryBackup.checkCancelled(cancelled);
            });
        } catch (InterruptedIOException ex) {
            throw ex;
        } catch (IOException ex) {
            throw restoreError("Не удалось сохранить текущую библиотеку для отката.", ex);
        }
    }

    private static IOException restoreError(String message, IOException cause) {
        String detail;
        if (cause instanceof AccessDeniedException) detail = "Доступ к файлу запрещён.";
        else if (cause instanceof NoSuchFileException) detail = "Файл недоступен.";
        else if (cause instanceof DirectoryNotEmptyException) detail = "Папка назначения не пуста.";
        else if (cause instanceof AtomicMoveNotSupportedException) {
            detail = "Файловая система не поддерживает атомарную замену.";
        } else if (cause instanceof FileSystemException fileError) detail = fileError.getReason();
        else detail = cause.getLocalizedMessage();
        if (detail != null) {
            detail = detail.replaceAll("[\\p{Cntrl}\\p{Cf}\\p{Zl}\\p{Zp}]", " ").strip();
            int length = detail.codePointCount(0, detail.length());
            if (length > 160) detail = detail.substring(0, detail.offsetByCodePoints(0, 160)) + "…";
            if (!detail.isEmpty()) message += " " + detail;
        }
        return new IOException(message, cause);
    }

    private void recordRestoreFailure(IOException ex) {
        String failure = ex.getLocalizedMessage();
        if (failure == null || failure.isBlank()) failure = "Не удалось подготовить восстановление библиотеки.";
        restoreStatus = new RestoreStatus(true, failure);
        java.util.logging.Logger.getLogger(LibraryStorageService.class.getName())
                .log(java.util.logging.Level.WARNING, "Не удалось подготовить восстановление библиотеки.", ex);
    }

    private void writeState(Path target, PersistentState catalog) throws IOException {
        writeCatalog(target, catalog, () -> false);
    }

    void writeCatalog(Path target, PersistentState catalog, BooleanSupplier cancelled) throws IOException {
        AtomicFile.write(target, stateLimit, output -> {
            var stream = new ObjectOutputStream(new BufferedOutputStream(cancellableOutput(output, cancelled), 32768));
            stream.writeObject(catalog);
            stream.flush();
            LibraryBackup.checkCancelled(cancelled);
        });
    }

    private static OutputStream cancellableOutput(OutputStream output, BooleanSupplier cancelled) {
        return new FilterOutputStream(output) {
            @Override public void write(byte[] data, int offset, int length) throws IOException {
                LibraryBackup.checkCancelled(cancelled);
                out.write(data, offset, length);
            }
        };
    }

    private void loadLegacySettings(Path settingsFile) {
        if (!settingsJsonRepository.load(state.settings.getDisplayConfig(), state.settings.getOpdsConfig(), settingsFile)) {
            throw new IllegalStateException("Не удалось прочитать настройки: " + settingsFile
                    + ". Файл сохранён без изменений.");
        }
    }

    private void restoreProgress() {
        bookIds.clear();
        checkpoints.clear();
        for (Book book : state.books) {
            bookIds.add(book.getId());
            progress.restore(book);
            checkpoints.put(book.getId(), ProgressStore.Position.from(book));
        }
    }

    public void saveProgress(Book book) {
        var position = ProgressStore.Position.from(book);
        synchronized (progress) {
            if (!bookIds.contains(book.getId())) return;
            try {
                position.validate();
                checkpoints.put(book.getId(), position);
            } catch (IOException ignored) {
                // ProgressStore reports the failed checkpoint. Keep the last valid catalog position.
            }
            progress.save(book.getId(), position);
        }
    }

    public void markOpened(Book book) {
        synchronized (progress) {
            String id = book.getId();
            if (!bookIds.contains(id)) return;
            long opened = System.currentTimeMillis();
            book.setLastOpenedTimestamp(opened);
            var previous = checkpoints.get(id);
            var position = previous == null ? ProgressStore.Position.from(book) : previous.withOpened(opened);
            checkpoints.put(id, position);
            progress.save(id, position);
        }
    }

    public boolean hasProgressError() {
        return progress.hasError();
    }

    public void flushProgress() throws InterruptedException {
        progress.flush();
    }

    public synchronized void saveState() {
        boolean previous = state.settingsEmbeddedAuthoritative;
        boolean saved = false;
        ReaderSettings settings = new ReaderSettings(state.settings);
        state.settingsEmbeddedAuthoritative = true;
        try {
            writeState(stateFile, copyCatalog(settings));
            saved = true;
        } catch (IOException ex) {
            throw new UncheckedIOException("Не удалось сохранить библиотеку: " + stateFile, ex);
        } finally {
            if (!saved) state.settingsEmbeddedAuthoritative = previous;
        }
        // The library is committed. The JSON copy serves export and legacy readers.
        try {
            settingsJsonRepository.save(settings.getDisplayConfig(), settings.getOpdsConfig(),
                    dataDir.resolve("settings.json"));
        } catch (UncheckedIOException | SecurityException ex) {
            java.util.logging.Logger.getLogger(LibraryStorageService.class.getName())
                    .log(java.util.logging.Level.WARNING, "Библиотека сохранена; не удалось обновить копию настроек", ex);
        }
    }

    private <T> void changeList(List<T> list, Runnable change) {
        List<T> before = new ArrayList<>(list);
        change.run();
        try {
            saveState();
            publishShelf();
        } catch (UncheckedIOException | SecurityException ex) {
            list.clear();
            list.addAll(before);
            throw ex;
        }
    }

    public Path getBooksDir() {
        return booksDir;
    }

    public ReaderSettings getSettings() {
        return state.settings;
    }

    public List<Book> getAllBooks() {
        return new ArrayList<>(shelf.books());
    }

    public Book findBook(String id) {
        return id == null ? null : shelf.books().stream().filter(book -> id.equals(book.getId()))
                .findFirst().orElse(null);
    }

    public List<Book> getFilteredBooks(String shelfFilter, String searchQuery, String sortMode) {
        return getFilteredBooks(shelfFilter, searchQuery, sortMode, null);
    }

    public List<Book> getFilteredBooks(String shelfFilter, String searchQuery, String sortMode, String collectionId) {
        Shelf snapshot = shelf;
        Set<String> members = snapshot.members(collectionId);
        String q = searchQuery != null ? searchQuery.trim().toLowerCase(Locale.ROOT) : "";
        List<Book> filtered = snapshot.books().stream()
                .filter(book -> members == null || members.contains(book.getId()))
                .filter(b -> {
                    if ("READING".equals(shelfFilter)) {
                        return b.getProgressPercent() > 0.1 && !b.isFinished();
                    } else if ("FAVORITES".equals(shelfFilter)) {
                        return b.isFavorite();
                    } else if ("FINISHED".equals(shelfFilter)) {
                        return b.isFinished() || b.getProgressPercent() >= 99.0;
                    }
                    return true;
                })
                .filter(b -> {
                    if (q.isEmpty()) return true;
                    return b.getTitle().toLowerCase(Locale.ROOT).contains(q)
                            || b.getAuthor().toLowerCase(Locale.ROOT).contains(q)
                            || b.getFormat().toLowerCase(Locale.ROOT).contains(q)
                            || b.getSeries().toLowerCase(Locale.ROOT).contains(q);
                })
                .collect(Collectors.toList());

        if ("TITLE".equals(sortMode)) {
            filtered.sort(Comparator.comparing(Book::getTitle, String.CASE_INSENSITIVE_ORDER));
        } else if ("AUTHOR".equals(sortMode)) {
            filtered.sort(Comparator.comparing(Book::getAuthor, String.CASE_INSENSITIVE_ORDER));
        } else if ("PROGRESS".equals(sortMode)) {
            filtered.sort(Comparator.comparingDouble(Book::getProgressPercent).reversed());
        } else {
            filtered.sort((a, b) -> {
                long tA = Math.max(a.getLastOpenedTimestamp(), a.getAddedTimestamp());
                long tB = Math.max(b.getLastOpenedTimestamp(), b.getAddedTimestamp());
                return Long.compare(tB, tA);
            });
        }
        return filtered;
    }

    public List<BookCollection> getCollections() {
        return shelf.collections();
    }

    public synchronized BookCollection createCollection(String name) {
        return createCollection(name, List.of());
    }

    public synchronized BookCollection createCollectionForBook(String name, String bookId) {
        if (!bookIds.contains(bookId)) throw new IllegalArgumentException("Книга больше недоступна.");
        return createCollection(name, List.of(bookId));
    }

    private BookCollection createCollection(String name, List<String> members) {
        var collection = new BookCollection(UUID.randomUUID().toString(), name, members);
        requireUniqueName(collection);
        changeList(state.collections, () -> state.collections.add(collection));
        return collection;
    }

    public synchronized void renameCollection(String id, String name) {
        var old = state.collections.stream().filter(collection -> collection.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Коллекция больше недоступна."));
        var renamed = new BookCollection(id, name, old.bookIds());
        requireUniqueName(renamed);
        if (!renamed.equals(old)) {
            int index = state.collections.indexOf(old);
            changeList(state.collections, () -> state.collections.set(index, renamed));
        }
    }

    private void requireUniqueName(BookCollection collection) {
        if (state.collections.stream().anyMatch(other -> !other.id().equals(collection.id())
                && other.name().equalsIgnoreCase(collection.name()))) {
            throw new IllegalArgumentException("Коллекция с таким названием уже есть.");
        }
    }

    public synchronized void removeCollection(String id) {
        changeList(state.collections, () -> state.collections.removeIf(collection -> collection.id().equals(id)));
    }

    public synchronized void setBookCollections(String bookId, Set<String> selected) {
        if (!bookIds.contains(bookId)) throw new IllegalArgumentException("Книга больше недоступна.");
        var available = state.collections.stream().map(BookCollection::id).collect(Collectors.toSet());
        if (!available.containsAll(selected)) throw new IllegalArgumentException("Одна из коллекций больше недоступна.");
        var updated = collectionMembership(bookId, selected);
        if (!state.collections.equals(updated)) changeList(state.collections, () -> {
            state.collections.clear();
            state.collections.addAll(updated);
        });
    }

    private List<BookCollection> collectionMembership(String bookId, Set<String> selected) {
        return state.collections.stream().map(collection -> {
            boolean included = selected.contains(collection.id());
            if (included == collection.bookIds().contains(bookId)) return collection;
            var members = new ArrayList<>(collection.bookIds());
            if (included) members.add(bookId);
            else members.remove(bookId);
            return new BookCollection(collection.id(), collection.name(), members);
        }).toList();
    }

    static void verifyCollections(PersistentState catalog, Set<String> bookIds) throws IOException {
        // Older catalogs deserialize the added collections field as null.
        if (catalog.collections == null) return;
        var ids = new HashSet<String>();
        var names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (BookCollection collection : catalog.collections) {
            if (!ProgressStore.validId(collection.id()) || !ids.add(collection.id())
                    || !names.add(collection.name())
                    || !bookIds.containsAll(collection.bookIds())
                    || new HashSet<>(collection.bookIds()).size() != collection.bookIds().size()) {
                throw new IOException("Некорректные коллекции библиотеки.");
            }
        }
    }

    public Book importBookFile(File sourceFile, boolean copyToLibraryFolder) throws Exception {
        if (sourceFile == null || !sourceFile.isFile() || !sourceFile.canRead()) {
            throw new IllegalArgumentException("Файл не найден: " + sourceFile);
        }
        if (sourceFile.length() == 0) throw new IllegalArgumentException("Файл пустой: " + sourceFile.getName());

        Path source = sourceFile.toPath().toAbsolutePath().normalize();
        // The app owns one profile lock. Serialize imports without holding the shelf/state monitor during I/O.
        synchronized (copies) {
            if (!copyToLibraryFolder || source.startsWith(booksDir)) return indexFile(source.toFile());
            var copy = copies.publish(source);
            try {
                return indexFile(copy.path().toFile());
            } catch (Exception ex) {
                if (copy.created()) {
                    try {
                        Files.deleteIfExists(copy.path());
                    } catch (IOException cleanup) {
                        ex.addSuppressed(cleanup);
                    }
                }
                throw ex;
            }
        }
    }

    private Book indexFile(File targetFile) throws Exception {
        ParsedBook document = ParsedBook.read(BookFile.read(targetFile.toPath()));
        String absPath = targetFile.getAbsolutePath();
        BookContent parsed = document.content();
        String format = document.format();
        String fingerprint = parsed.getChapters().isEmpty() ? null : BookFingerprint.read(document.file().path());
        synchronized (this) {
            document.checkSource();
            for (Book existing : state.books) {
                if (existing.getFilePath().equals(absPath)) {
                    ensureNonEmptyChapters(existing, targetFile, parsed);
                    updateMetadata(existing, format, parsed, true, fingerprint);
                    cacheBook(existing, document);
                    return existing;
                }
            }

            Book book = new Book(parsed.getTitle(), parsed.getAuthor(), absPath, format);
            ensureNonEmptyChapters(book, targetFile, parsed);
            Metadata.from(parsed, format).apply(book);
            book.setCoverImage(parsed.getCoverImage());
            book.setContentFingerprint(fingerprint);

            changeList(state.books, () -> state.books.add(0, book));
            bookIds.add(book.getId());
            cacheBook(book, document);
            return book;
        }
    }

    /** Reconnects the existing library entry to a moved copy of the same edition. */
    public void relocateBook(Book book, Path replacement) throws Exception {
        relocateBook(book, replacement, false);
    }

    public void relocateBook(Book book, Path replacement, boolean legacyConfirmed) throws Exception {
        String previousPath = book.getFilePath();
        String format = book.getFormat();
        String previousFingerprint = book.getContentFingerprint();
        if (previousFingerprint == null && !legacyConfirmed) {
            throw new IOException("Подтвердите, что выбранная книга соответствует записи старой библиотеки.");
        }
        Path previous = Path.of(previousPath);
        requireMissingFile(previous);
        Path target = replacement.toRealPath();
        BookFile file = BookFile.read(target);
        if (file.size() == 0) throw new IOException("Выбранный файл пуст.");

        ParsedBook parsed = ParsedBook.read(file, format);
        if (!format.equalsIgnoreCase(parsed.format())) {
            throw new IOException("Ожидался файл в формате " + format + ", выбран " + parsed.format() + ".");
        }
        if (parsed.content().getChapters().isEmpty()) {
            throw new IOException("В выбранном файле не удалось прочитать содержимое книги.");
        }
        String fingerprint = BookFingerprint.read(target);
        if (previousFingerprint != null && !previousFingerprint.equals(fingerprint)) {
            throw new IOException("Содержимое выбранного файла отличается. Выберите исходный файл книги.");
        }

        synchronized (this) {
            if (!state.books.contains(book) || !previousPath.equals(book.getFilePath())
                    || !format.equals(book.getFormat())
                    || !java.util.Objects.equals(previousFingerprint, book.getContentFingerprint())) {
                throw new IOException("Запись книги изменилась. Откройте её снова.");
            }
            requireMissingFile(previous);
            for (Book other : state.books) {
                if (other != book && sameFile(Path.of(other.getFilePath()), target)) {
                    throw new IOException("Этот путь уже используется другой книгой в библиотеке.");
                }
            }
            parsed.checkSource();
            book.setFilePath(target.toString());
            book.setContentFingerprint(fingerprint);
            try {
                saveState();
            } catch (UncheckedIOException | SecurityException ex) {
                book.setFilePath(previousPath);
                book.setContentFingerprint(previousFingerprint);
                throw ex;
            }
            cacheBook(book, parsed);
        }
    }

    private static boolean sameFile(Path existing, Path target) {
        if (existing.toAbsolutePath().normalize().equals(target)) return true;
        try {
            return Files.isSameFile(existing, target);
        } catch (IOException ex) {
            // Entries with unavailable files remain in the library and may be recovered later.
            return false;
        }
    }

    private static void requireMissingFile(Path path) throws IOException {
        try {
            Files.readAttributes(path, BasicFileAttributes.class);
        } catch (NoSuchFileException expected) {
            return;
        }
        throw new IOException("Исходный путь снова доступен. Откройте книгу с полки.");
    }

    public BookContent loadBookContent(Book book) throws Exception {
        String path = book.getFilePath();
        BookFile file;
        try {
            file = BookFile.read(Path.of(path));
        } catch (NoSuchFileException ex) {
            throw new BookFileMissingException(Path.of(path), ex);
        }
        ParsedBook cached = parsedBookCache.get(book.getId());
        if (cached != null && cached.file().equals(file)
                && (book.getTotalWords() > 0 || cached.content().getPdfPageCount() > 0)) return cached.content();

        ParsedBook parsed = ParsedBook.read(file, book.getFormat());
        ensureNonEmptyChapters(book, file.path().toFile(), parsed.content());

        synchronized (this) {
            parsed.checkSource();
            if (!path.equals(book.getFilePath())) throw new IOException("Путь книги изменился. Откройте её снова.");
            if (bookIds.contains(book.getId())) {
                updateMetadata(book, parsed.format(), parsed.content(), false);
                cacheBook(book, parsed);
            }
        }
        return parsed.content();
    }

    private void updateMetadata(Book book, String format, BookContent parsed, boolean replaceCover) {
        updateMetadata(book, format, parsed, replaceCover, book.getContentFingerprint());
    }

    private void updateMetadata(Book book, String format, BookContent parsed, boolean replaceCover, String fingerprint) {
        Metadata old = Metadata.from(book);
        Metadata next = Metadata.from(parsed, format);
        byte[] oldCover = book.getCoverImage();
        byte[] cover = replaceCover || oldCover == null ? parsed.getCoverImage() : oldCover;
        String oldFingerprint = book.getContentFingerprint();
        if (old.equals(next) && java.util.Arrays.equals(cover, oldCover)
                && java.util.Objects.equals(fingerprint, oldFingerprint)) return;
        next.apply(book);
        book.setCoverImage(cover);
        book.setContentFingerprint(fingerprint);
        try {
            saveState();
        } catch (UncheckedIOException | SecurityException ex) {
            old.apply(book);
            book.setCoverImage(oldCover);
            book.setContentFingerprint(oldFingerprint);
            throw ex;
        }
    }

    private record Metadata(String title, String author, String series, String language, String description,
                            String format, int words) {
        static Metadata from(Book book) {
            return new Metadata(book.getTitle(), book.getAuthor(), book.getSeries(), book.getLanguage(),
                    book.getDescription(), book.getFormat(), book.getTotalWords());
        }

        static Metadata from(BookContent content, String format) {
            return new Metadata(text(content.getTitle(), "Без названия"), text(content.getAuthor(), "Неизвестный автор"),
                    text(content.getSeries(), ""), content.getLanguage() == null ? "ru" : content.getLanguage().trim(),
                    text(content.getDescription(), ""), format, content.getTotalWords());
        }

        private static String text(String text, String fallback) {
            return text == null || text.isBlank() ? fallback : text.trim();
        }

        void apply(Book book) {
            book.setTitle(title);
            book.setAuthor(author);
            book.setSeries(series);
            book.setLanguage(language);
            book.setDescription(description);
            book.setFormat(format);
            book.setTotalWords(words);
        }
    }

    private void ensureNonEmptyChapters(Book book, File file, BookContent parsed) {
        if (!parsed.getChapters().isEmpty()) {
            return;
        }
        long len = file != null && file.exists() ? file.length() : 0L;
        String title = (book != null && book.getTitle() != null) ? book.getTitle() : "Книга";
        String infoHtml = "<h2>" + HtmlSanitizer.escapeHtml(title) + "</h2>\n"
                + "<p>К сожалению, внутри скачанного файла (<code>"
                + (file != null ? HtmlSanitizer.escapeHtml(file.getName()) : "") + "</code>, размер: " + len + " байт) не обнаружено открытого текстового слоя или глав.</p>\n"
                + "<p><b>Почему это могло произойти:</b></p>\n"
                + "<p>1) В каталоге Open Library / Internet Archive эта современная книга защищена авторским правом (режим <i>Borrow / Controlled Digital Lending</i>) и недоступна для свободного скачивания без аккаунта;</p>\n"
                + "<p>2) Или онлайн-зеркало вернуло пустой ответ вместо архива EPUB/FB2.</p>\n"
                + "<p><b>Что делать:</b> попробуйте выбрать другой источник в разделе <b>«Скачать книги»</b> (например, <i>Flibusta OPDS</i> или <i>Project Gutenberg</i>), скачать другой формат (PDF / FB2 / TXT) или открыть локальный файл книги с диска.</p>";
        String plain = "Внутри скачанного файла не обнаружено открытого текстового слоя. Попробуйте скачать другое издание или формат.";
        parsed.addChapter(new Chapter(0, "Информация о файле", infoHtml, plain));
    }

    public synchronized void removeBook(Book book, boolean deleteFileFromDisk) {
        if (book == null) return;
        Book stored = state.books.stream().filter(b -> b.getId().equals(book.getId())).findFirst().orElse(null);
        if (stored == null) return;
        var bookmarks = new ArrayList<>(state.bookmarks);
        var highlights = new ArrayList<>(state.highlights);
        var collections = state.collections;
        state.collections = new ArrayList<>(collectionMembership(stored.getId(), Set.of()));
        state.bookmarks.removeIf(bm -> bm.getBookId().equals(book.getId()));
        state.highlights.removeIf(hl -> hl.getBookId().equals(book.getId()));
        try {
            changeList(state.books, () -> state.books.remove(stored));
        } catch (UncheckedIOException | SecurityException ex) {
            state.bookmarks = bookmarks;
            state.highlights = highlights;
            state.collections = collections;
            throw ex;
        }
        synchronized (progress) {
            bookIds.remove(book.getId());
            checkpoints.remove(book.getId());
            progress.remove(book.getId());
        }
        parsedBookCache.remove(book.getId());
        if (deleteFileFromDisk) {
            try {
                Files.deleteIfExists(Path.of(stored.getFilePath()));
            } catch (IOException ex) {
                throw new UncheckedIOException("Книга удалена из библиотеки, но файл не удалось удалить: " + stored.getFilePath(), ex);
            }
        }
    }

    public synchronized void addBookmark(Bookmark bookmark) {
        if (bookmark != null) {
            requireBook(bookmark.getBookId());
            changeList(state.bookmarks, () -> state.bookmarks.add(0, bookmark));
        }
    }

    public synchronized void migrateBookmark(String id, int offset) {
        for (Bookmark bookmark : state.bookmarks) {
            if (!bookmark.getId().equals(id) || bookmark.getTextOffset() >= 0) continue;
            bookmark.setTextOffset(offset);
            try {
                saveState();
            } catch (UncheckedIOException | SecurityException ex) {
                bookmark.setTextOffset(-1);
                throw ex;
            }
            return;
        }
    }

    public synchronized void toggleFavorite(String bookId) {
        for (Book book : state.books) {
            if (!book.getId().equals(bookId)) continue;
            boolean previous = book.isFavorite();
            book.setFavorite(!previous);
            try {
                saveState();
            } catch (UncheckedIOException | SecurityException ex) {
                book.setFavorite(previous);
                throw ex;
            }
            return;
        }
    }

    public synchronized void removeBookmark(String bookmarkId) {
        changeList(state.bookmarks, () -> state.bookmarks.removeIf(b -> b.getId().equals(bookmarkId)));
    }

    public List<Bookmark> getBookmarks(String bookIdFilter) {
        if (bookIdFilter == null || bookIdFilter.isBlank()) {
            return new ArrayList<>(shelf.bookmarks());
        }
        return shelf.bookmarks().stream()
                .filter(b -> bookIdFilter.equals(b.getBookId()))
                .collect(Collectors.toList());
    }

    public synchronized void addHighlight(Highlight highlight) {
        if (highlight != null) {
            requireBook(highlight.getBookId());
            changeList(state.highlights, () -> state.highlights.add(0, highlight));
        }
    }

    private void requireBook(String id) {
        if (id == null || !bookIds.contains(id)) throw new IllegalStateException("Книга удалена из библиотеки.");
    }

    public synchronized void removeHighlight(String highlightId) {
        changeList(state.highlights, () -> state.highlights.removeIf(h -> h.getId().equals(highlightId)));
    }

    public List<Highlight> getHighlights(String bookIdFilter) {
        if (bookIdFilter == null || bookIdFilter.isBlank()) {
            return new ArrayList<>(shelf.highlights());
        }
        return shelf.highlights().stream()
                .filter(h -> bookIdFilter.equals(h.getBookId()))
                .collect(Collectors.toList());
    }

    public LibraryNotes findNotes(String query, String collectionId) {
        Shelf snapshot = shelf;
        return LibraryNotes.select(snapshot.bookmarks(), snapshot.highlights(), snapshot.members(collectionId), query);
    }

    public void exportNotesAndHighlightsToMarkdown(File targetFile) throws Exception {
        exportNotes(targetFile, findNotes("", null));
    }

    public void exportNotes(File targetFile, LibraryNotes notes) throws IOException {
        byte[] contents = NotesMarkdown.render(notes.highlights(), notes.bookmarks()).getBytes(StandardCharsets.UTF_8);
        AtomicFile.write(targetFile.toPath(), output -> output.write(contents));
    }
}
