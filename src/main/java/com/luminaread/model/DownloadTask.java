package com.luminaread.model;

import java.io.File;
import java.net.URI;
import java.util.UUID;

public class DownloadTask {
    public enum Status {
        DOWNLOADING("Скачивание"),
        IMPORTING("Импорт в библиотеку"),
        COMPLETED("Завершено (100%)"),
        FAILED("Ошибка загрузки");

        private final String label;
        Status(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    private final String id;
    private final String title;
    private final String format;
    private final String url;
    private final boolean importRequired;
    private final URI localOrigin;

    private volatile long bytesDownloaded;
    private volatile long totalBytes;
    private volatile int progressPercent;
    private volatile double speedKbps;
    private volatile Status status;
    private volatile String errorMessage;
    private volatile File savedFile;
    private volatile String importedBookId;

    public DownloadTask(String title, String format, String url) {
        this(title, format, url, false);
    }

    public DownloadTask(String title, String format, String url, boolean importRequired) {
        this(title, format, url, importRequired, null);
    }

    public DownloadTask(String title, String format, String url, boolean importRequired, URI localOrigin) {
        this(UUID.randomUUID().toString(), title, format, url, importRequired, localOrigin);
    }

    public static DownloadTask restore(UUID id, String title, String format) {
        return new DownloadTask(id.toString(), title, format, "", true, null);
    }

    private DownloadTask(String id, String title, String format, String url, boolean importRequired, URI localOrigin) {
        this.importRequired = importRequired;
        this.localOrigin = localOrigin;
        this.id = id;
        this.title = (title == null || title.isBlank()) ? "Книга из сети" : title.trim();
        this.format = (format == null || format.isBlank()) ? "АВТО" : format.toUpperCase(java.util.Locale.ROOT);
        this.url = url != null ? url.trim() : "";
        this.status = Status.DOWNLOADING;
        this.progressPercent = 0;
        this.totalBytes = -1L;
    }

    public String getId() { return id; }
    public String getTitle() { return title; }
    public String getFormat() { return format; }
    public String getUrl() { return url; }
    public URI getLocalOrigin() { return localOrigin; }

    public long getBytesDownloaded() { return bytesDownloaded; }
    public void setBytesDownloaded(long bytesDownloaded) { this.bytesDownloaded = bytesDownloaded; }

    public long getTotalBytes() { return totalBytes; }
    public void setTotalBytes(long totalBytes) { this.totalBytes = totalBytes; }

    public int getProgressPercent() { return progressPercent; }
    public void setProgressPercent(int progressPercent) {
        this.progressPercent = Math.max(0, Math.min(100, progressPercent));
    }

    public double getSpeedKbps() { return speedKbps; }
    public void setSpeedKbps(double speedKbps) { this.speedKbps = Math.max(0.0, speedKbps); }

    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }

    public void finishTransfer(File file) {
        setSavedFile(file);
        setProgressPercent(100);
        setStatus(importRequired ? Status.IMPORTING : Status.COMPLETED);
    }

    public boolean isFinished() { return status == Status.COMPLETED || status == Status.FAILED; }

    public File getSavedFile() { return savedFile; }
    public void setSavedFile(File savedFile) { this.savedFile = savedFile; }

    public String getImportedBookId() { return importedBookId; }
    public void setImportedBookId(String bookId) { importedBookId = bookId; }

    public String getFormattedProgressDetails() {
        String downloadedStr = formatBytes(bytesDownloaded);
        String totalStr = totalBytes > 0 ? formatBytes(totalBytes) : "неизвестно";
        if (status == Status.IMPORTING) {
            return "Файл скачан · Импорт в библиотеку";
        } else if (status == Status.COMPLETED) {
            return String.format("100%%  •  Скачано: %s", downloadedStr);
        } else if (status == Status.FAILED) {
            return "Ошибка: " + (errorMessage != null ? errorMessage : "не удалось скачать файл");
        }
        return String.format("%d%%  •  %s из %s  •  %.0f КБ/с",
                progressPercent, downloadedStr, totalStr, speedKbps);
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " Б";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format("%.1f КБ", kb);
        double mb = kb / 1024.0;
        return String.format("%.2f МБ", mb);
    }
}
