package com.luminaread.ui;

import com.luminaread.service.catalog.CatalogPreferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

class CatalogPreferenceWriterTest {
    @Test void shutdownFlushesLastSliderValueWithoutRewritingHistory(@TempDir Path home) throws Exception {
        Path catalog = Files.writeString(home.resolve("manga_state.json"), "{\"history\":[\"existing\"]}");
        var repository = new CatalogPreferences(catalog);
        var writer = new CatalogPreferenceWriter(repository, error -> fail(error));
        var flushed = new AtomicReference<CompletableFuture<Void>>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                for (int i = 500; i <= 560; i++) writer.submit(Map.of("zoomWidth", Integer.toString(i)));
                flushed.set(writer.flush());
            });
            flushed.get().get(5, TimeUnit.SECONDS);
            assertEquals("{\"history\":[\"existing\"]}", Files.readString(catalog));
            var reloaded = new HashMap<>(Map.of("zoomWidth", "500", "resume:title", "existing progress"));
            repository.load(reloaded);
            assertEquals(Map.of("zoomWidth", "560", "resume:title", "existing progress"), reloaded);
        } finally {
            SwingUtilities.invokeAndWait(writer::close);
        }
    }
}
