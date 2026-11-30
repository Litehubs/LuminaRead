package com.luminaread.service;

import com.luminaread.util.BoundedInput;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.util.Properties;
import java.util.logging.Logger;
import java.util.logging.Level;

final class YandexConfig {
    private static final Logger LOG = Logger.getLogger(YandexConfig.class.getName());

    private YandexConfig() {}

    static YandexOAuth load(Path dir) {
        return new YandexOAuth(clientId(dir));
    }

    private static String clientId(Path dir) {
        String id = System.getProperty("yandex.client.id");
        if (id != null && !id.isBlank()) return id.strip();
        id = System.getenv("YANDEX_CLIENT_ID");
        if (id != null && !id.isBlank()) return id.strip();

        Path config = dir.resolve("auth.properties");
        try {
            if (!Files.readAttributes(config, java.nio.file.attribute.BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS).isRegularFile()) {
                throw new IOException("Invalid Yandex settings file");
            }
            try (InputStream input = Files.newInputStream(config, LinkOption.NOFOLLOW_LINKS)) {
                id = readClientId(input);
                if (!id.isBlank()) return id;
            }
        } catch (NoSuchFileException expected) {
            // Fall back to the bundled public client ID.
        } catch (IOException | IllegalArgumentException | SecurityException ex) {
            LOG.log(Level.WARNING, "Не удалось прочитать настройки Яндекс ID.", ex);
        }

        try (InputStream input = YandexConfig.class.getResourceAsStream("/luminaread-yandex.properties")) {
            return input == null ? "" : readClientId(input);
        } catch (IOException | IllegalArgumentException ex) {
            LOG.log(Level.WARNING, "Не удалось прочитать настройки Яндекс ID из приложения.", ex);
            return "";
        }
    }

    private static String readClientId(InputStream input) throws IOException {
        var properties = new Properties();
        String content = new String(BoundedInput.read(input, 16 * 1024), StandardCharsets.UTF_8);
        properties.load(new StringReader(content));
        return properties.getProperty("yandex.client.id", "").strip();
    }
}
