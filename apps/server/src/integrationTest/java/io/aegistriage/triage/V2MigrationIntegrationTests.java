package io.aegistriage.triage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class V2MigrationIntegrationTests {

    @Test
    void upgradesAPopulatedV1WithoutBackfillingOrChangingLegacyPayloadsAndEnforcesV2Constraints() {

        String url = required("AEGIS_TEST_UPGRADE_DB_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/aegis_triage_test_[a-f0-9]{10}\\?.*")
                || url.equals(required("AEGIS_TEST_DB_URL"))) {
            throw new IllegalArgumentException("A separate empty isolated upgrade database is required");
        }
        String username = required("AEGIS_TEST_MIGRATION_USERNAME");
        String password = required("AEGIS_TEST_MIGRATION_PASSWORD");
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = DATABASE()
                """, Long.class)).isZero();
        Flyway v1 = Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration")
                .target("1").createSchemas(false).cleanDisabled(true).baselineOnMigrate(false).load();
        assertThat(v1.migrate().migrationsExecuted).isEqualTo(1);
        jdbc.update("""
                INSERT INTO TM_TRIAGE_SOURCE
                    (PROJECT_CD, SOURCE_CD, SERVICE_NM, ENVIRONMENT_CD, API_KEY_HASH_CN, API_KEY_VERSION_CNT,
                     USE_YN, VERSION_CNT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES ('SADARI', 'V1_UPGRADE', 'synthetic-service', 'prod', ?, 1, 'Y', 0,
                        UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, "b".repeat(64));
        long source = jdbc.queryForObject("SELECT TRIAGE_SOURCE_SN FROM TM_TRIAGE_SOURCE", Long.class);
        jdbc.update("""
                INSERT INTO CT_TRIAGE_EVENT
                    (TRIAGE_SOURCE_SN, SOURCE_EVENT_ID, EVENT_ID_ORIGIN_CD, EVENT_TYPE_CD,
                     PAYLOAD_HASH_CN, PAYLOAD_HASH_VERSION_CD, OCCURRED_DT, SANITIZED_PAYLOAD_CN,
                     TRUNCATED_YN, STATUS_CD, RETAIN_UNTIL_DT, VERSION_CNT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES (?, 'legacy-upgrade', 'SOURCE', 'UNHANDLED_EXCEPTION', ?, 'json1_k1',
                        UTC_TIMESTAMP(6), '{"message":"already ***"}', 'N', 'RECEIVED',
                        TIMESTAMPADD(DAY, 30, UTC_TIMESTAMP(6)), 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, source, "a".repeat(64));
        long event = jdbc.queryForObject("SELECT TRIAGE_EVENT_SN FROM CT_TRIAGE_EVENT", Long.class);
        jdbc.update("""
                INSERT INTO TH_TRIAGE_EVENT_STATE
                    (TRIAGE_EVENT_SN, EVENT_VERSION_CNT, STATUS_CD, REASON_CD, ACTOR_TYPE_CD, ACTOR_ID, FRST_REGIST_DT)
                VALUES (?, 0, 'RECEIVED', 'EVENT_RECEIVED', 'SYSTEM', 'upgrade-fixture', UTC_TIMESTAMP(6))
                """, event);
        // 승격 전후 모든 기존 컬럼의 보존 대조.
        Map<String, Object> original = jdbc.queryForMap(
                "SELECT * FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?", event);
        Flyway current = Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration")
                .target("2").createSchemas(false).cleanDisabled(true).baselineOnMigrate(false).load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?", event))
                .isEqualTo(original);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_FINGERPRINT", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_EVENT_STATE", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history ORDER BY installed_rank", String.class))
                .containsExactly("1", "2");
        assertThat(current.migrate().migrationsExecuted).isZero();

        jdbc.update("""
                INSERT INTO TB_TRIAGE_FINGERPRINT
                    (TRIAGE_SOURCE_SN, FINGERPRINT_VERSION_CD, FINGERPRINT_CN, TRIAGE_EVENT_SN,
                     COOLDOWN_STARTED_DT, EXPIRES_DT, OCCURRENCE_CNT, RETAIN_UNTIL_DT, VERSION_CNT,
                     FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES (?, 'fp1', ?, ?, UTC_TIMESTAMP(6), TIMESTAMPADD(SECOND, 600, UTC_TIMESTAMP(6)),
                        1, TIMESTAMPADD(DAY, 30, UTC_TIMESTAMP(6)), 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, source, "c".repeat(64), event);
        long group = jdbc.queryForObject("SELECT TRIAGE_FINGERPRINT_SN FROM TB_TRIAGE_FINGERPRINT", Long.class);
        jdbc.update("UPDATE CT_TRIAGE_EVENT SET TRIAGE_FINGERPRINT_SN = ? WHERE TRIAGE_EVENT_SN = ?", group, event);
        jdbc.update("""
                INSERT INTO TM_TRIAGE_SOURCE
                    (PROJECT_CD, SOURCE_CD, SERVICE_NM, ENVIRONMENT_CD, API_KEY_HASH_CN, API_KEY_VERSION_CNT,
                     USE_YN, VERSION_CNT, FRST_REGIST_DT, LAST_UPDT_DT)
                VALUES ('SADARI', 'V2_OTHER', 'synthetic-service', 'prod', ?, 1, 'Y', 0,
                        UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, "d".repeat(64));
        long otherSource = jdbc.queryForObject("""
                SELECT TRIAGE_SOURCE_SN FROM TM_TRIAGE_SOURCE WHERE SOURCE_CD = 'V2_OTHER'
                """, Long.class);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE CT_TRIAGE_EVENT SET TRIAGE_SOURCE_SN = ? WHERE TRIAGE_EVENT_SN = ?
                """, otherSource, event)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE TB_TRIAGE_FINGERPRINT SET TRIAGE_SOURCE_SN = ? WHERE TRIAGE_FINGERPRINT_SN = ?
                """, otherSource, group)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE TB_TRIAGE_FINGERPRINT SET OCCURRENCE_CNT = 0 WHERE TRIAGE_FINGERPRINT_SN = ?
                """, group)).isInstanceOf(DataAccessException.class).hasMessageContaining("3819");
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE TB_TRIAGE_FINGERPRINT
                SET EXPIRES_DT = TIMESTAMPADD(SECOND, 601, COOLDOWN_STARTED_DT) WHERE TRIAGE_FINGERPRINT_SN = ?
                """, group)).isInstanceOf(DataAccessException.class).hasMessageContaining("3819");
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE TB_TRIAGE_FINGERPRINT SET VERSION_CNT = -1 WHERE TRIAGE_FINGERPRINT_SN = ?
                """, group)).isInstanceOf(DataAccessException.class).hasMessageContaining("3819");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?", event))
                .isInstanceOf(DataIntegrityViolationException.class);

        Map<String, Object> beforeV3 = jdbc.queryForMap(
                "SELECT * FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?", event);
        Flyway latest = Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration")
                .target("3").createSchemas(false).cleanDisabled(true).baselineOnMigrate(false).load();
        assertThat(latest.migrate().migrationsExecuted).isEqualTo(1);
        latest.validate();
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN = ?", event))
                .isEqualTo(beforeV3);
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history ORDER BY installed_rank", String.class))
                .containsExactly("1", "2", "3");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ANALYSIS_JOB", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_AI_BUDGET WHERE PERIOD_CD = 'GLOBAL'",
                Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME <> 'flyway_schema_history'
                """, Long.class)).isEqualTo(9);
        assertThat(latest.migrate().migrationsExecuted).isZero();

        jdbc.update("""
                INSERT INTO CT_TRIAGE_ANALYSIS_JOB
                (TRIAGE_EVENT_SN,STATUS_CD,RETAIN_UNTIL_DT,FRST_REGIST_DT,LAST_UPDT_DT)
                VALUES (?,'COMPLETED',TIMESTAMPADD(DAY,30,UTC_TIMESTAMP(6)),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """, event);
        long job = jdbc.queryForObject("SELECT TRIAGE_ANALYSIS_JOB_SN FROM CT_TRIAGE_ANALYSIS_JOB", Long.class);
        jdbc.update("""
                INSERT INTO CT_TRIAGE_ANALYSIS
                (TRIAGE_EVENT_SN,TRIAGE_ANALYSIS_JOB_SN,KIND_CD,RESULT_CN,REASON_CD,PROVENANCE_CN,
                 ANALYSIS_VERSION_CNT,RETAIN_UNTIL_DT,FRST_REGIST_DT)
                VALUES (?,?,'FALLBACK','{}','TIMEOUT','{}',1,TIMESTAMPADD(DAY,30,UTC_TIMESTAMP(6)),UTC_TIMESTAMP(6))
                """, event, job);
        long analysis = jdbc.queryForObject("SELECT TRIAGE_ANALYSIS_SN FROM CT_TRIAGE_ANALYSIS", Long.class);
        jdbc.update("""
                INSERT INTO CT_TRIAGE_NOTIFICATION
                (TRIAGE_EVENT_SN,TRIAGE_ANALYSIS_SN,KIND_CD,TARGET_REFERENCE_CN,STATUS_CD,
                 RETAIN_UNTIL_DT,FRST_REGIST_DT)
                VALUES (?,?,'FALLBACK','operator-review','PENDING',
                        TIMESTAMPADD(DAY,30,UTC_TIMESTAMP(6)),UTC_TIMESTAMP(6))
                """, event, analysis);
        Map<String, Object> previousAnalysis = jdbc.queryForMap("SELECT * FROM CT_TRIAGE_ANALYSIS");
        Map<String, Object> previousNotification = jdbc.queryForMap("SELECT * FROM CT_TRIAGE_NOTIFICATION");
        Flyway v4 = Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration")
                .target("4").createSchemas(false).cleanDisabled(true).baselineOnMigrate(false).load();
        assertThat(v4.migrate().migrationsExecuted).isEqualTo(1);
        v4.validate();
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_ANALYSIS")).isEqualTo(previousAnalysis);
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_NOTIFICATION")).isEqualTo(previousNotification);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ACTION", Long.class)).isZero();
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history ORDER BY installed_rank", String.class))
                .containsExactly("1", "2", "3", "4");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=DATABASE()
                  AND TABLE_NAME <> 'flyway_schema_history'
                """, Long.class)).isEqualTo(10);
        assertThat(v4.migrate().migrationsExecuted).isZero();
        Flyway v5 = Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration")
                .target("5").createSchemas(false).cleanDisabled(true).baselineOnMigrate(false).load();
        assertThat(v5.migrate().migrationsExecuted).isEqualTo(1);
        v5.validate();
        Map<String, Object> upgraded = jdbc.queryForMap("SELECT * FROM CT_TRIAGE_NOTIFICATION");
        previousNotification.forEach((column, value) -> assertThat(upgraded.get(column)).isEqualTo(value));
        assertThat(upgraded.get("ATTEMPT_CNT")).isEqualTo(0);
        assertThat(upgraded.get("VERSION_CNT")).isEqualTo(0L);
        for (String column : new String[] {"EXECUTION_ID", "CLAIM_EXPIRES_DT", "NEXT_ATTEMPT_DT", "SEND_STARTED_DT",
                "SENT_DT", "ERROR_CD"}) {
            assertThat(upgraded.get(column)).isNull();
        }
        assertThat(upgraded.get("LAST_UPDT_DT")).isEqualTo(previousNotification.get("FRST_REGIST_DT"));
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_ANALYSIS")).isEqualTo(previousAnalysis);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_NOTIFICATION_GATE", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT TRIAGE_NOTIFICATION_SN FROM TB_TRIAGE_NOTIFICATION_GATE", Long.class))
                .isNull();
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history ORDER BY installed_rank", String.class))
                .containsExactly("1", "2", "3", "4", "5");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=DATABASE()
                  AND TABLE_NAME <> 'flyway_schema_history'
                """, Long.class)).isEqualTo(11);
        assertThat(v5.migrate().migrationsExecuted).isZero();
        Map<String, Object> beforeV6 = jdbc.queryForMap("SELECT * FROM CT_TRIAGE_NOTIFICATION");
        Flyway v6 = Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration")
                .target("6").createSchemas(false).cleanDisabled(true).baselineOnMigrate(false).load();
        assertThat(v6.migrate().migrationsExecuted).isEqualTo(1);
        v6.validate();
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_NOTIFICATION")).isEqualTo(beforeV6);
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_ANALYSIS")).isEqualTo(previousAnalysis);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TH_TRIAGE_ACTION_DECISION", Long.class)).isZero();
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history ORDER BY installed_rank", String.class))
                .containsExactly("1", "2", "3", "4", "5", "6");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=DATABASE()
                  AND TABLE_NAME <> 'flyway_schema_history'
                """, Long.class)).isEqualTo(12);
        assertThat(v6.migrate().migrationsExecuted).isZero();

        jdbc.update("""
                INSERT INTO CT_TRIAGE_EVENT
                    (TRIAGE_SOURCE_SN,SOURCE_EVENT_ID,EVENT_ID_ORIGIN_CD,EVENT_TYPE_CD,PAYLOAD_HASH_CN,
                     PAYLOAD_HASH_VERSION_CD,OCCURRED_DT,SANITIZED_PAYLOAD_CN,TRUNCATED_YN,STATUS_CD,
                     RETAIN_UNTIL_DT,VERSION_CNT,FRST_REGIST_DT,LAST_UPDT_DT)
                SELECT TRIAGE_SOURCE_SN,'v6-approved','SOURCE','UNHANDLED_EXCEPTION',PAYLOAD_HASH_CN,
                       PAYLOAD_HASH_VERSION_CD,OCCURRED_DT,SANITIZED_PAYLOAD_CN,'N','APPROVED',
                       RETAIN_UNTIL_DT,3,FRST_REGIST_DT,LAST_UPDT_DT FROM CT_TRIAGE_EVENT WHERE TRIAGE_EVENT_SN=?
                """, event);
        long approvedEvent = jdbc.queryForObject("SELECT TRIAGE_EVENT_SN FROM CT_TRIAGE_EVENT "
                + "WHERE SOURCE_EVENT_ID='v6-approved'", Long.class);
        jdbc.update("""
                INSERT INTO CT_TRIAGE_ANALYSIS_JOB
                    (TRIAGE_EVENT_SN,STATUS_CD,RETAIN_UNTIL_DT,FRST_REGIST_DT,LAST_UPDT_DT)
                VALUES (?,'COMPLETED',TIMESTAMPADD(DAY,30,UTC_TIMESTAMP(6)),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """, approvedEvent);
        long approvedJob = jdbc.queryForObject("SELECT TRIAGE_ANALYSIS_JOB_SN FROM CT_TRIAGE_ANALYSIS_JOB "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, approvedEvent);
        jdbc.update("""
                INSERT INTO CT_TRIAGE_ANALYSIS (TRIAGE_EVENT_SN,TRIAGE_ANALYSIS_JOB_SN,KIND_CD,RESULT_CN,
                    PROVENANCE_CN,ANALYSIS_VERSION_CNT,RETAIN_UNTIL_DT,FRST_REGIST_DT)
                VALUES (?,?,'AI','{}','{}',1,TIMESTAMPADD(DAY,30,UTC_TIMESTAMP(6)),UTC_TIMESTAMP(6))
                """, approvedEvent, approvedJob);
        long approvedAnalysis = jdbc.queryForObject("SELECT TRIAGE_ANALYSIS_SN FROM CT_TRIAGE_ANALYSIS "
                + "WHERE TRIAGE_EVENT_SN=?", Long.class, approvedEvent);
        String oldSnapshot = "{\"type\":\"CREATE_ISSUE\",\"targetRef\":\"legacy-target\","
                + "\"parameters\":{\"title\":\"이전 제안\",\"description\":\"이전 고정본 보존\"}}";
        jdbc.update("""
                INSERT INTO CT_TRIAGE_ACTION (TRIAGE_EVENT_SN,TRIAGE_ANALYSIS_SN,ANALYSIS_VERSION_CNT,ACTION_TYPE_CD,
                    ACTION_SNAPSHOT_CN,ACTION_HASH_CN,EXECUTION_STATUS_CD,VERSION_CNT,RETAIN_UNTIL_DT,
                    FRST_REGIST_DT,LAST_UPDT_DT)
                VALUES (?,?,1,'CREATE_ISSUE',?,SHA2(?,256),'WAITING',1,
                    TIMESTAMPADD(DAY,30,UTC_TIMESTAMP(6)),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """, approvedEvent, approvedAnalysis, oldSnapshot, oldSnapshot);
        long oldAction = jdbc.queryForObject("SELECT TRIAGE_ACTION_SN FROM CT_TRIAGE_ACTION", Long.class);
        jdbc.update("""
                INSERT INTO TH_TRIAGE_ACTION_DECISION (TRIAGE_EVENT_SN,TRIAGE_ANALYSIS_SN,ANALYSIS_VERSION_CNT,
                    TRIAGE_ACTION_SN,ACTOR_ID,DECISION_CD,ACTION_HASH_CN,IDEMPOTENCY_KEY_HASH_CN,REQUEST_HASH_CN,
                    REQUEST_HASH_VERSION_CD,REASON_CN,EVENT_VERSION_CNT,ACTION_VERSION_CNT,EXECUTION_STATUS_CD,
                    RETAIN_UNTIL_DT,FRST_REGIST_DT)
                VALUES (?,?,1,?,'legacy-operator','APPROVED',SHA2(?,256),REPEAT('a',64),REPEAT('b',64),
                    'decision1_k1','이전 승인 보존',3,1,'WAITING',TIMESTAMPADD(DAY,30,UTC_TIMESTAMP(6)),UTC_TIMESTAMP(6))
                """, approvedEvent, approvedAnalysis, oldAction, oldSnapshot);
        Map<String, Object> legacyAction = jdbc.queryForMap("SELECT * FROM CT_TRIAGE_ACTION");
        Map<String, Object> legacyDecision = jdbc.queryForMap("SELECT * FROM TH_TRIAGE_ACTION_DECISION");
        Flyway v7 = Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration")
                .target("7").createSchemas(false).cleanDisabled(true).baselineOnMigrate(false).load();
        assertThat(v7.migrate().migrationsExecuted).isEqualTo(1);
        v7.validate();
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_NOTIFICATION")).isEqualTo(beforeV6);
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_ANALYSIS WHERE TRIAGE_ANALYSIS_SN=?", analysis))
                .isEqualTo(previousAnalysis);
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_ACTION")).isEqualTo(legacyAction);
        assertThat(jdbc.queryForMap("SELECT * FROM TH_TRIAGE_ACTION_DECISION")).isEqualTo(legacyDecision);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_ACTION_EXECUTION", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TM_TRIAGE_ACTION_TARGET", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT PERMIT_CNT FROM TB_TRIAGE_EXECUTION_GATE", Integer.class)).isZero();
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history ORDER BY installed_rank", String.class))
                .containsExactly("1", "2", "3", "4", "5", "6", "7");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=DATABASE()
                  AND TABLE_NAME <> 'flyway_schema_history'
                """, Long.class)).isEqualTo(15);
        assertThat(v7.migrate().migrationsExecuted).isZero();
        Flyway v8 = Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration")
                .createSchemas(false).cleanDisabled(true).baselineOnMigrate(false).load();
        assertThat(v8.migrate().migrationsExecuted).isEqualTo(1);
        v8.validate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_REPLAY_GUARD WHERE DOMAIN_CD='EVENT'",
                Long.class)).isEqualTo(jdbc.queryForObject("SELECT COUNT(*) FROM CT_TRIAGE_EVENT", Long.class));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM TB_TRIAGE_REPLAY_GUARD WHERE DOMAIN_CD='DECISION'",
                Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT IDENTITY_HASH_CN FROM TB_TRIAGE_REPLAY_GUARD "
                + "WHERE DOMAIN_CD='DECISION'", String.class)).isEqualTo(TriageReplayGuard.decisionHash(
                        String.valueOf(legacyDecision.get("ACTOR_ID")),
                        String.valueOf(legacyDecision.get("IDEMPOTENCY_KEY_HASH_CN"))));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history'", Long.class)).isEqualTo(16);
        jdbc.queryForList("SELECT TRIAGE_SOURCE_SN,SOURCE_EVENT_ID,TRIAGE_EVENT_SN FROM CT_TRIAGE_EVENT")
                .forEach(eventRow -> assertThat(jdbc.queryForMap("SELECT TRIAGE_SOURCE_SN,ORIGINAL_EVENT_SN "
                        + "FROM TB_TRIAGE_REPLAY_GUARD WHERE DOMAIN_CD='EVENT' AND IDENTITY_HASH_CN=?",
                        TriageReplayGuard.eventHash(((Number) eventRow.get("TRIAGE_SOURCE_SN")).longValue(),
                                String.valueOf(eventRow.get("SOURCE_EVENT_ID")))))
                        .containsEntry("TRIAGE_SOURCE_SN", eventRow.get("TRIAGE_SOURCE_SN"))
                        .containsEntry("ORIGINAL_EVENT_SN", eventRow.get("TRIAGE_EVENT_SN")));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=DATABASE() "
                + "AND TABLE_NAME<>'flyway_schema_history'", Long.class)).isEqualTo(201);
        assertThat(jdbc.queryForMap("SELECT * FROM CT_TRIAGE_ACTION")).isEqualTo(legacyAction);
        assertThat(jdbc.queryForMap("SELECT * FROM TH_TRIAGE_ACTION_DECISION")).isEqualTo(legacyDecision);
        String guard = TriageReplayGuard.decisionHash("legacy-operator", "a".repeat(64));
        assertThatThrownBy(() -> jdbc.update("INSERT INTO TB_TRIAGE_REPLAY_GUARD "
                + "(DOMAIN_CD,IDENTITY_HASH_CN,TRIAGE_SOURCE_SN,ORIGINAL_EVENT_SN,FRST_REGIST_DT) "
                + "VALUES ('DECISION',?,?,?,UTC_TIMESTAMP(6))", guard, otherSource, approvedEvent))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(TriageReplayGuard.eventHash(source, "legacy-upgrade   "))
                .isEqualTo(TriageReplayGuard.eventHash(source, "legacy-upgrade"));
        assertThat(jdbc.queryForObject("SELECT SHA2(CONCAT('EVENT|',?,'|',RTRIM(?)),256)", String.class,
                source, "legacy-upgrade   ")).isEqualTo(TriageReplayGuard.eventHash(source, "legacy-upgrade   "));
        assertThat(v8.migrate().migrationsExecuted).isZero();
    }

    private static String required(String name) {

        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing integration-test setting: " + name);
        }
        return value;
    }
}
