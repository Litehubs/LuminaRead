package com.luminaread.parser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Runs one bounded PDFBox operation in a JVM outside the desktop process. */
final class PdfWorkerProcess {
    static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    private static final long MAX_SOURCE_BYTES = 512L * 1024 * 1024;
    private static final long MAX_DIAGNOSTIC_BYTES = 1024 * 1024;
    private static final Logger LOG = Logger.getLogger(PdfWorkerProcess.class.getName());

    private PdfWorkerProcess() {}

    static void checkSource(Path source) throws IOException {
        var attrs = Files.readAttributes(source, java.nio.file.attribute.BasicFileAttributes.class);
        if (!attrs.isRegularFile() || attrs.size() == 0 || attrs.size() > MAX_SOURCE_BYTES) {
            throw new IOException("PDF недоступен или превышает допустимый размер");
        }
    }

    static Path readSource() throws IOException {
        // The Java 17 launcher on Windows can convert command-line arguments using the system code page.
        return Path.of(new String(System.in.readAllBytes(), StandardCharsets.UTF_8));
    }

    static void run(Class<?> worker, Path source, Path output, long limit, Duration timeout, String... options)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        checkSource(source);
        var executable = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java");
        var command = new ArrayList<>(List.of(executable.toString(), "-Xmx256m", "-XX:+ExitOnOutOfMemoryError",
                "-Djava.awt.headless=true", "-Dpdfbox.fontcache.skipchecksums=true",
                "-Duser.home=" + System.getProperty("user.home"), "-cp", System.getProperty("java.class.path"),
                worker.getName()));
        command.addAll(List.of(options));
        Path request = null;
        Path diagnostics = null;
        Process process = null;
        try {
            request = Files.createTempFile("luminaread-pdf-source-", ".txt");
            Files.writeString(request, source.toAbsolutePath().toString(), StandardCharsets.UTF_8);
            if (Boolean.getBoolean("luminaread.debugPdf")) {
                diagnostics = Files.createTempFile("luminaread-pdf-error-", ".log");
            }
            process = new ProcessBuilder(command)
                    .redirectInput(request.toFile())
                    .redirectOutput(output.toFile())
                    .redirectError(diagnostics == null ? ProcessBuilder.Redirect.DISCARD
                            : ProcessBuilder.Redirect.to(diagnostics.toFile()))
                    .start();
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                checkOutput(output, limit, diagnostics);
                if (System.nanoTime() >= deadline) throw new IOException("Превышено время обработки PDF");
            }
            checkOutput(output, limit, diagnostics);
            if (process.exitValue() != 0) {
                throw new IOException("Ошибка в процессе обработки PDF (код " + process.exitValue() + ")");
            }
        } catch (IOException ex) {
            if (diagnostics != null) {
                try (var input = Files.newInputStream(diagnostics)) {
                    LOG.warning(new String(input.readNBytes(4096), StandardCharsets.UTF_8));
                } catch (IOException logError) {
                    ex.addSuppressed(logError);
                }
            }
            throw ex;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                try {
                    process.waitFor(2, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            deleteTemporaryFile(diagnostics);
            deleteTemporaryFile(request);
        }
    }

    private static void checkOutput(Path output, long limit, Path diagnostics) throws IOException {
        if (Files.size(output) > limit
                || diagnostics != null && Files.size(diagnostics) > MAX_DIAGNOSTIC_BYTES) {
            throw new IOException("Результат обработки PDF превышает допустимый размер");
        }
    }

    static void deleteTemporaryFile(Path path) {
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            LOG.log(Level.FINE, "Не удалось удалить временный файл PDF", ex);
        }
    }
}
