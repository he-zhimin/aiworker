import org.flywaydb.core.Flyway;

public final class LegacyFlywayMigration {
    private LegacyFlywayMigration() {
    }

    public static void main(String[] args) {
        Flyway flyway = Flyway.configure()
                .dataSource(args[0], "sa", "")
                .locations("filesystem:" + args[1])
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .validateOnMigrate(true)
                .cleanDisabled(true)
                .placeholderReplacement(false)
                .load();
        flyway.repair();
        flyway.migrate();
        flyway.validate();
        System.out.println("LEGACY_MIGRATION_VALIDATED=true");
    }
}
