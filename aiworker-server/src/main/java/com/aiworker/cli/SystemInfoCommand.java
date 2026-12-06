package com.aiworker.cli;

import com.aiworker.system.service.SystemLifecycleService;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * {@code --cli.command=system-info} — print application/runtime versions and a
 * Flyway migration summary without starting the web server's business flows.
 */
@Component
public class SystemInfoCommand implements aiworkerCli.CliCommand {

    private final SystemLifecycleService lifecycle;

    public SystemInfoCommand(SystemLifecycleService lifecycle) {
        this.lifecycle = lifecycle;
    }

    @Override public String name() { return "system-info"; }
    @Override public String description() { return "Print app version, schema version, runner protocols and migration summary"; }

    @Override public String usage() {
        return """
               \s
                 system-info — print version and migration summary (read-only)
               \s
                 Example:
                   java -jar app.jar --cli.command=system-info
               \s""";
    }

    @Override
    public void execute(aiworkerCli.CliContext ctx) {
        SystemLifecycleService.VersionInfo info = lifecycle.version();
        ctx.header("System Info");
        ctx.info("appVersion", info.appVersion());
        ctx.info("schemaVersion", info.schemaVersion());
        ctx.info("javaVersion", info.javaVersion());
        ctx.info("runnerProtocols", info.runnerProtocolVersions());

        List<SystemLifecycleService.MigrationEntry> migrations = lifecycle.migrations();
        ctx.header("Migrations");
        if (migrations.isEmpty()) {
            ctx.info("total", 0);
            ctx.info("note", "Flyway is not configured in this runtime");
        } else {
            long applied = migrations.stream().filter(m -> "SUCCESS".equals(m.state())).count();
            long pending = migrations.stream().filter(m -> "PENDING".equals(m.state())).count();
            long failed = migrations.stream().filter(m -> "FAILED".equals(m.state())).count();
            ctx.info("total", migrations.size());
            ctx.info("applied", applied);
            ctx.info("pending", pending);
            ctx.info("failed", failed);
            SystemLifecycleService.MigrationEntry last = migrations.get(migrations.size() - 1);
            ctx.info("latest", last.version() + " " + last.description() + " [" + last.state() + "]");
        }
        ctx.done("system-info complete");
        ctx.exit(0);
    }
}
