package com.luminaread.service.offline;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ChapterStoreTest {
    @TempDir Path home;

    @Test void savesCompleteChaptersAndReopensWithoutTheWriter() throws Exception {
        Path directory = home.resolve("offline");
        var key = new ChapterStore.Key("../../title", "../chapter");
        var secondKey = new ChapterStore.Key("a", "b/c");
        var store = new ChapterStore(directory);

        var entry = store.save(key, "Книга", "Глава 15", Map.of("volume", "2"), part -> {
            part.add(new byte[]{1, 2});
            part.add(new byte[]{3});
        });
        store.save(secondKey, "Альбом", "Глава 1", Map.of(), part -> part.add(new byte[]{4, 5}));
        assertEquals(2, entry.parts());
        assertEquals(3L, entry.bytes());

        var reopened = new ChapterStore(directory);
        assertEquals(List.of(secondKey, key), reopened.list().stream().map(ChapterStore.Entry::key).toList());
        assertEquals(entry, reopened.find(key).orElseThrow());
        assertArrayEquals(new byte[]{1, 2}, reopened.read(key, 0));
        assertArrayEquals(new byte[]{3}, reopened.read(key, 1));
        assertThrows(IOException.class, () -> reopened.read(key, 2));
        assertEquals(entry, reopened.save(key, "Title", "Chapter", Map.of(), output -> fail("Already saved")));

        reopened.remove(key);
        assertTrue(reopened.find(key).isEmpty());
        assertThrows(IOException.class, () -> reopened.read(key, 0));
        assertArrayEquals(new byte[]{4, 5}, reopened.read(secondKey, 0));
        assertFalse(Files.exists(home.resolve("title")));
    }

    @Test void doesNotPublishPartialChapters() throws Exception {
        Path directory = home.resolve("offline");
        var key = new ChapterStore.Key("title", "chapter");
        var store = new ChapterStore(directory);
        assertThrows(IOException.class, () -> store.save(key, "Title", "Chapter", Map.of(), output -> {
            output.add(new byte[]{1});
            assertTrue(store.find(key).isEmpty());
            assertTrue(store.list().isEmpty());
            throw new IOException("second page unavailable");
        }));
        assertThrows(IOException.class, () -> store.save(key, "Title", "Chapter", Map.of(), output -> {}));
        assertThrows(IOException.class, () -> store.save(key, "Title", "Chapter", Map.of(),
                output -> output.add(new byte[20 * 1024 * 1024 + 1])));
        try (var files = Files.list(directory)) {
            assertEquals(0, files.count());
        }
    }

    @Test void interruptedDownloadCanBeRetried() throws Exception {
        var store = new ChapterStore(home.resolve("offline"));
        var key = new ChapterStore.Key("title", "chapter");
        var waiting = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var task = worker.submit(() -> {
                try {
                    assertThrows(InterruptedIOException.class,
                            () -> store.save(key, "Title", "Chapter", Map.of(), output -> {
                                output.add(new byte[]{1});
                                waiting.countDown();
                                try {
                                    new CountDownLatch(1).await();
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                                output.add(new byte[]{2});
                            }));
                } finally {
                    stopped.countDown();
                }
            });
            assertTrue(waiting.await(5, TimeUnit.SECONDS));
            task.cancel(true);
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
            assertTrue(store.list().isEmpty());
            assertEquals(1, store.save(key, "Title", "Chapter", Map.of(), output -> output.add(new byte[]{3})).parts());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test void repairsAnUnreadableManifestOnlyAfterACompleteDownload() throws Exception {
        Path directory = home.resolve("offline");
        var key = new ChapterStore.Key("title", "chapter");
        var store = new ChapterStore(directory);
        store.save(key, "Title", "Chapter", Map.of(), output -> output.add(new byte[]{1, 2}));
        Path manifest;
        try (var files = Files.walk(directory)) {
            manifest = files.filter(path -> path.getFileName().toString().equals("chapter.bin")).findFirst().orElseThrow();
        }
        Files.write(manifest, new byte[]{1});
        assertTrue(store.find(key).isEmpty());
        assertTrue(store.list().isEmpty());
        assertThrows(IOException.class, () -> store.save(key, "Title", "Chapter", Map.of(), output -> {
            output.add(new byte[]{3});
            throw new IOException("connection lost");
        }));
        assertArrayEquals(new byte[]{1}, Files.readAllBytes(manifest));
        var repaired = store.save(key, "Title", "Chapter", Map.of(), output -> output.add(new byte[]{4}));
        assertEquals(List.of(repaired), store.list());
        assertArrayEquals(new byte[]{4}, store.read(key, 0));
        try (var files = Files.list(directory)) {
            assertEquals(1, files.count());
        }
    }

    @Test void rejectsChangedPartsAndDoesNotFollowAFileLink() throws Exception {
        Path directory = home.resolve("offline");
        var key = new ChapterStore.Key("title", "chapter");
        var store = new ChapterStore(directory);
        store.save(key, "Title", "Chapter", Map.of(), output -> output.add(new byte[]{1, 2}));
        Path file;
        try (var files = Files.walk(directory)) {
            file = files.filter(path -> path.getFileName().toString().equals("part-0.bin")).findFirst().orElseThrow();
        }
        Files.write(file, new byte[]{1, 3});
        assertThrows(IOException.class, () -> store.read(key, 0));
        Path outside = Files.write(home.resolve("outside.bin"), new byte[]{1, 2});
        Files.delete(file);
        try {
            Files.createSymbolicLink(file, outside);
            assertThrows(IOException.class, () -> store.read(key, 0));
        } catch (IOException | UnsupportedOperationException ex) {
            // Creating links can require additional privileges on Windows.
        }
        store.remove(key);
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(outside));
    }
}
