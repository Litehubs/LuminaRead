package com.luminaread.service;

import com.luminaread.util.BoundedInput;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

interface SystemSessionVault {
    boolean available();
    String read() throws IOException;
    void write(String value) throws IOException;
    void remove() throws IOException;

    static SystemSessionVault forPlatform(String slot) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.startsWith("mac")) return new MacKeychain(slot);
        if (os.startsWith("windows")) {
            String root = System.getenv("SystemRoot");
            if (root != null && !root.isBlank()) {
                return new WindowsVault(Path.of(root, "System32", "WindowsPowerShell", "v1.0", "powershell.exe"), slot);
            }
        }
        if (os.startsWith("linux")) return new LinuxVault(slot);
        return unavailable();
    }

    static SystemSessionVault unavailable() {
        return new SystemSessionVault() {
            @Override public boolean available() { return false; }
            @Override public String read() { return null; }
            @Override public void write(String value) throws IOException {
                throw new IOException("Системное хранилище учётных данных недоступно");
            }
            @Override public void remove() {}
        };
    }
}

final class MacKeychain implements SystemSessionVault {
    private static final String PROGRAM = "/usr/bin/security";
    private static final String SERVICE = "org.litehubs.luminaread.yandex";
    private static final int NOT_FOUND = 44;
    private final String slot;

    MacKeychain(String slot) {
        this.slot = slot;
    }

    @Override public boolean available() {
        return Files.isExecutable(Path.of(PROGRAM));
    }

    @Override public String read() throws IOException {
        var result = VaultCommand.run(List.of(PROGRAM, "find-generic-password", "-s", SERVICE, "-a", slot, "-w"), "");
        if (result.exitCode() == NOT_FOUND) return null;
        result.check();
        return result.output().strip();
    }

    @Override public void write(String value) throws IOException {
        // Interactive mode reads one command from the pipe. All its variable fields are Base64url.
        String input = "add-generic-password -U -s " + SERVICE + " -a " + slot + " -w " + value + "\n";
        var result = VaultCommand.run(List.of(PROGRAM, "-q", "-i"), input);
        result.check();
        // Interactive security can return success even if its command failed.
        if (!value.equals(read())) throw new IOException("Keychain did not confirm the credential write");
    }

    @Override public void remove() throws IOException {
        var result = VaultCommand.run(List.of(PROGRAM, "delete-generic-password", "-s", SERVICE, "-a", slot), "");
        if (result.exitCode() != NOT_FOUND) result.check();
    }
}

final class LinuxVault implements SystemSessionVault {
    private static final String TOOL = "/usr/bin/secret-tool";
    private static final String APP = "org.litehubs.luminaread.yandex";
    private final String slot;

    LinuxVault(String slot) {
        this.slot = slot;
    }

    @Override public boolean available() {
        return Files.isExecutable(Path.of(TOOL));
    }

    @Override public String read() throws IOException {
        var result = VaultCommand.run(List.of(TOOL, "lookup", "application", APP, "profile", slot), "");
        if (missing(result)) return null;
        result.check();
        return result.output().strip();
    }

    @Override public void write(String value) throws IOException {
        VaultCommand.run(List.of(TOOL, "store", "--label=LuminaRead — Yandex ID",
                "application", APP, "profile", slot), value).check();
    }

    @Override public void remove() throws IOException {
        var result = VaultCommand.run(List.of(TOOL, "clear", "application", APP, "profile", slot), "");
        if (!missing(result)) result.check();
    }

    private static boolean missing(VaultCommand.Result result) {
        return result.exitCode() == 1 && !result.hasDiagnostics() && result.output().isEmpty();
    }
}

final class WindowsVault implements SystemSessionVault {
    private static final int NOT_FOUND = 3;
    private final Path program;
    private final String slot;

    WindowsVault(Path program, String slot) {
        this.program = program;
        this.slot = slot;
    }

    @Override public boolean available() {
        return Files.isRegularFile(program);
    }

    @Override public String read() throws IOException {
        var result = run("Read", "");
        if (result.exitCode() == NOT_FOUND) return null;
        result.check();
        return result.output().strip();
    }

    @Override public void write(String value) throws IOException {
        run("Write", value).check();
    }

    @Override public void remove() throws IOException {
        var result = run("Delete", "");
        if (result.exitCode() != NOT_FOUND) result.check();
    }

    private VaultCommand.Result run(String operation, String input) throws IOException {
        String script;
        try (var resource = WindowsVault.class.getResourceAsStream("/windows-credential.ps1")) {
            if (resource == null) throw new IOException("Компонент системного хранилища отсутствует");
            script = new String(BoundedInput.read(resource, 8192), StandardCharsets.UTF_8);
        }
        String command = script.replace("@OPERATION@", operation).replace("@SLOT@", slot);
        String encoded = Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_16LE));
        return VaultCommand.run(List.of(program.toString(), "-NoLogo", "-NoProfile", "-NonInteractive",
                "-EncodedCommand", encoded), input);
    }
}

/** A bounded subprocess exchange. Credentials are sent only through a pipe and never logged. */
final class VaultCommand {
    private static final int MAX_OUTPUT = 4096;
    private static final long TIMEOUT_SECONDS = 15;

    private VaultCommand() {}

    record Result(int exitCode, String output, boolean hasDiagnostics) {
        void check() throws IOException {
            if (exitCode != 0) throw new IOException("Системное хранилище отклонило операцию (код " + exitCode + ")");
        }

        @Override public String toString() {
            return "Result[exitCode=" + exitCode + "]";
        }
    }

    static Result run(List<String> command, String input) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Работа с хранилищем прервана");
        Process process = new ProcessBuilder(command).start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        FutureTask<Boolean> errors = start(() -> {
            try (var diagnostics = process.getErrorStream()) {
                return BoundedInput.read(diagnostics, MAX_OUTPUT).length > 0;
            }
        });
        FutureTask<String> exchange = start(() -> {
            try (var out = process.getOutputStream()) {
                out.write(input.getBytes(StandardCharsets.US_ASCII));
            }
            try (var response = process.getInputStream()) {
                return new String(BoundedInput.read(response, MAX_OUTPUT), StandardCharsets.US_ASCII);
            }
        });
        try {
            String output = exchange.get(remaining(deadline), TimeUnit.NANOSECONDS);
            boolean diagnostics = errors.get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (!process.waitFor(remaining(deadline), TimeUnit.NANOSECONDS)) throw new TimeoutException();
            return new Result(process.exitValue(), output, diagnostics);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            var error = new InterruptedIOException("Работа с хранилищем прервана");
            error.initCause(ex);
            throw error;
        } catch (TimeoutException ex) {
            throw new IOException("Системное хранилище не ответило вовремя", ex);
        } catch (ExecutionException ex) {
            throw new IOException("Не удалось обменяться данными с системным хранилищем", ex.getCause());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            exchange.cancel(true);
            errors.cancel(true);
        }
    }

    private static long remaining(long deadline) {
        return Math.max(0, deadline - System.nanoTime());
    }

    private static <T> FutureTask<T> start(java.util.concurrent.Callable<T> task) {
        var result = new FutureTask<>(task);
        Thread thread = new Thread(result, "LuminaRead-CredentialIO");
        thread.setDaemon(true);
        thread.start();
        return result;
    }
}
