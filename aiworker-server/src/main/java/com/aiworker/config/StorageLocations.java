package com.aiworker.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * Root directory for on-disk server state (avatars, generated files, TTS
 * output, channel staging). Configured via {@code aiworker.storage.root}
 * (env {@code AIWORKER_STORAGE_ROOT}); defaults to the legacy relative
 * {@code data} directory so zero-config deployments keep working.
 */
@Component
public class StorageLocations {

    private static volatile Path dataRoot = Path.of("data");

    public StorageLocations(@Value("${aiworker.storage.root:data}") String root) {
        dataRoot = Path.of(root).toAbsolutePath().normalize();
    }

    public static Path dataRoot() {
        return dataRoot;
    }

    public static Path resolve(String first, String... more) {
        Path p = dataRoot.resolve(first);
        for (String segment : more) {
            p = p.resolve(segment);
        }
        return p.normalize();
    }

    /** Spring {@code ResourceHandler} location for a sub-directory, with trailing slash. */
    public static String resourceLocation(String subdir) {
        String uri = resolve(subdir).toUri().toString();
        return uri.endsWith("/") ? uri : uri + "/";
    }
}