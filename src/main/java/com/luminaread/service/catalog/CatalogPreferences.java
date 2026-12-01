package com.luminaread.service.catalog;

import com.luminaread.util.AtomicFile;
import com.luminaread.util.BoundedInput;
import com.luminaread.util.Json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Reading controls are saved independently of the catalog's favorites and history. */
public final class CatalogPreferences {
    private static final Logger LOG = Logger.getLogger(CatalogPreferences.class.getName());
    private static final int LIMIT = 64 * 1024;
    private final Path file;

    public CatalogPreferences(Path catalogState) {
        file = catalogState.resolveSibling(catalogState.getFileName() + ".preferences");
    }

    public void load(Map<String, String> preferences) {
        try {
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return;
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Ожидался файл настроек");
            String json;
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                json = new String(BoundedInput.read(input, LIMIT), StandardCharsets.UTF_8);
            }
            if (!(Json.parse(json) instanceof Map<?, ?> saved)) throw new IOException("Ожидался объект JSON");
            saved.forEach((name, value) -> {
                if (name instanceof String key && value instanceof String text && !key.startsWith("resume:")) {
                    preferences.put(key, text);
                }
            });
        } catch (IOException | IllegalArgumentException | SecurityException ex) {
            LOG.log(Level.WARNING, "Не удалось загрузить настройки чтения", ex);
        }
    }

    public void save(Map<String, String> preferences) {
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            byte[] data = Json.writeStringObject(preferences).getBytes(StandardCharsets.UTF_8);
            AtomicFile.write(file, LIMIT, output -> output.write(data));
        } catch (IOException ex) {
            throw new UncheckedIOException("Не удалось сохранить настройки чтения", ex);
        }
    }
}
