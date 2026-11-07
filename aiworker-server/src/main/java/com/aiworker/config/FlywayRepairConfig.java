package com.aiworker.config;

import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Strict migration startup by default; repair is an explicit operator opt-in.
 * <p>
 * Changing the checksum of an already-applied migration must never silently
 * rewrite migration history — that hides drift and makes a genuine mismatch
 * (or a migration that got lost) impossible to notice. So {@code repair()} no
 * longer runs on every startup.
 * <p>
 * When drift is expected and an operator has decided it is safe, enable it for
 * a one-off run with {@code aiworker.flyway.auto-repair=true} (env:
 * {@code AIWORKER_FLYWAY_AUTO_REPAIR=true}), then turn it back off. Otherwise
 * a validation failure blocks startup, which is the intended behaviour.
 *
 * @author aiworker Team
 */
@Slf4j
@Configuration
public class FlywayRepairConfig {

    @Bean
    public FlywayMigrationInitializer flywayInitializer(Flyway flyway,
            @Value("${aiworker.flyway.auto-repair:false}") boolean autoRepair) {
        return new FlywayMigrationInitializer(flyway, f -> {
            if (autoRepair) {
                log.warn("[Flyway] Explicit auto-repair is enabled; applied migration history may be changed");
                f.repair();
            }
            // Validate (validate-on-migrate) before migrating: checksum drift must
            // fail startup rather than be hidden by an automatic repair.
            f.migrate();
        });
    }
}