package com.luminaread;

import java.util.Optional;

/** The version of the running JAR, as recorded by Maven during packaging. */
public final class AppVersion {
    private AppVersion() {}

    public static Optional<String> current() {
        return Optional.ofNullable(AppVersion.class.getPackage().getImplementationVersion())
                .filter(version -> version.matches("(?:0|[1-9][0-9]*)(?:\\.(?:0|[1-9][0-9]*)){2}(?:-SNAPSHOT)?"));
    }
}
