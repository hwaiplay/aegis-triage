package io.aegistriage.database;

import org.flywaydb.core.Flyway;

public final class DatabaseMigration {

    private DatabaseMigration() {
    }

    public static void main(String[] args) {

        if (args.length != 1 || !java.util.Set.of("migrate", "validate", "baseline").contains(args[0])) {
            throw new IllegalArgumentException("migrate, validate, baseline 중 하나를 지정해야 합니다.");
        }
        if ("baseline".equals(args[0]) && !"true".equals(System.getenv("AEGIS_BASELINE_V1_CONFIRMED"))) {
            throw new IllegalArgumentException("V1 스키마 대조 후 AEGIS_BASELINE_V1_CONFIRMED=true가 필요합니다.");
        }
        Flyway flyway = Flyway.configure()
                .dataSource(
                        required("AEGIS_MIGRATION_DB_URL"),
                        required("AEGIS_MIGRATION_DB_USERNAME"),
                        required("AEGIS_MIGRATION_DB_PASSWORD"))
                .locations("classpath:db/migration")
                .baselineVersion("1")
                .baselineDescription("Manually verified Task 2a V1")
                .baselineOnMigrate(false)
                .cleanDisabled(true)
                .createSchemas(false)
                .load();
        switch (args[0]) {
            case "migrate" -> flyway.migrate();
            case "validate" -> flyway.validate();
            case "baseline" -> flyway.baseline();
            default -> throw new IllegalArgumentException("지원하지 않는 마이그레이션 작업입니다.");
        }
    }

    private static String required(String name) {

        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("필수 설정 누락: " + name);
        }
        return value;
    }
}
