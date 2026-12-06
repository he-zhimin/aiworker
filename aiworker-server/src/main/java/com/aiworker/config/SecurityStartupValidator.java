package com.aiworker.config;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Startup security validator — warns about insecure default configurations.
 *
 * @author aiworker Team
 */
@Slf4j
@Component
@Order(1)
public class SecurityStartupValidator implements ApplicationRunner {

    @Value("${aiworker.jwt.secret:}")
    private String jwtSecret;

    @Value("${spring.h2.console.enabled:false}")
    private boolean h2ConsoleEnabled;

    @Value("${aiworker.cors.allowed-origins:*}")
    private String corsOrigins;

    @PostConstruct
    void requireJwtSecret() {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException(
                    "aiworker.jwt.secret must be provided via JWT_SECRET; no default is compiled into the application");
        }
    }

    @Override
    public void run(ApplicationArguments args) {
        boolean hasWarnings = false;

        if (h2ConsoleEnabled) {
            log.warn("[Security] H2 Console is enabled at /h2-console. Set H2_CONSOLE_ENABLED=false in production.");
            hasWarnings = true;
        }

        if ("*".equals(corsOrigins.trim())) {
            log.warn("[Security] CORS allows all origins. Set aiworker_CORS_ALLOWED_ORIGINS in production.");
            hasWarnings = true;
        }

        if (!hasWarnings) {
            log.info("[Security] Startup security check passed.");
        }
    }
}
