package com.luminaread.service.update;

import com.luminaread.util.HttpText;
import com.luminaread.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Reads the latest published LuminaRead release without modifying the installation or profile. */
public final class AppUpdates {
    private static final String API = "https://api.github.com/repos/Litehubs/LuminaRead/releases/latest";
    private static final String RELEASES = "https://github.com/Litehubs/LuminaRead/releases/";
    private static final String JAR = "LuminaRead.jar";
    private static final String SNAPSHOT = "-SNAPSHOT";
    private static final String COMPONENT = "(0|[1-9][0-9]*)";
    private static final Pattern VERSION = Pattern.compile(COMPONENT + "\\." + COMPONENT + "\\." + COMPONENT);
    private static final HttpText HTTP = new HttpText(HttpClient.Redirect.NEVER, 5000, 12000);
    private static final int MAX_NOTE_LINES = 6;
    private static final int MAX_NOTE_LENGTH = 600;

    public record Release(String version, String notes, String packageName, URI download) {}

    public Release check() throws IOException {
        String metadata = HTTP.get(API, "User-Agent", "LuminaRead");
        String os = System.getProperty("os.name", "");
        boolean debian = os.equalsIgnoreCase("Linux") && Files.isRegularFile(Path.of("/etc/debian_version"));
        return parse(metadata, os, System.getProperty("os.arch", ""), debian);
    }

    static Release parse(String metadata, String os, String arch, boolean debian) throws IOException {
        Object raw;
        try {
            raw = Json.parse(metadata);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Некорректный ответ GitHub.", ex);
        }
        if (!(raw instanceof Map<?, ?> release) || !Boolean.FALSE.equals(release.get("draft"))
                || !Boolean.FALSE.equals(release.get("prerelease"))
                || !(release.get("tag_name") instanceof String tag) || !tag.startsWith("v")
                || tag.length() > 255 || !VERSION.matcher(tag.substring(1)).matches()) {
            throw new IOException("GitHub не вернул стабильную версию LuminaRead.");
        }
        String version = tag.substring(1);
        String preferred = nativePackage(version, os, arch, debian);
        String selected = "";
        if (release.get("assets") instanceof List<?> assets) {
            for (Object asset : assets) {
                if (!(asset instanceof Map<?, ?> fields) || !(fields.get("name") instanceof String name)
                        || !"uploaded".equals(fields.get("state"))) continue;
                if (name.equals(preferred)) {
                    selected = preferred;
                    break;
                }
                if (JAR.equals(name)) selected = JAR;
            }
        }
        URI download = URI.create(RELEASES + (selected.isEmpty() ? "tag/" + tag : "download/" + tag + "/" + selected));
        String notes = release.get("body") instanceof String body ? summarize(body) : "";
        return new Release(version, notes, selected, download);
    }

    public static boolean isNewer(String latest, String current) {
        if (latest == null || current == null) return false;
        boolean snapshot = current.endsWith(SNAPSHOT);
        var available = VERSION.matcher(latest);
        var installed = VERSION.matcher(snapshot ? current.substring(0, current.length() - SNAPSHOT.length()) : current);
        if (!available.matches() || !installed.matches()) return false;
        for (int i = 1; i <= 3; i++) {
            String next = available.group(i);
            String previous = installed.group(i);
            int order = Integer.compare(next.length(), previous.length());
            if (order == 0) order = next.compareTo(previous);
            if (order != 0) return order > 0;
        }
        return snapshot;
    }

    private static String nativePackage(String version, String os, String arch, boolean debian) {
        String prefix = "LuminaRead-" + version;
        String system = os.toLowerCase(Locale.ROOT);
        String machine = arch.toLowerCase(Locale.ROOT);
        boolean x64 = machine.equals("x86_64") || machine.equals("amd64") || machine.equals("x64");
        if (system.startsWith("mac") || system.equals("darwin")) {
            if (x64) return prefix + "-macos-x64.dmg";
            if (machine.equals("aarch64") || machine.equals("arm64")) return prefix + "-macos-arm64.dmg";
        }
        if (system.startsWith("windows") && x64) return prefix + "-windows-x64.exe";
        if (system.equals("linux") && x64 && debian) return prefix + "-linux-amd64.deb";
        return null;
    }

    private static String summarize(String body) {
        // Only a short excerpt is displayed. Bound Markdown cleanup even for unusually long release notes.
        String excerpt = body.substring(0, Math.min(body.length(), 8192));
        List<String> lines = excerpt.lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty())
                .limit(MAX_NOTE_LINES + 1)
                .map(line -> line.replaceFirst("^#{1,6}\\s+", "")
                        .replaceFirst("^[-*+]\\s+", "• ")
                        .replaceAll("\\[([^\\[\\]]{1,160})]\\(https?://[^\\s)]{1,512}\\)", "$1")
                        .replace("**", "").replace("`", "")
                        .replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").strip())
                .toList();
        String text = String.join("\n", lines.subList(0, Math.min(lines.size(), MAX_NOTE_LINES)));
        int length = text.codePointCount(0, text.length());
        if (length <= MAX_NOTE_LENGTH && lines.size() <= MAX_NOTE_LINES && excerpt.length() == body.length()) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, Math.min(length, MAX_NOTE_LENGTH - 1))).stripTrailing() + "…";
    }
}
