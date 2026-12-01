package com.luminaread.ui;

import com.luminaread.service.catalog.ChapterUpdates;
import com.luminaread.util.Json;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Keeps the existing chapter label and stores the exact release in an optional profile field. */
record ChapterProgress(String label, String chapterId, String volume) {
    private static final String RESUME = "resume:";

    ChapterProgress(String label, String chapterId) {
        this(label, chapterId, "");
    }

    static ChapterProgress read(String titleId, Map<String, String> progress, Map<String, String> preferences) {
        String label = progress.getOrDefault(titleId, "");
        if (label.isBlank()) return null;
        String saved = preferences.get(RESUME + titleId);
        if (saved != null) {
            try {
                if (Json.parse(saved) instanceof Map<?, ?> data && label.equals(data.get("label"))
                        && data.get("id") instanceof String id) {
                    return new ChapterProgress(label, id, data.get("volume") instanceof String volume ? volume : "");
                }
            } catch (IllegalArgumentException ignored) {
                // The chapter label remains usable when optional release metadata is unreadable.
            }
        }
        return new ChapterProgress(label, "", "");
    }

    static void remember(String titleId, String chapterId, String number,
                         Map<String, String> progress, Map<String, String> preferences) {
        remember(titleId, chapterId, "", number, progress, preferences);
    }

    static void remember(String titleId, String chapterId, String volume, String number,
                         Map<String, String> progress, Map<String, String> preferences) {
        String label = "Гл. " + number;
        progress.put(titleId, label);
        preferences.put(RESUME + titleId, Json.writeStringObject(Map.of(
                "label", label, "id", chapterId == null ? "" : chapterId, "volume", volume)));
    }

    ChapterUpdates.Progress updatePosition() {
        String prefix = "Гл. ";
        String number = label.startsWith(prefix) ? label.substring(prefix.length()) : "";
        return new ChapterUpdates.Progress(chapterId, volume, number);
    }

    <T> T find(List<T> chapters, Function<T, String> id, Function<T, String> number) {
        T match = null;
        for (T chapter : chapters) {
            boolean matches = chapterId.isBlank() ? label.equals("Гл. " + number.apply(chapter))
                    : chapterId.equals(id.apply(chapter));
            if (!matches) continue;
            if (match != null) return null;
            match = chapter;
        }
        return match;
    }
}
