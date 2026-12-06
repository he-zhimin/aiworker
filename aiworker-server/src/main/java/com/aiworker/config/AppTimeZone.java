package com.aiworker.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.ZoneId;

/**
 * Server-side display/scheduling timezone, configured via
 * {@code aiworker.timezone} (env {@code AIWORKER_TIMEZONE}).
 *
 * <p>Previously {@code Asia/Shanghai} was duplicated across the cron defaults,
 * the date/time tool and the runtime-context prompt injector. Statically
 * accessible because several of those call sites are static helpers.
 */
@Component
public class AppTimeZone {

    private static volatile String zoneId = "Asia/Shanghai";

    public AppTimeZone(@Value("${aiworker.timezone:Asia/Shanghai}") String zoneId) {
        AppTimeZone.zoneId = zoneId;
    }

    /** Configured IANA zone id, e.g. {@code Asia/Shanghai}. */
    public static String id() {
        return zoneId;
    }

    /** Configured zone. {@link ZoneId#of(String)} caches lookups internally. */
    public static ZoneId zone() {
        return ZoneId.of(zoneId);
    }
}