package com.luminaread.service.update;

import com.luminaread.util.Json;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class AppUpdatesTest {
    private static final String VERSION = "2.10.0";
    private static final String PREFIX = "LuminaRead-" + VERSION;
    private static final String ARM_DMG = PREFIX + "-macos-arm64.dmg";
    private static final String INTEL_DMG = PREFIX + "-macos-x64.dmg";
    private static final String EXE = PREFIX + "-windows-x64.exe";
    private static final String DEB = PREFIX + "-linux-amd64.deb";
    private static final String JAR = "LuminaRead.jar";
    private static final String RELEASES = "https://github.com/Litehubs/LuminaRead/releases/";

    @Test void comparesNumericComponentsAndLocalSnapshots() {
        assertTrue(AppUpdates.isNewer("2.10.0", "2.9.9"));
        assertTrue(AppUpdates.isNewer("10.0.0", "9.99.99"));
        assertTrue(AppUpdates.isNewer("2.1.1", "2.1.1-SNAPSHOT"));
        assertFalse(AppUpdates.isNewer("2.1.0", "2.1.1-SNAPSHOT"));
        assertFalse(AppUpdates.isNewer("2.1.1", "2.1.1"));
        assertFalse(AppUpdates.isNewer("2.0.11", "2.1.0"));
        assertFalse(AppUpdates.isNewer("2.2.0-beta", "2.1.0"));
        assertFalse(AppUpdates.isNewer("2.2.0", "unknown"));
    }

    @Test void selectsPublishedPackageForOsArchitectureAndDistribution() throws Exception {
        String metadata = release("", JAR, INTEL_DMG, ARM_DMG, EXE, DEB);
        assertPackage(metadata, "Mac OS X", "aarch64", false, ARM_DMG);
        assertPackage(metadata, "Darwin", "x86_64", false, INTEL_DMG);
        assertPackage(metadata, "Windows 11", "amd64", false, EXE);
        assertPackage(metadata, "Linux", "amd64", true, DEB);
        assertPackage(metadata, "Linux", "x86_64", false, JAR);
        assertPackage(metadata, "Linux", "aarch64", true, JAR);
        assertPackage(metadata, "Windows 11", "aarch64", false, JAR);
        assertPackage(release("", DEB, EXE, JAR), "Mac OS X", "arm64", false, JAR);
    }

    @Test void onlyOpensKnownRoutesForAvailableAssets() throws Exception {
        String metadata = release("", "subdir/" + JAR, EXE + ".cmd", "LuminaRead-2.9.0-windows-x64.exe",
                "../" + EXE, "SHA256SUMS", EXE).replace("\"uploaded\"", "\"starter\"");
        var fallback = AppUpdates.parse(metadata, "Windows 11", "amd64", false);
        assertEquals("", fallback.packageName());
        assertEquals(RELEASES + "tag/v" + VERSION, fallback.download().toString());
        assertPackage(release("", JAR, EXE + ".exe"), "Windows 11", "amd64", false, JAR);
    }

    @Test void requiresValidJsonAndAPublishedStableRelease() {
        String metadata = release("", JAR);
        for (String invalid : new String[] {"{", "[]", metadata.replace("\"draft\":false", "\"draft\":true"),
                metadata.replace("\"prerelease\":false", "\"prerelease\":true"), metadata.replace(VERSION, "2.10"),
                metadata.replace(VERSION, "2.10.0-rc.1"), metadata.replace(VERSION, "2.10.0/../../other")}) {
            assertThrows(IOException.class, () -> AppUpdates.parse(invalid, "Linux", "amd64", true));
        }
    }

    @Test void showsShortPlainTextReleaseNotes() throws Exception {
        String body = "## Изменения\r\n\r\n- **Поиск** находит `PDF`\n* [Описание](https://example.org/details)";
        assertEquals("Изменения\n• Поиск находит PDF\n• Описание", notes(body));
        assertEquals("", notes("   "));
        assertEquals("1\n2\n3\n4\n5\n6…", notes("1\n2\n3\n4\n5\n6\n7"));
        String excerpt = notes("📚".repeat(900));
        assertEquals("📚".repeat(599) + "…", excerpt);
    }

    private static String notes(String body) throws IOException {
        return AppUpdates.parse(release(body), "Linux", "amd64", false).notes();
    }

    private static void assertPackage(String metadata, String os, String arch, boolean debian, String expected)
            throws IOException {
        var release = AppUpdates.parse(metadata, os, arch, debian);
        assertEquals(VERSION, release.version());
        assertEquals(expected, release.packageName());
        assertEquals(RELEASES + "download/v" + VERSION + "/" + expected, release.download().toString());
    }

    private static String release(String notes, String... names) {
        String assets = Arrays.stream(names).map(name -> """
                {"name":%s,"state":"uploaded","browser_download_url":"https://example.org/untrusted"}
                """.formatted(Json.quote(name))).collect(Collectors.joining(","));
        return """
                {"tag_name":"v%s","draft":false,"prerelease":false,"html_url":"https://example.org/untrusted",
                 "body":%s,"assets":[%s]}
                """.formatted(VERSION, Json.quote(notes), assets);
    }
}
