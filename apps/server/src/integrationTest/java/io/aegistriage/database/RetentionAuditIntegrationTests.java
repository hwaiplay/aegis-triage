package io.aegistriage.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.aegistriage.triage.AnalysisFixtureCleanup;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class RetentionAuditIntegrationTests {

    private static final Instant NOW = Instant.parse("2030-02-01T00:00:00.123456Z");
    private static final Timestamp CREATED = Timestamp.from(NOW.minus(40, ChronoUnit.DAYS));
    private static final String PRIVATE_FIXTURE = "SYNTHETIC_PRIVATE_DIAGNOSTIC_MUST_NOT_APPEAR";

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
        jdbc.update("""
                INSERT INTO TM_TRIAGE_SOURCE (PROJECT_CD, SOURCE_CD, SERVICE_NM, ENVIRONMENT_CD,
                    API_KEY_HASH_CN, API_KEY_VERSION_CNT, USE_YN, VERSION_CNT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES ('SADARI', ?, 'synthetic-retention', 'prod', ?, 1, 'Y', 0, ?, ?)
                """, "RA" + UUID.randomUUID().toString().substring(0, 14), hash(), CREATED, CREATED);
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
    void usesGroupRetentionAndExactMicrosecondBoundaryInsteadOfCooldown() throws SQLException {

        Unit expired = group(NOW);
        Unit later = group(NOW.plus(1, ChronoUnit.MICROS));
        jdbc.update("UPDATE CT_TRIAGE_EVENT SET RETAIN_UNTIL_DT=? WHERE TRIAGE_EVENT_SN=?",
                Timestamp.from(NOW.minus(2, ChronoUnit.DAYS)), later.eventId());
        Unit legacy = legacy(NOW.minus(1, ChronoUnit.MICROS));
        List<RetentionAudit.Candidate> rows = owned(read(NOW, 100));
        assertThat(rows).extracting(RetentionAudit.Candidate::id).containsExactly(legacy.eventId(), expired.groupId());
        assertThat(rows).allMatch(row -> row.status().equals("REVIEW_CANDIDATE"));
        assertThat(rows).extracting(RetentionAudit.Candidate::kind).containsExactly("LEGACY", "GROUP");
        assertThat(owned(read(NOW.minus(1, ChronoUnit.MICROS), 100)))
                .extracting(RetentionAudit.Candidate::id).containsExactly(legacy.eventId());
    }

    @Test
    void reportsMissingMismatchedEmptyAndExternallyReferencedRepresentatives() throws SQLException {

        Unit missing = group(NOW);
        jdbc.update("UPDATE TB_TRIAGE_FINGERPRINT SET TRIAGE_EVENT_SN=NULL WHERE TRIAGE_FINGERPRINT_SN=?",
                missing.groupId());
        Unit legacy = legacy(NOW);
        Unit mismatched = group(NOW);
        jdbc.update("UPDATE TB_TRIAGE_FINGERPRINT SET TRIAGE_EVENT_SN=? WHERE TRIAGE_FINGERPRINT_SN=?",
                legacy.eventId(), mismatched.groupId());
        long empty = emptyGroup(NOW);
        Map<Long, RetentionAudit.Candidate> rows = byId(read(NOW, 100), "GROUP");
        assertThat(rows.get(missing.groupId()).reasons()).contains("MISSING_OR_MISMATCHED_REPRESENTATIVE");
        assertThat(rows.get(mismatched.groupId()).reasons()).contains("MISSING_OR_MISMATCHED_REPRESENTATIVE");
        assertThat(rows.get(empty).reasons()).contains("EMPTY_GROUP");
        assertThat(byId(read(NOW, 100), "LEGACY").get(legacy.eventId()).reasons())
                .contains("EXTERNAL_REPRESENTATIVE_REFERENCE");
    }

    @Test
    void laterChildRetentionBlocksWholeGroupWithoutChangingRows() throws SQLException {

        Unit unit = group(NOW);
        long job = job(unit, "COMPLETED");
        jdbc.update("UPDATE CT_TRIAGE_ANALYSIS_JOB SET RETAIN_UNTIL_DT=? WHERE TRIAGE_ANALYSIS_JOB_SN=?",
                Timestamp.from(NOW.plusSeconds(1)), job);
        List<String> before = snapshot();
        RetentionAudit.Candidate candidate = byId(read(NOW, 100), "GROUP").get(unit.groupId());
        assertThat(candidate.status()).isEqualTo("BLOCKED");
        assertThat(candidate.reasons()).contains("CHILD_RETENTION_AHEAD");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void waitingAndRunningAnalysisAndReservedOrUnknownAttemptsNeedReview() throws SQLException {

        for (String state : List.of("WAITING", "RUNNING")) {
            Unit unit = group(NOW);
            job(unit, state);
            assertReason(unit, "ANALYSIS_WAITING_OR_RUNNING");
        }
        for (String state : List.of("RESERVED", "UNKNOWN")) {
            Unit unit = group(NOW);
            long job = job(unit, "COMPLETED");
            attempt(job, state);
            assertReason(unit, "ATTEMPT_RESERVED_OR_UNKNOWN");
        }
    }

    @Test
    void pendingRunningUnknownNotificationsAndGateReferencesAreBlocked() throws SQLException {

        for (String state : List.of("PENDING", "RUNNING", "UNKNOWN")) {
            Unit unit = group(NOW);
            long notification = notification(unit, state);
            assertReason(unit, "NOTIFICATION_PENDING_RUNNING_OR_UNKNOWN");
            if (state.equals("UNKNOWN")) {
                jdbc.update("""
                        UPDATE TB_TRIAGE_NOTIFICATION_GATE SET TRIAGE_NOTIFICATION_SN=?, EXECUTION_ID=?,
                            CLAIM_EXPIRES_DT=? WHERE TARGET_REFERENCE_CN='operator-review'
                        """, notification, UUID.randomUUID().toString(), CREATED);
                assertReason(unit, "ACTIVE_GATE_REFERENCE");
            }
        }
    }

    @Test
    void actionExecutionUnknownAndStaleExecutionGateAreBlockedButHistoricalWaitingIsNot() throws SQLException {

        for (String state : List.of("WAITING", "RUNNING", "UNKNOWN", "SUCCEEDED")) {
            Unit unit = group(NOW);
            long execution = execution(unit, state);
            if (state.equals("SUCCEEDED")) {
                assertThat(byId(read(NOW, 100), "GROUP").get(unit.groupId()).status())
                        .isEqualTo("REVIEW_CANDIDATE");
                jdbc.update("UPDATE TB_TRIAGE_EXECUTION_GATE SET ACTIVE_EXECUTION_SN=?, LEASE_UNTIL_DT=? "
                        + "WHERE TRIAGE_EXECUTION_GATE_SN=1", execution, CREATED);
                assertReason(unit, "ACTIVE_GATE_REFERENCE");
            } else {
                assertReason(unit, "ACTION_WAITING_RUNNING_OR_UNKNOWN");
                assertReason(unit, "EXECUTION_WAITING_RUNNING_OR_UNKNOWN");
            }
        }
    }

    @Test
    void globalAnalysisGateBlocksCompletedJobEvenAfterLeaseExpiryAndBudgetIsPreserved() throws SQLException {

        Unit unit = group(NOW);
        long job = job(unit, "COMPLETED");
        jdbc.update("""
                UPDATE TB_TRIAGE_AI_BUDGET SET TRIAGE_ANALYSIS_JOB_SN=?, ACTIVE_EXECUTION_ID=?,
                    CLAIM_EXPIRES_DT=? WHERE PERIOD_CD='GLOBAL'
                """, job, UUID.randomUUID().toString(), CREATED);
        List<String> before = snapshot();
        assertReason(unit, "ACTIVE_GATE_REFERENCE");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void boundedStableReportContainsOnlySafeCountsAndNoDiagnosticData() throws SQLException {

        for (int index = 0; index < 3; index++) {
            Unit unit = group(NOW.minusSeconds(10 - index));
            notification(unit, "PENDING");
        }
        RetentionAudit.Report report = read(NOW, 2);
        assertThat(report.candidates()).hasSize(2);
        assertThat(report.hasMore()).isTrue();
        assertThat(read(NOW, 2)).isEqualTo(report);
        assertThat(report.toTsv()).contains("partialReview=true", "deleteAuthorized=false", "EXCLUDED")
                .doesNotContain(PRIVATE_FIXTURE, "actor-secret", "external-secret", "SANITIZED_PAYLOAD_CN");
        assertThat(report.candidates()).allSatisfy(row -> assertThat(row.counts()).containsExactly(1L, 1L, 1L,
                0L, 1L, 1L, 0L, 0L, 0L));
        assertThat(read(NOW.minus(100, ChronoUnit.DAYS), 100).candidates()).isEmpty();
    }

    @Test
    void explicitReadOnlyRejectsWritesEvenWhenDriverPropagationIsDisabledAndSnapshotIsStable() throws Exception {

        Unit unit = group(NOW);
        try (Connection connection = connection(url + "&readOnlyPropagatesToServer=false")) {
            RetentionAudit.beginSnapshot(connection);
            connection.setReadOnly(false);
            assertThatThrownBy(() -> connection.createStatement().executeUpdate(
                    "UPDATE CT_TRIAGE_EVENT SET VERSION_CNT=VERSION_CNT+1 WHERE TRIAGE_EVENT_SN=" + unit.eventId()))
                    .isInstanceOf(SQLException.class).satisfies(error ->
                            assertThat(((SQLException) error).getErrorCode()).isEqualTo(1792));
            RetentionAudit.Report before = RetentionAudit.readSnapshot(connection, NOW, 100);
            jdbc.update("UPDATE TB_TRIAGE_FINGERPRINT SET RETAIN_UNTIL_DT=? WHERE TRIAGE_FINGERPRINT_SN=?",
                    Timestamp.from(NOW.plusSeconds(1)), unit.groupId());
            assertThat(RetentionAudit.readSnapshot(connection, NOW, 100)).isEqualTo(before);
            connection.rollback();
        }
        assertThat(owned(read(NOW, 100))).isEmpty();
    }

    @Test
    void publicAuditUsesServerUtcAndLeavesEveryTableUnchanged() throws SQLException {

        group(NOW);
        List<String> before = snapshot();
        Instant earliest = jdbc.queryForObject("SELECT UTC_TIMESTAMP(6)", Timestamp.class).toInstant();
        RetentionAudit.Report report;
        try (Connection connection = connection(url)) {
            report = RetentionAudit.audit(connection, 100);
        }
        Instant latest = jdbc.queryForObject("SELECT UTC_TIMESTAMP(6)", Timestamp.class).toInstant();
        assertThat(report.auditedAt()).isBetween(earliest, latest);
        assertThat(owned(report)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void validatesArgumentsAndMissingConfigurationWithoutEchoingValues() {

        assertThat(RetentionAudit.parseLimit(new String[0])).isEqualTo(100);
        assertThat(RetentionAudit.parseLimit(new String[] {"--limit", "1000"})).isEqualTo(1000);
        for (String[] arguments : new String[][] {{"--apply"}, {"--limit", "0"}, {"--limit", "1001"},
                {"--limit", "-1"}, {"--limit", "01"}, {"--limit", "2", "extra"}}) {
            assertThatIllegalArgumentException().isThrownBy(() -> RetentionAudit.parseLimit(arguments));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> RetentionAudit.settings(Map.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> RetentionAudit.settings(Map.of(
                "AEGIS_RETENTION_DB_URL", PRIVATE_FIXTURE))).withMessageNotContaining(PRIVATE_FIXTURE);
        String address = "jdbc:mysql://127.0.0.1:3306/aegis_triage_test_example?sslMode=DISABLED";
        for (String option : List.of("connectTimeout=0", "socketTimeout=0", "autoReconnect=true",
                "%63onnectTimeout=0", "useConfigs=synthetic", "user=synthetic")) {
            assertThatIllegalArgumentException().isThrownBy(() -> RetentionAudit.settings(Map.of(
                    "AEGIS_RETENTION_DB_URL", address + "&" + option,
                    "AEGIS_RETENTION_DB_USERNAME", "synthetic", "AEGIS_RETENTION_DB_PASSWORD", PRIVATE_FIXTURE)));
        }
        assertThat(RetentionAudit.settings(Map.of("AEGIS_RETENTION_DB_URL", address,
                "AEGIS_RETENTION_DB_USERNAME", "synthetic", "AEGIS_RETENTION_DB_PASSWORD", PRIVATE_FIXTURE)))
                .hasToString("RetentionAudit.Settings[redacted]");
        for (String productionPath : List.of("aegis_triage_prod", "aegis_triage_%70rod")) {
            String production = "jdbc:mysql://127.0.0.1:3306/" + productionPath;
            for (String options : List.of("", "?sslMode=DISABLED", "?sslMode=REQUIRED", "?sslMode=VERIFY_CA",
                    "?sslmode=VERIFY_IDENTITY", "?%73slMode=VERIFY_IDENTITY", "?sslMode=verify_identity",
                    "?sslMode=VERIFY%5FIDENTITY", "?sslMode=VERIFY_IDENTITY&useSSL=false",
                    "?sslMode=VERIFY_IDENTITY&requireSSL=true", "?sslMode=VERIFY_IDENTITY&verifyServerCertificate=true",
                    "?sslMode=VERIFY_IDENTITY&%75seSSL=true", "?sslMode=VERIFY_IDENTITY&%73slMode=VERIFY_IDENTITY")) {
                assertThatIllegalArgumentException().isThrownBy(() -> RetentionAudit.settings(Map.of(
                        "AEGIS_RETENTION_DB_URL", production + options,
                        "AEGIS_RETENTION_DB_USERNAME", "synthetic", "AEGIS_RETENTION_DB_PASSWORD", PRIVATE_FIXTURE)));
            }
            assertThat(RetentionAudit.settings(Map.of(
                    "AEGIS_RETENTION_DB_URL", production + "?sslMode=VERIFY_IDENTITY",
                    "AEGIS_RETENTION_DB_USERNAME", "synthetic", "AEGIS_RETENTION_DB_PASSWORD", PRIVATE_FIXTURE)))
                    .hasToString("RetentionAudit.Settings[redacted]");
        }
    }

    private RetentionAudit.Report read(Instant now, int limit) throws SQLException {

        try (Connection connection = connection(url)) {
            RetentionAudit.beginSnapshot(connection);
            try {
                return RetentionAudit.readSnapshot(connection, now, limit);
            } finally {
                connection.rollback();
            }
        }
    }

    private Connection connection(String address) throws SQLException {

        return DriverManager.getConnection(address, required("AEGIS_TEST_MIGRATION_USERNAME"),
                required("AEGIS_TEST_MIGRATION_PASSWORD"));
    }

    private List<RetentionAudit.Candidate> owned(RetentionAudit.Report report) {

        return report.candidates().stream().filter(row -> row.sourceId() == sourceId).toList();
    }

    private Map<Long, RetentionAudit.Candidate> byId(RetentionAudit.Report report, String kind) {

        return owned(report).stream().filter(row -> row.kind().equals(kind))
                .collect(java.util.stream.Collectors.toMap(RetentionAudit.Candidate::id, row -> row));
    }

    private void assertReason(Unit unit, String reason) throws SQLException {

        assertThat(byId(read(NOW, 100), "GROUP").get(unit.groupId()).reasons()).contains(reason);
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
                """, sourceId, hash(), CREATED, Timestamp.from(CREATED.toInstant().plusSeconds(600)),
                Timestamp.from(retainUntil), CREATED, CREATED);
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
                """, sourceId, id, hash(), CREATED, "{\"synthetic\":\"" + PRIVATE_FIXTURE + "\"}", group,
                Timestamp.from(retainUntil), CREATED, CREATED);
        long event = jdbc.queryForObject("SELECT TRIAGE_EVENT_SN FROM CT_TRIAGE_EVENT "
                + "WHERE TRIAGE_SOURCE_SN=? AND SOURCE_EVENT_ID=?", Long.class, sourceId, id);
        jdbc.update("""
                INSERT INTO TH_TRIAGE_EVENT_STATE (TRIAGE_EVENT_SN, EVENT_VERSION_CNT, STATUS_CD,
                    REASON_CD, ACTOR_TYPE_CD, ACTOR_ID, FRST_REGIST_DT)
                VALUES (?, 0, 'RECEIVED', 'TEST', 'SYSTEM', 'actor-secret', ?)
                """, event, CREATED);
        return event;
    }

    private long job(Unit unit, String state) {

        boolean running = state.equals("RUNNING");
        jdbc.update("""
                INSERT INTO CT_TRIAGE_ANALYSIS_JOB (TRIAGE_EVENT_SN, STATUS_CD, EXECUTION_REQUEST_ID,
                    CLAIM_EXPIRES_DT, DEADLINE_DT, CONFIG_SNAPSHOT_CN, RETAIN_UNTIL_DT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, unit.eventId(), state, running ? UUID.randomUUID().toString() : null,
                running ? CREATED : null, running ? CREATED : null, running ? "{}" : null,
                Timestamp.from(unit.retainUntil()), CREATED, CREATED);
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
                Timestamp.from(unit.retainUntil()), CREATED);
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
                """, unit.eventId(), analysis, state, Timestamp.from(unit.retainUntil()), CREATED, CREATED,
                running ? UUID.randomUUID().toString() : null, running ? CREATED : null);
        return jdbc.queryForObject("SELECT TRIAGE_NOTIFICATION_SN FROM CT_TRIAGE_NOTIFICATION "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, unit.eventId());
    }

    private void attempt(long job, String state) {

        List<Long> budgets = new ArrayList<>();
        for (String period : List.of("DAY", "MONTH")) {
            int inserted = jdbc.update("""
                    INSERT IGNORE INTO TB_TRIAGE_AI_BUDGET (SCOPE_CD, PERIOD_CD, PERIOD_STARTED_DT, LIMIT_AMT,
                        FRST_REGIST_DT, LAST_UPDT_DT) VALUES ('AEGIS', ?, '2030-01-01', 10, ?, ?)
                    """, period, CREATED, CREATED);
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
                Timestamp.from(NOW), CREATED, CREATED);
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
                """, unit.eventId(), analysis, hash, state, version, Timestamp.from(unit.retainUntil()), CREATED, CREATED);
        long action = jdbc.queryForObject("SELECT TRIAGE_ACTION_SN FROM CT_TRIAGE_ACTION WHERE TRIAGE_EVENT_SN=?",
                Long.class, unit.eventId());
        jdbc.update("""
                INSERT INTO TH_TRIAGE_ACTION_DECISION (TRIAGE_EVENT_SN, TRIAGE_ANALYSIS_SN, ANALYSIS_VERSION_CNT,
                    TRIAGE_ACTION_SN, ACTOR_ID, DECISION_CD, ACTION_HASH_CN, IDEMPOTENCY_KEY_HASH_CN,
                    REQUEST_HASH_CN, REQUEST_HASH_VERSION_CD, REASON_CN, EVENT_VERSION_CNT, ACTION_VERSION_CNT,
                    EXECUTION_STATUS_CD, RETAIN_UNTIL_DT, FRST_REGIST_DT)
                VALUES (?, ?, 1, ?, ?, 'APPROVED', ?, ?, ?, 'test', 'synthetic', 3, 1, 'WAITING', ?, ?)
                """, unit.eventId(), analysis, action, "test-" + UUID.randomUUID(), hash, hash(), hash(),
                Timestamp.from(unit.retainUntil()), CREATED);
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
                waiting ? null : UUID.randomUUID().toString(), state.equals("RUNNING") ? CREATED : null,
                state.equals("SUCCEEDED") ? 1L : null, waiting ? 0 : state.equals("RUNNING") ? 1 : 2,
                Timestamp.from(unit.retainUntil()), CREATED, CREATED);
        return jdbc.queryForObject("SELECT TRIAGE_ACTION_EXECUTION_SN FROM CT_TRIAGE_ACTION_EXECUTION "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, unit.eventId());
    }

    private List<String> snapshot() {

        List<String> result = new ArrayList<>();
        for (String table : List.of("TM_TRIAGE_SOURCE", "TB_TRIAGE_FINGERPRINT", "CT_TRIAGE_EVENT",
                "TH_TRIAGE_EVENT_STATE", "CT_TRIAGE_ANALYSIS_JOB", "CT_TRIAGE_ANALYSIS_ATTEMPT",
                "CT_TRIAGE_ANALYSIS", "CT_TRIAGE_NOTIFICATION", "CT_TRIAGE_ACTION", "TH_TRIAGE_ACTION_DECISION",
                "CT_TRIAGE_ACTION_EXECUTION", "TB_TRIAGE_AI_BUDGET", "TB_TRIAGE_NOTIFICATION_GATE",
                "TB_TRIAGE_EXECUTION_GATE", "TM_TRIAGE_ACTION_TARGET", "flyway_schema_history")) {
            result.add(table + ":" + jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class) + ":"
                    + jdbc.queryForList("CHECKSUM TABLE " + table).getFirst().get("Checksum"));
        }
        return result;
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
