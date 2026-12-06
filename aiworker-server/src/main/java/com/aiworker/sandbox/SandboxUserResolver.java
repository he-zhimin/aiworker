package com.aiworker.sandbox;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;

public final class SandboxUserResolver {
    private static final String FALLBACK = "10001:10001";

    public String resolve(Path workspace, String configuredUser) {
        if (configuredUser != null && !configuredUser.isBlank()
                && !"auto".equalsIgnoreCase(configuredUser.trim())) {
            String user = configuredUser.trim();
            rejectRoot(user);
            return user;
        }
        if (workspace == null) {
            return FALLBACK;
        }
        try {
            Map<String, Object> attrs = Files.readAttributes(
                    workspace, "unix:*", LinkOption.NOFOLLOW_LINKS);
            Object uid = attrs.get("uid");
            Object gid = attrs.get("gid");
            if (uid instanceof Number && gid instanceof Number) {
                String user = uid + ":" + gid;
                if (((Number) uid).longValue() != 0L) {
                    return user;
                }
            }
        } catch (Exception ignored) {
            // Windows and non-POSIX file systems use the image fallback user.
        }
        return FALLBACK;
    }

    private static void rejectRoot(String user) {
        String uid = user.split(":", 2)[0];
        if ("root".equalsIgnoreCase(uid)) {
            throw new IllegalArgumentException("Sandbox user must not be root: " + user);
        }
        try {
            if (new BigInteger(uid).signum() == 0) {
                throw new IllegalArgumentException("Sandbox user must not be root: " + user);
            }
        } catch (NumberFormatException ignored) {
            // Named users are validated by Docker; root is the only unsafe name here.
        }
    }
}
