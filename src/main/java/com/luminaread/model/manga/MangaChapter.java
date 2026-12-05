package com.luminaread.model.manga;

public final class MangaChapter {
    public final String id;
    public final String volume;
    public final String number;
    public final String title;
    public final String language;
    public final String source;
    public final boolean availableOffline;

    public MangaChapter(String id, String number, String title, String language, String source) {
        this(id, "", number, title, language, source);
    }

    public MangaChapter(String id, String volume, String number, String title, String language, String source) {
        this(id, volume, number, title, language, source, true);
    }

    public MangaChapter(String id, String volume, String number, String title, String language, String source,
                        boolean availableOffline) {
        this.id = id;
        this.volume = volume != null ? volume : "";
        this.number = number != null ? number : "";
        this.title = title != null ? title : "";
        this.language = language != null ? language : "ru";
        this.source = source != null ? source : "";
        this.availableOffline = availableOffline;
    }

    @Override
    public String toString() {
        String numStr = (volume.isBlank() ? "" : "Том " + volume + " · ")
                + (number.isEmpty() ? "Глава" : "Глава " + number);
        String tStr = (title != null && !title.isEmpty()) ? " — " + title : "";
        String langBadge = " [" + language.toUpperCase() + "]";
        return numStr + tStr + langBadge;
    }
}
