-- 주 테스트 DB의 Flyway 적용 후 실행. 승격 검증 DB는 빈 상태 유지.
GRANT SELECT, INSERT, UPDATE
    ON aegis_triage_test_0000000001.TM_TRIAGE_SOURCE TO 'aegis_test'@'%';
GRANT SELECT, INSERT, UPDATE
    ON aegis_triage_test_0000000001.CT_TRIAGE_EVENT TO 'aegis_test'@'%';
GRANT SELECT, INSERT, UPDATE
    ON aegis_triage_test_0000000001.TB_TRIAGE_FINGERPRINT TO 'aegis_test'@'%';
GRANT SELECT, INSERT
    ON aegis_triage_test_0000000001.TH_TRIAGE_EVENT_STATE TO 'aegis_test'@'%';
GRANT SELECT, INSERT, UPDATE
    ON aegis_triage_test_0000000001.CT_TRIAGE_ANALYSIS_JOB TO 'aegis_test'@'%';
GRANT SELECT, INSERT, UPDATE
    ON aegis_triage_test_0000000001.CT_TRIAGE_ANALYSIS_ATTEMPT TO 'aegis_test'@'%';
GRANT SELECT, INSERT, UPDATE
    ON aegis_triage_test_0000000001.TB_TRIAGE_AI_BUDGET TO 'aegis_test'@'%';
GRANT SELECT, INSERT
    ON aegis_triage_test_0000000001.CT_TRIAGE_ANALYSIS TO 'aegis_test'@'%';
GRANT SELECT, INSERT
    ON aegis_triage_test_0000000001.CT_TRIAGE_NOTIFICATION TO 'aegis_test'@'%';
GRANT SELECT, INSERT
    ON aegis_triage_test_0000000001.CT_TRIAGE_ACTION TO 'aegis_test'@'%';
