package com.luminaread.ui;

import com.luminaread.service.catalog.CatalogPreferences;

import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Coalesces rapid control changes and persists only immutable settings snapshots. */
final class CatalogPreferenceWriter implements AutoCloseable {
    private final CatalogPreferences repository;
    private final Consumer<Throwable> failed;
    private final Timer debounce = new Timer(250, event -> writeLater());
    private final ExecutorService writer = Executors.newSingleThreadExecutor(job -> {
        var thread = new Thread(job, "catalog-preferences");
        thread.setDaemon(true);
        return thread;
    });

    private Map<String, String> latest;
    private Map<String, String> written;
    private boolean writing;
    private boolean closed;

    CatalogPreferenceWriter(CatalogPreferences repository, Consumer<Throwable> failed) {
        this.repository = repository;
        this.failed = failed;
        debounce.setRepeats(false);
    }

    void submit(Map<String, String> preferences) {
        if (closed) return;
        latest = Map.copyOf(preferences);
        debounce.restart();
    }

    CompletableFuture<Void> flush() {
        debounce.stop();
        return latest == null || closed ? CompletableFuture.completedFuture(null) : write(latest);
    }

    private CompletableFuture<Void> write(Map<String, String> snapshot) {
        return CompletableFuture.runAsync(() -> {
            if (!snapshot.equals(written)) {
                repository.save(snapshot);
                written = snapshot;
            }
        }, writer);
    }

    private void writeLater() {
        if (writing || closed) return;
        var snapshot = latest;
        writing = true;
        write(snapshot).whenComplete((unused, failure) -> SwingUtilities.invokeLater(() -> {
            writing = false;
            if (closed) return;
            if (failure != null && snapshot.equals(latest)) failed.accept(failure);
            if (!snapshot.equals(latest) && !debounce.isRunning()) debounce.restart();
        }));
    }

    @Override public void close() {
        if (closed) return;
        flush();
        closed = true;
        writer.shutdown();
    }
}
