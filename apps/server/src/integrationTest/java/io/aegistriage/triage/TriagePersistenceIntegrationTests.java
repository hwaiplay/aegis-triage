package io.aegistriage.triage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TimeZone;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {"aegis.ai.enabled=false", "aegis.decision.enabled=false", "aegis.notification.enabled=false", "aegis.approval.enabled=false"},
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("db")
class TriagePersistenceIntegrationTests {

    private static final Instant NOW = Instant.parse("2026-12-06T07:00:00.123456789Z");

    private final List<Long> sourceIds = new ArrayList<>();

    @Autowired
    private TriageSourceRepository sources;

    @Autowired
    private TriageEventRepository events;

    @Autowired
    private TriageEventStateRepository states;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;

    private TransactionTemplate transactions;

    private JdbcTemplate cleanupJdbc;

    private TransactionTemplate cleanupTransactions;

    @DynamicPropertySource
    static void databaseSettings(DynamicPropertyRegistry registry) {

        registry.add("aegis.triage.operator-token-hash", () -> "b".repeat(64));
        registry.add("aegis.triage.active-key-id", () -> "k1");
        registry.add("aegis.triage.payload-keys.k1", () -> "c".repeat(64));
        String url = required("AEGIS_TEST_DB_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/aegis_triage_test(?:_[a-z0-9]+)?\\?.*")) {
            throw new IllegalArgumentException("loopback의 명시적 aegis_triage_test DB만 사용할 수 있습니다.");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> required("AEGIS_TEST_DB_USERNAME"));
        registry.add("spring.datasource.password", () -> required("AEGIS_TEST_DB_PASSWORD"));
    }

    @BeforeEach
    void prepareBoundedFixtureCleanup() throws SQLException {

        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.getCatalog()).startsWith("aegis_triage_test");
            assertThat(connection.getMetaData().getUserName()).startsWith("aegis_test@");
        }
        transactions = new TransactionTemplate(transactionManager);
        DriverManagerDataSource cleanupDataSource = new DriverManagerDataSource(
                required("AEGIS_TEST_DB_URL"),
                required("AEGIS_TEST_MIGRATION_USERNAME"),
                required("AEGIS_TEST_MIGRATION_PASSWORD"));
        cleanupJdbc = new JdbcTemplate(cleanupDataSource);
        cleanupTransactions = new TransactionTemplate(new DataSourceTransactionManager(cleanupDataSource));
    }

    @AfterEach
    void removeOnlyThisTestsSyntheticSources() {

        if (cleanupTransactions == null) {
            return;
        }
        cleanupTransactions.executeWithoutResult(transaction -> {
            for (Long sourceId : sourceIds) {
                AnalysisFixtureCleanup.forSource(cleanupJdbc, sourceId);
                cleanupJdbc.update("""
                        DELETE state
                        FROM TH_TRIAGE_EVENT_STATE state
                        JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN = state.TRIAGE_EVENT_SN
                        WHERE event.TRIAGE_SOURCE_SN = ?
                        """, sourceId);
                cleanupJdbc.update("DELETE FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN = ?", sourceId);
                cleanupJdbc.update("DELETE FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN = ?", sourceId);
            }
        });
    }

    @Test
    void commitsEventAndInitialHistoryThenReadsThemInAnotherTransaction() {

        Long sourceId = createSource();
        Long eventId = transactions.execute(transaction -> {
            TriageEvent event = events.save(newEvent(sourceId, "commit-roundtrip"));
            states.save(TriageEventState.received(event));
            entityManager.flush();
            entityManager.clear();
            return event.getId();
        });

        transactions.executeWithoutResult(transaction -> {
            TriageEvent event = events.findById(eventId).orElseThrow();
            assertThat(event.getSource().getSourceCode()).startsWith("T2A_");
            assertThat(event.getSourceEventId()).isEqualTo("commit-roundtrip");
            assertThat(event.getStatus()).isEqualTo(TriageStatus.RECEIVED);
            assertThat(event.getVersion()).isZero();
            assertThat(event.getSource().isEnabled()).isTrue();
            List<TriageEventState> history = states.findByEvent_IdOrderByEventVersionAsc(eventId);
            assertThat(history).hasSize(1);
            assertThat(history.getFirst().getPreviousStatus()).isNull();
            assertThat(history.getFirst().getStatus()).isEqualTo(TriageStatus.RECEIVED);
            assertThat(history.getFirst().getEventVersion()).isZero();
            assertThat(history.getFirst().getCreatedAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
        });
        assertThat(jdbc.queryForObject(
                "SELECT USE_YN FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN = ?", String.class, sourceId))
                .isEqualTo("Y");
    }

    @Test
    void preservesMaskedKoreanJsonAndUtcMicrosecondsWithANonUtcJvm() {

        assertThat(TimeZone.getDefault().getID()).isEqualTo("Asia/Seoul");
        Long sourceId = createSource();
        Long eventId = transactions.execute(transaction -> {
            TriageEvent event = events.save(newEvent(sourceId, "unicode-time"));
            states.save(TriageEventState.received(event));
            return event.getId();
        });

        transactions.executeWithoutResult(transaction -> {
            TriageEvent event = events.findById(eventId).orElseThrow();
            assertThat(event.getOccurredAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
            assertThat(event.getReceivedAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
            assertThat(event.getRetainUntil())
                    .isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS).plus(30, ChronoUnit.DAYS));
            assertThat(event.getSanitizedPayload()).contains("합성 장애", "🚦", "***");
            assertThat(event.isTruncated()).isTrue();
        });
        assertThat(jdbc.queryForObject("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(SANITIZED_PAYLOAD_CN, '$.message'))
                FROM CT_TRIAGE_EVENT
                WHERE TRIAGE_EVENT_SN = ?
                """, String.class, eventId)).isEqualTo("합성 장애 🚦");
        assertThat(jdbc.queryForObject("""
                SELECT DATE_FORMAT(OCCURRED_DT, '%Y-%m-%d %H:%i:%s.%f')
                FROM CT_TRIAGE_EVENT
                WHERE TRIAGE_EVENT_SN = ?
                """, String.class, eventId)).isEqualTo("2026-12-06 07:00:00.123456");
        assertThat(jdbc.queryForObject("""
                SELECT TRUNCATED_YN
                FROM CT_TRIAGE_EVENT
                WHERE TRIAGE_EVENT_SN = ?
                """, String.class, eventId)).isEqualTo("Y");
    }

    @Test
    void rollsBackEventAndHistoryTogetherOnFailure() {

        Long sourceId = createSource();

        assertThatIllegalStateException().isThrownBy(() -> transactions.executeWithoutResult(transaction -> {
            TriageEvent event = events.save(newEvent(sourceId, "rolled-back"));
            states.save(TriageEventState.received(event));
            entityManager.flush();
            throw new IllegalStateException("합성 실패");
        }));

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN = ?", Long.class, sourceId))
                .isZero();
        Optional<TriageEvent> rolledBack = transactions.execute(transaction ->
                events.findBySource_IdAndSourceEventId(sourceId, "rolled-back"));
        assertThat(rolledBack).isEmpty();
    }

    @Test
    void databaseRejectsDuplicateSourceEventIdWithoutAddingAnotherHistory() {

        Long sourceId = createSource();
        transactions.executeWithoutResult(transaction -> {
            TriageEvent event = events.save(newEvent(sourceId, "same-event"));
            states.save(TriageEventState.received(event));
        });

        assertThatThrownBy(() -> transactions.executeWithoutResult(transaction ->
                events.save(newEvent(sourceId, "same-event"))))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM CT_TRIAGE_EVENT WHERE TRIAGE_SOURCE_SN = ?", Long.class, sourceId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM TH_TRIAGE_EVENT_STATE state
                JOIN CT_TRIAGE_EVENT event ON event.TRIAGE_EVENT_SN = state.TRIAGE_EVENT_SN
                WHERE event.TRIAGE_SOURCE_SN = ?
                """, Long.class, sourceId)).isEqualTo(1);
    }

    @Test
    void rejectsStaleSourceUpdateAndPreservesTheFirstDisableDecision() {

        Long sourceId = createSource();
        TriageSource stale = transactions.execute(transaction -> sources.findById(sourceId).orElseThrow());
        transactions.executeWithoutResult(transaction ->
                sources.findById(sourceId).orElseThrow().disable(NOW.plusSeconds(1)));
        stale.disable(NOW.plusSeconds(2));

        assertThatThrownBy(() -> transactions.executeWithoutResult(transaction -> sources.save(stale)))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);

        transactions.executeWithoutResult(transaction -> {
            TriageSource source = sources.findById(sourceId).orElseThrow();
            assertThat(source.isEnabled()).isFalse();
            assertThat(source.getVersion()).isEqualTo(1);
            assertThat(source.getDisabledAt()).isEqualTo(NOW.plusSeconds(1).truncatedTo(ChronoUnit.MICROS));
        });
        assertThat(jdbc.queryForObject(
                "SELECT USE_YN FROM TM_TRIAGE_SOURCE WHERE TRIAGE_SOURCE_SN = ?", String.class, sourceId))
                .isEqualTo("N");
    }

    @Test
    void runtimeAccountCannotRewriteOrDeleteStateHistory() {

        Long sourceId = createSource();
        Long eventId = transactions.execute(transaction -> {
            TriageEvent event = events.save(newEvent(sourceId, "append-only"));
            states.save(TriageEventState.received(event));
            return event.getId();
        });

        assertThatThrownBy(() -> jdbc.update("""
                UPDATE TH_TRIAGE_EVENT_STATE
                SET REASON_CD = 'CHANGED'
                WHERE TRIAGE_EVENT_SN = ?
                """, eventId)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                DELETE FROM TH_TRIAGE_EVENT_STATE
                WHERE TRIAGE_EVENT_SN = ?
                """, eventId)).isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForObject("""
                SELECT REASON_CD
                FROM TH_TRIAGE_EVENT_STATE
                WHERE TRIAGE_EVENT_SN = ?
                """, String.class, eventId)).isEqualTo("EVENT_RECEIVED");
    }

    private Long createSource() {

        return transactions.execute(transaction -> {
            TriageSource source = sources.save(TriageSource.register(
                    "T2A_" + UUID.randomUUID().toString().substring(0, 20),
                    "synthetic-service",
                    (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""),
                    NOW));
            sourceIds.add(source.getId());
            return source.getId();
        });
    }

    private TriageEvent newEvent(Long sourceId, String sourceEventId) {

        return TriageEvent.receive(
                sources.findById(sourceId).orElseThrow(),
                sourceEventId,
                EventIdOrigin.SOURCE,
                TriageEventType.UNHANDLED_EXCEPTION,
                null,
                "1".repeat(64),
                "v1",
                NOW,
                "{\"message\":\"합성 장애 🚦\",\"credential\":\"***\"}",
                true,
                NOW);
    }

    private static String required(String name) {

        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("필수 테스트 설정 누락: " + name);
        }
        return value;
    }
}
