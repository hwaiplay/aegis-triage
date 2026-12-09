package io.aegistriage.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.aegistriage.triage.AnalysisFixtureCleanup;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class RetentionCleanupIntegrationTests {

    private static final String PRIVATE_FIXTURE = "SYNTHETIC_PRIVATE_DIAGNOSTIC_MUST_NOT_APPEAR";
    private Instant now;
    private Timestamp created;
    private JdbcTemplate jdbc;
    private String url;
    private long sourceId;
    private final List<Long> ownedBudgetIds = new ArrayList<>();

    @BeforeEach
    void setUp() {

        url = required("AEGIS_TEST_DB_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/aegis_triage_test_[a-z0-9]+\\?.*")) {
            throw new IllegalArgumentException("명시적 loopback 격리 테스트 DB만 허용합니다.");
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url,
                required("AEGIS_TEST_MIGRATION_USERNAME"), required("AEGIS_TEST_MIGRATION_PASSWORD"));
        jdbc = new JdbcTemplate(dataSource);
        now = jdbc.queryForObject("SELECT UTC_TIMESTAMP(6)", Timestamp.class).toInstant();
        created = Timestamp.from(now.minus(40, ChronoUnit.DAYS));
        jdbc.update("""
                INSERT INTO TM_TRIAGE_SOURCE (PROJECT_CD, SOURCE_CD, SERVICE_NM, ENVIRONMENT_CD,
                    API_KEY_HASH_CN, API_KEY_VERSION_CNT, USE_YN, VERSION_CNT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES ('SADARI', ?, 'synthetic-retention', 'prod', ?, 1, 'Y', 0, ?, ?)
                """, "RA" + UUID.randomUUID().toString().substring(0, 14), hash(), created, created);
        sourceId = jdbc.queryForObject("SELECT TRIAGE_SOURCE_SN FROM TM_TRIAGE_SOURCE WHERE API_KEY_HASH_CN=?",
                Long.class, lastHash);
    }

    private String lastHash;

    @AfterEach
    void cleanUp() {

        if (jdbc == null || sourceId == 0) {
            return;
        }
        AnalysisFixtureCleanup.forSource(jdbc, sourceId);
        jdbc.update("DELETE history FROM TH_TRIAGE_EVENT_STATE history JOIN CT_TRIAGE_EVENT event "
                + "ON event.TRIAGE_EVENT_SN=history.TRIAGE_EVENT_SN WHERE event.TRIAGE_SOURCE_SN=?", sourceId);
        jdbc.update("UPDATE TB_TRIAGE_FINGERPRINT SET TRIAGE_EVENT_SN=NULL WHERE TRIAGE_SOURCE_SN=?", sourceId);
        jdbc.update("DELETE FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN=?", sourceId);
        jdbc.update("DELETE FROM TB_TRIAGE_FINGERPRINT WHERE TRIAGE_SOURCE_SN=?", sourceId);
        jdbc.update("DELETE FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN=?", sourceId);
        for (long budgetId : ownedBudgetIds) {
            assertThat(jdbc.update("DELETE FROM TB_TRIAGE_AI_BUDGET "
                    + "WHERE TRIAGE_AI_BUDGET_SN=? AND PERIOD_CD IN ('DAY', 'MONTH')", budgetId)).isEqualTo(1);
        }
    }

    @Test
    void restrictedCleanupPreviewsThenDeletesWholeGroupAndKeepsGuardsAndControls() throws SQLException {

        Unit unit = group(now.minusSeconds(1));
        execution(unit, "SUCCEEDED");
        List<String> before = snapshot();
        assertThat(run(unit, false).status()).isEqualTo("PREVIEW");
        assertThat(snapshot()).isEqualTo(before);
        List<String> preserved = preserved();
        assertThat(run(unit, true).status()).isEqualTo("DELETED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN=?",
                Long.class, unit.eventId())).isZero();
        assertThat(preserved()).isEqualTo(preserved);
        assertThat(run(unit, true).status()).isEqualTo("NOOP");
    }

    @Test
    void deletesExpiredLegacyButNeverUsesCooldownAsContentExpiry() throws SQLException {

        Unit legacy = legacy(now.minusSeconds(1));
        assertThat(run(legacy, true).status()).isEqualTo("DELETED");
        Unit future = group(now.plusSeconds(60));
        assertThat(run(future, true).reason()).isEqualTo("NOT_EXPIRED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN=?",
                Long.class, future.eventId())).isEqualTo(1);
    }

    @Test
    void skipsMissingGuardAndChildRetentionAheadWithoutWrites() throws SQLException {

        Unit missing = group(now.minusSeconds(1));
        jdbc.update("DELETE FROM TB_TRIAGE_REPLAY_GUARD WHERE ORIGINAL_EVENT_SN=?", missing.eventId());
        assertSkippedUnchanged(missing, "REPLAY_GUARD_MISSING_OR_MISMATCHED");
        Unit later = group(now.minusSeconds(1));
        long job = job(later, "COMPLETED");
        jdbc.update("UPDATE CT_TRIAGE_ANALYSIS_JOB SET RETAIN_UNTIL_DT=? WHERE TRIAGE_ANALYSIS_JOB_SN=?",
                Timestamp.from(now.plusSeconds(60)), job);
        assertSkippedUnchanged(later, "CHILD_RETENTION_AHEAD");
    }

    @Test
    void skipsAllInflightAndUnknownStatesAndPreservesFinancialReservations() throws SQLException {

        for (String state : List.of("WAITING", "RUNNING")) {
            Unit unit = group(now.minusSeconds(1));
            job(unit, state);
            assertSkippedUnchanged(unit, "ANALYSIS_WAITING_OR_RUNNING");
        }
        for (String state : List.of("RESERVED", "UNKNOWN")) {
            Unit unit = group(now.minusSeconds(1));
            attempt(job(unit, "COMPLETED"), state);
            assertSkippedUnchanged(unit, "ATTEMPT_RESERVED_OR_UNKNOWN");
        }
        for (String state : List.of("PENDING", "RUNNING", "UNKNOWN")) {
            Unit unit = group(now.minusSeconds(1));
            notification(unit, state);
            assertSkippedUnchanged(unit, "NOTIFICATION_PENDING_RUNNING_OR_UNKNOWN");
        }
        for (String state : List.of("WAITING", "RUNNING", "UNKNOWN")) {
            Unit unit = group(now.minusSeconds(1));
            execution(unit, state);
            assertSkippedUnchanged(unit, "EXECUTION_WAITING_RUNNING_OR_UNKNOWN");
        }
    }

    @Test
    void gateReferenceIsPreservedEvenWhenLeaseExpired() throws SQLException {

        Unit unit = group(now.minusSeconds(1));
        long execution = execution(unit, "SUCCEEDED");
        jdbc.update("UPDATE TB_TRIAGE_EXECUTION_GATE SET ACTIVE_EXECUTION_SN=?, LEASE_UNTIL_DT=? "
                + "WHERE TRIAGE_EXECUTION_GATE_SN=1", execution, created);
        assertSkippedUnchanged(unit, "ACTIVE_GATE_REFERENCE");
    }

    @Test
    void representativeAnomaliesAreNeverRepairedByDeletion() throws SQLException {

        Unit unit = group(now.minusSeconds(1));
        jdbc.update("UPDATE TB_TRIAGE_FINGERPRINT SET TRIAGE_EVENT_SN=NULL WHERE TRIAGE_FINGERPRINT_SN=?",
                unit.groupId());
        assertSkippedUnchanged(unit, "MISSING_OR_MISMATCHED_REPRESENTATIVE");
        Unit legacy = legacy(now.minusSeconds(1));
        jdbc.update("UPDATE TB_TRIAGE_FINGERPRINT SET TRIAGE_EVENT_SN=? WHERE TRIAGE_FINGERPRINT_SN=?",
                legacy.eventId(), unit.groupId());
        assertSkippedUnchanged(legacy, "EXTERNAL_REPRESENTATIVE_REFERENCE");
    }

    @Test
    void boundsEventsAndTotalRowsBeforeAnyMutation() throws SQLException {

        Unit unit = group(now.minusSeconds(1));
        for (int index = 0; index < 100; index++) {
            event(unit.groupId(), unit.retainUntil());
        }
        assertSkippedUnchanged(unit, "BUNDLE_TOO_LARGE");
        Unit history = group(now.minusSeconds(1));
        String versions = java.util.stream.IntStream.range(1, 5001).mapToObj(Integer::toString)
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        jdbc.update("INSERT INTO TH_TRIAGE_EVENT_STATE (TRIAGE_EVENT_SN, EVENT_VERSION_CNT, STATUS_CD, "
                + "PREVIOUS_STATUS_CD, REASON_CD, ACTOR_TYPE_CD, ACTOR_ID, FRST_REGIST_DT) "
                + "SELECT ?, value, 'DUPLICATED', 'RECEIVED', 'TEST', "
                + "'SYSTEM', 'synthetic', ? FROM JSON_TABLE(?, '$[*]' COLUMNS(value INT PATH '$')) values_table",
                history.eventId(), created, versions);
        assertSkippedUnchanged(history, "BUNDLE_TOO_LARGE");
    }

    @Test
    void realForeignKeyFailureRollsBackDeletedChildrenUnlinkedRepresentativeAndVersions() throws SQLException {

        Unit unit = group(now.minusSeconds(1));
        notification(unit, "FAILED");
        String hold = "fixture_cleanup_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("CREATE TABLE " + hold + " (EVENT_SN BIGINT PRIMARY KEY, FOREIGN KEY(EVENT_SN) "
                + "REFERENCES CT_TRIAGE_EVENT(TRIAGE_EVENT_SN)) ENGINE=InnoDB");
        try {
            jdbc.update("INSERT INTO " + hold + " VALUES (?)", unit.eventId());
            List<String> before = snapshot();
            assertThat(run(unit, true).status()).isEqualTo("ROLLED_BACK");
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            jdbc.execute("DROP TABLE " + hold);
        }
    }

    @Test
    void ambiguousCommitRequiresRecheckAndNeverClaimsRollback() throws SQLException {

        Unit unit = group(now.minusSeconds(1));
        try (Connection actual = restricted()) {
            Connection uncertain = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                        try {
                            Object value = method.invoke(actual, arguments);
                            if (method.getName().equals("commit")) {
                                throw new SQLException("synthetic transport loss", "08007");
                            }
                            return value;
                        } catch (InvocationTargetException exception) {
                            throw exception.getCause();
                        }
                    });
            assertThat(RetentionCleanup.execute(uncertain, command(unit, true)).status())
                    .isEqualTo("RECHECK_REQUIRED");
        }
        assertThat(run(unit, true).status()).isEqualTo("NOOP");
    }

    @Test
    void lockedSourceWaitsThenSkipsWithoutAutomaticRetry() throws Exception {

        Unit unit = group(now.minusSeconds(1));
        List<String> before = snapshot();
        try (Connection blocker = admin(); var executor = Executors.newSingleThreadExecutor()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.prepareStatement(
                    "SELECT TRIAGE_SOURCE_SN FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN=? FOR UPDATE")) {
                statement.setLong(1, sourceId);
                statement.executeQuery().close();
            }
            var result = executor.submit(() -> run(unit, true));
            assertThat(result.get(8, TimeUnit.SECONDS).status()).isEqualTo("SKIPPED");
            blocker.rollback();
            assertThat(snapshot()).isEqualTo(before);
        }
    }

    @Test
    void restrictedAccountCannotDeleteGuardsMastersGatesOrFinancialLedgers() throws SQLException {

        try (Connection connection = restricted(); var statement = connection.createStatement()) {
            for (String table : List.of("TB_TRIAGE_REPLAY_GUARD", "TM_TRIAGE_SOURCE", "TM_TRIAGE_ACTION_TARGET",
                    "TB_TRIAGE_AI_BUDGET", "TB_TRIAGE_NOTIFICATION_GATE", "TB_TRIAGE_EXECUTION_GATE")) {
                assertThatThrownBy(() -> statement.executeUpdate("DELETE FROM " + table + " WHERE 1=0"))
                        .isInstanceOf(SQLException.class).satisfies(error ->
                                assertThat(((SQLException) error).getErrorCode()).isEqualTo(1142));
            }
            assertThatThrownBy(() -> statement.executeUpdate(
                    "UPDATE TB_TRIAGE_AI_BUDGET SET LIMIT_AMT=LIMIT_AMT WHERE 1=0"))
                    .isInstanceOf(SQLException.class);
        }
    }

    @Test
    void scanIsBoundedReadOnlyAndCursorMovesPastBlockedRows() throws SQLException {

        for (int index = 0; index < 12; index++) {
            job(group(now.minusSeconds(1)), "WAITING");
        }
        List<String> before = snapshot();
        String first;
        try (Connection connection = restricted()) {
            first = RetentionCleanup.scan(connection, null);
        }
        assertThat(first.lines().filter(line -> line.startsWith("CANDIDATE")).count()).isEqualTo(10);
        String cursor = first.lines().filter(line -> line.startsWith("CURSOR")).findFirst().orElseThrow();
        String[] fields = cursor.split("\t");
        assertThat(fields).hasSize(3);
        try (Connection connection = restricted()) {
            String next = RetentionCleanup.scan(connection,
                    new RetentionCleanup.Command(false, fields[1], Long.parseLong(fields[2])));
            assertThat(next).doesNotContain("CANDIDATE\t" + fields[1] + "\t" + fields[2] + "\n");
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void truststorePasswordIsEnvironmentOnlyAndNeverInSettingsText() {

        String url = "jdbc:mysql://127.0.0.1:3306/aegis_triage_test_example?sslMode=DISABLED";
        var environment = java.util.Map.of("AEGIS_RETENTION_DB_URL", url,
                "AEGIS_RETENTION_DB_USERNAME", "synthetic", "AEGIS_RETENTION_DB_PASSWORD", "db-canary",
                "AEGIS_RETENTION_DB_TRUSTSTORE_PASSWORD", "truststore-canary");
        var settings = RetentionAudit.settings(environment);
        assertThat(RetentionAudit.connectionProperties(settings).getProperty("trustCertificateKeyStorePassword"))
                .isEqualTo("truststore-canary");
        assertThat(settings.toString()).doesNotContain("canary");
        assertThat(settings.url()).doesNotContain("canary");
        assertThatIllegalArgumentException().isThrownBy(() -> RetentionAudit.settings(java.util.Map.of(
                "AEGIS_RETENTION_DB_URL", url + "&trustCertificateKeyStorePassword=truststore-canary",
                "AEGIS_RETENTION_DB_USERNAME", "synthetic", "AEGIS_RETENTION_DB_PASSWORD", "db-canary")));
    }

    @Test
    void strictArgumentsCannotEnableUnboundedOrImplicitDeletion() {

        assertThat(RetentionCleanup.parse(new String[0])).isNull();
        assertThat(RetentionCleanup.parse(new String[] {"--kind", "GROUP", "--id", "1"}).apply()).isFalse();
        for (String[] args : new String[][] {{"--apply"}, {"--apply", "--kind", "GROUP", "--id", "0"},
                {"--kind", "GROUP", "--id", "01"}, {"--kind", "SOURCE", "--id", "1"}}) {
            assertThatIllegalArgumentException().isThrownBy(() -> RetentionCleanup.parse(args));
        }
    }

    private RetentionCleanup.Result run(Unit unit, boolean apply) throws SQLException {

        try (Connection connection = restricted()) {
            return RetentionCleanup.execute(connection, command(unit, apply));
        }
    }

    private RetentionCleanup.Command command(Unit unit, boolean apply) {

        return new RetentionCleanup.Command(apply, unit.groupId() == null ? "LEGACY" : "GROUP",
                unit.groupId() == null ? unit.eventId() : unit.groupId());
    }

    private void assertSkippedUnchanged(Unit unit, String reason) throws SQLException {

        List<String> before = snapshot();
        RetentionCleanup.Result result = run(unit, true);
        assertThat(result.status()).isEqualTo("SKIPPED");
        assertThat(result.reason()).contains(reason);
        assertThat(snapshot()).isEqualTo(before);
    }

    private Connection restricted() throws SQLException {

        return DriverManager.getConnection(url, required("AEGIS_TEST_CLEANUP_DB_USERNAME"),
                required("AEGIS_TEST_CLEANUP_DB_PASSWORD"));
    }

    private Connection admin() throws SQLException {

        return DriverManager.getConnection(url, required("AEGIS_TEST_MIGRATION_USERNAME"),
                required("AEGIS_TEST_MIGRATION_PASSWORD"));
    }

    private List<String> preserved() {

        return snapshot().stream().filter(row -> List.of("TM_TRIAGE_SOURCE", "TM_TRIAGE_ACTION_TARGET",
                "TB_TRIAGE_AI_BUDGET", "TB_TRIAGE_NOTIFICATION_GATE", "TB_TRIAGE_EXECUTION_GATE",
                "TB_TRIAGE_REPLAY_GUARD", "flyway_schema_history").stream()
                .anyMatch(table -> row.startsWith(table + ":"))).toList();
    }

    private Unit group(Instant retainUntil) {

        long group = emptyGroup(retainUntil);
        long event = event(group, retainUntil);
        jdbc.update("UPDATE TB_TRIAGE_FINGERPRINT SET TRIAGE_EVENT_SN=? WHERE TRIAGE_FINGERPRINT_SN=?", event, group);
        return new Unit(group, event, retainUntil);
    }

    private long emptyGroup(Instant retainUntil) {

        jdbc.update("""
                INSERT INTO TB_TRIAGE_FINGERPRINT (TRIAGE_SOURCE_SN, FINGERPRINT_VERSION_CD, FINGERPRINT_CN,
                    COOLDOWN_STARTED_DT, EXPIRES_DT, OCCURRENCE_CNT, RETAIN_UNTIL_DT, VERSION_CNT,
                    FRST_REGIST_DT, LAST_UPDT_DT) VALUES (?, 'fp1', ?, ?, ?, 1, ?, 0, ?, ?)
                """, sourceId, hash(), created, Timestamp.from(created.toInstant().plusSeconds(600)),
                Timestamp.from(retainUntil), created, created);
        return jdbc.queryForObject("SELECT TRIAGE_FINGERPRINT_SN FROM TB_TRIAGE_FINGERPRINT "
                + "WHERE TRIAGE_SOURCE_SN=? AND FINGERPRINT_CN=?", Long.class, sourceId, lastHash);
    }

    private Unit legacy(Instant retainUntil) {

        return new Unit(null, event(null, retainUntil), retainUntil);
    }

    private long event(Long group, Instant retainUntil) {

        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO CT_TRIAGE_EVENT (TRIAGE_SOURCE_SN, SOURCE_EVENT_ID, EVENT_ID_ORIGIN_CD, EVENT_TYPE_CD,
                    PAYLOAD_HASH_CN, PAYLOAD_HASH_VERSION_CD, OCCURRED_DT, SANITIZED_PAYLOAD_CN, TRUNCATED_YN,
                    TRIAGE_FINGERPRINT_SN, STATUS_CD, RETAIN_UNTIL_DT, VERSION_CNT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES (?, ?, 'SOURCE', 'UNHANDLED_EXCEPTION', ?, 'test', ?, ?, 'N', ?, 'RECEIVED', ?, 0, ?, ?)
                """, sourceId, id, hash(), created, "{\"synthetic\":\"" + PRIVATE_FIXTURE + "\"}", group,
                Timestamp.from(retainUntil), created, created);
        long event = jdbc.queryForObject("SELECT TRIAGE_EVENT_SN FROM CT_TRIAGE_EVENT "
                + "WHERE TRIAGE_SOURCE_SN=? AND SOURCE_EVENT_ID=?", Long.class, sourceId, id);
        jdbc.update("""
                INSERT INTO TH_TRIAGE_EVENT_STATE (TRIAGE_EVENT_SN, EVENT_VERSION_CNT, STATUS_CD,
                    REASON_CD, ACTOR_TYPE_CD, ACTOR_ID, FRST_REGIST_DT)
                VALUES (?, 0, 'RECEIVED', 'TEST', 'SYSTEM', 'actor-secret', ?)
                """, event, created);
        jdbc.update("INSERT INTO TB_TRIAGE_REPLAY_GUARD (DOMAIN_CD, IDENTITY_HASH_CN, TRIAGE_SOURCE_SN, "
                + "ORIGINAL_EVENT_SN, FRST_REGIST_DT) VALUES ('EVENT', ?, ?, ?, ?)",
                io.aegistriage.triage.TriageReplayGuard.eventHash(sourceId, id), sourceId, event, created);
        return event;
    }

    private long job(Unit unit, String state) {

        boolean running = state.equals("RUNNING");
        jdbc.update("""
                INSERT INTO CT_TRIAGE_ANALYSIS_JOB (TRIAGE_EVENT_SN, STATUS_CD, EXECUTION_REQUEST_ID,
                    CLAIM_EXPIRES_DT, DEADLINE_DT, CONFIG_SNAPSHOT_CN, RETAIN_UNTIL_DT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, unit.eventId(), state, running ? UUID.randomUUID().toString() : null,
                running ? created : null, running ? created : null, running ? "{}" : null,
                Timestamp.from(unit.retainUntil()), created, created);
        return jdbc.queryForObject("SELECT TRIAGE_ANALYSIS_JOB_SN FROM CT_TRIAGE_ANALYSIS_JOB "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, unit.eventId());
    }

    private long analysis(Unit unit) {

        long job = job(unit, "COMPLETED");
        jdbc.update("""
                INSERT INTO CT_TRIAGE_ANALYSIS (TRIAGE_EVENT_SN, TRIAGE_ANALYSIS_JOB_SN, KIND_CD, RESULT_CN,
                    REASON_CD, PROVENANCE_CN, ANALYSIS_VERSION_CNT, RETAIN_UNTIL_DT, FRST_REGIST_DT)
                VALUES (?, ?, 'FALLBACK', ?, 'TEST', '{}', 1, ?, ?)
                """, unit.eventId(), job, "{\"synthetic\":\"" + PRIVATE_FIXTURE + "\"}",
                Timestamp.from(unit.retainUntil()), created);
        return jdbc.queryForObject("SELECT TRIAGE_ANALYSIS_SN FROM CT_TRIAGE_ANALYSIS WHERE TRIAGE_EVENT_SN=?",
                Long.class, unit.eventId());
    }

    private long notification(Unit unit, String state) {

        long analysis = analysis(unit);
        boolean running = state.equals("RUNNING");
        jdbc.update("""
                INSERT INTO CT_TRIAGE_NOTIFICATION (TRIAGE_EVENT_SN, TRIAGE_ANALYSIS_SN, KIND_CD,
                    TARGET_REFERENCE_CN, STATUS_CD, RETAIN_UNTIL_DT, FRST_REGIST_DT, LAST_UPDT_DT,
                    EXECUTION_ID, CLAIM_EXPIRES_DT)
                VALUES (?, ?, 'FALLBACK', 'operator-review', ?, ?, ?, ?, ?, ?)
                """, unit.eventId(), analysis, state, Timestamp.from(unit.retainUntil()), created, created,
                running ? UUID.randomUUID().toString() : null, running ? created : null);
        return jdbc.queryForObject("SELECT TRIAGE_NOTIFICATION_SN FROM CT_TRIAGE_NOTIFICATION "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, unit.eventId());
    }

    private void attempt(long job, String state) {

        List<Long> budgets = new ArrayList<>();
        for (String period : List.of("DAY", "MONTH")) {
            int inserted = jdbc.update("""
                    INSERT IGNORE INTO TB_TRIAGE_AI_BUDGET (SCOPE_CD, PERIOD_CD, PERIOD_STARTED_DT, LIMIT_AMT,
                        FRST_REGIST_DT, LAST_UPDT_DT) VALUES ('AEGIS', ?, '2030-01-01', 10, ?, ?)
                    """, period, created, created);
            long budgetId = jdbc.queryForObject("SELECT TRIAGE_AI_BUDGET_SN FROM TB_TRIAGE_AI_BUDGET "
                    + "WHERE PERIOD_CD=? AND PERIOD_STARTED_DT='2030-01-01'", Long.class, period);
            budgets.add(budgetId);
            if (inserted == 1) {
                ownedBudgetIds.add(budgetId);
            }
        }
        jdbc.update("""
                INSERT INTO CT_TRIAGE_ANALYSIS_ATTEMPT (TRIAGE_ANALYSIS_JOB_SN, ATTEMPT_CNT, STATUS_CD,
                    DAY_BUDGET_SN, MONTH_BUDGET_SN, RESERVATION_AMT, GENERATION_STARTED_YN, CLIENT_REQUEST_ID,
                    RETAIN_UNTIL_DT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES (?, 1, ?, ?, ?, 0.01, 'Y', ?, ?, ?, ?)
                """, job, state, budgets.get(0), budgets.get(1), UUID.randomUUID().toString(),
                Timestamp.from(now), created, created);
    }

    private long execution(Unit unit, String state) {

        long analysis = analysis(unit);
        String hash = hash();
        long version = state.equals("WAITING") ? 1 : 3;
        jdbc.update("""
                INSERT INTO CT_TRIAGE_ACTION (TRIAGE_EVENT_SN, TRIAGE_ANALYSIS_SN, ANALYSIS_VERSION_CNT,
                    ACTION_TYPE_CD, ACTION_SNAPSHOT_CN, ACTION_HASH_CN, EXECUTION_STATUS_CD, VERSION_CNT,
                    RETAIN_UNTIL_DT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES (?, ?, 1, 'CREATE_ISSUE', '{}', ?, ?, ?, ?, ?, ?)
                """, unit.eventId(), analysis, hash, state, version,
                Timestamp.from(unit.retainUntil()), created, created);
        long action = jdbc.queryForObject("SELECT TRIAGE_ACTION_SN FROM CT_TRIAGE_ACTION WHERE TRIAGE_EVENT_SN=?",
                Long.class, unit.eventId());
        jdbc.update("""
                INSERT INTO TH_TRIAGE_ACTION_DECISION (TRIAGE_EVENT_SN, TRIAGE_ANALYSIS_SN, ANALYSIS_VERSION_CNT,
                    TRIAGE_ACTION_SN, ACTOR_ID, DECISION_CD, ACTION_HASH_CN, IDEMPOTENCY_KEY_HASH_CN,
                    REQUEST_HASH_CN, REQUEST_HASH_VERSION_CD, REASON_CN, EVENT_VERSION_CNT, ACTION_VERSION_CNT,
                    EXECUTION_STATUS_CD, RETAIN_UNTIL_DT, FRST_REGIST_DT)
                VALUES (?, ?, 1, ?, ?, 'APPROVED', ?, ?, ?, 'test', 'synthetic', 3, 1, 'WAITING', ?, ?)
                """, unit.eventId(), analysis, action, "test-" + UUID.randomUUID(), hash, hash(), hash(),
                Timestamp.from(unit.retainUntil()), created);
        jdbc.update("INSERT INTO TB_TRIAGE_REPLAY_GUARD (DOMAIN_CD, IDENTITY_HASH_CN, TRIAGE_SOURCE_SN, "
                + "ORIGINAL_EVENT_SN, FRST_REGIST_DT) SELECT 'DECISION', "
                + "SHA2(CONCAT('DECISION|', RTRIM(ACTOR_ID), '|', IDEMPOTENCY_KEY_HASH_CN),256), ?, "
                + "TRIAGE_EVENT_SN, FRST_REGIST_DT FROM TH_TRIAGE_ACTION_DECISION WHERE TRIAGE_EVENT_SN=?",
                sourceId, unit.eventId());
        long decision = jdbc.queryForObject("SELECT TRIAGE_ACTION_DECISION_SN FROM TH_TRIAGE_ACTION_DECISION "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, unit.eventId());
        boolean waiting = state.equals("WAITING");
        jdbc.update("""
                INSERT INTO CT_TRIAGE_ACTION_EXECUTION (TRIAGE_ACTION_SN, TRIAGE_EVENT_SN, TRIAGE_ANALYSIS_SN,
                    ANALYSIS_VERSION_CNT, ACTION_HASH_CN, TRIAGE_ACTION_DECISION_SN, DECISION_CD, STATUS_CD,
                    RUN_ID_CN, LEASE_UNTIL_DT, EXTERNAL_ISSUE_SN, VERSION_CNT, RETAIN_UNTIL_DT,
                    FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES (?, ?, ?, 1, ?, ?, 'APPROVED', ?, ?, ?, ?, ?, ?, ?, ?)
                """, action, unit.eventId(), analysis, hash, decision, state,
                waiting ? null : UUID.randomUUID().toString(), state.equals("RUNNING") ? created : null,
                state.equals("SUCCEEDED") ? 1L : null, waiting ? 0 : state.equals("RUNNING") ? 1 : 2,
                Timestamp.from(unit.retainUntil()), created, created);
        return jdbc.queryForObject("SELECT TRIAGE_ACTION_EXECUTION_SN FROM CT_TRIAGE_ACTION_EXECUTION "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, unit.eventId());
    }

    private List<String> snapshot() {

        String tables = String.join(",", List.of("TM_TRIAGE_SOURCE", "TB_TRIAGE_FINGERPRINT", "CT_TRIAGE_EVENT",
                "TH_TRIAGE_EVENT_STATE", "CT_TRIAGE_ANALYSIS_JOB", "CT_TRIAGE_ANALYSIS_ATTEMPT",
                "CT_TRIAGE_ANALYSIS", "CT_TRIAGE_NOTIFICATION", "CT_TRIAGE_ACTION", "TH_TRIAGE_ACTION_DECISION",
                "CT_TRIAGE_ACTION_EXECUTION", "TB_TRIAGE_AI_BUDGET", "TB_TRIAGE_NOTIFICATION_GATE",
                "TB_TRIAGE_EXECUTION_GATE", "TM_TRIAGE_ACTION_TARGET", "TB_TRIAGE_REPLAY_GUARD",
                "flyway_schema_history"));
        return jdbc.queryForList("CHECKSUM TABLE " + tables).stream().map(row -> {
            String table = String.valueOf(row.get("Table"));
            return table.substring(table.lastIndexOf('.') + 1) + ":" + row.get("Checksum");
        }).toList();
    }

    private String hash() {

        lastHash = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        return lastHash;
    }

    private static String required(String name) {

        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("필수 테스트 설정 누락: " + name);
        }
        return value;
    }

    private record Unit(Long groupId, long eventId, Instant retainUntil) {
    }
}
