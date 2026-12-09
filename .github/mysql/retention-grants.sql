-- 주 테스트 DB 전용 정리 계정. 보존 원장/게이트/가드/마스터의 변경 권한 없음.
GRANT SELECT ON aegis_triage_test_0000000001.* TO 'aegis_cleanup'@'%';
GRANT DELETE ON aegis_triage_test_0000000001.CT_TRIAGE_ACTION_EXECUTION TO 'aegis_cleanup'@'%';
GRANT DELETE ON aegis_triage_test_0000000001.TH_TRIAGE_EVENT_STATE TO 'aegis_cleanup'@'%';
GRANT DELETE ON aegis_triage_test_0000000001.TH_TRIAGE_ACTION_DECISION TO 'aegis_cleanup'@'%';
GRANT DELETE ON aegis_triage_test_0000000001.CT_TRIAGE_NOTIFICATION TO 'aegis_cleanup'@'%';
GRANT DELETE ON aegis_triage_test_0000000001.CT_TRIAGE_ACTION TO 'aegis_cleanup'@'%';
GRANT DELETE ON aegis_triage_test_0000000001.CT_TRIAGE_ANALYSIS TO 'aegis_cleanup'@'%';
GRANT DELETE ON aegis_triage_test_0000000001.CT_TRIAGE_ANALYSIS_ATTEMPT TO 'aegis_cleanup'@'%';
GRANT DELETE ON aegis_triage_test_0000000001.CT_TRIAGE_ANALYSIS_JOB TO 'aegis_cleanup'@'%';
GRANT DELETE ON aegis_triage_test_0000000001.CT_TRIAGE_EVENT TO 'aegis_cleanup'@'%';
GRANT DELETE ON aegis_triage_test_0000000001.TB_TRIAGE_FINGERPRINT TO 'aegis_cleanup'@'%';
GRANT UPDATE (VERSION_CNT) ON aegis_triage_test_0000000001.CT_TRIAGE_ANALYSIS_JOB TO 'aegis_cleanup'@'%';
GRANT UPDATE (VERSION_CNT) ON aegis_triage_test_0000000001.CT_TRIAGE_ANALYSIS_ATTEMPT TO 'aegis_cleanup'@'%';
GRANT UPDATE (VERSION_CNT) ON aegis_triage_test_0000000001.CT_TRIAGE_NOTIFICATION TO 'aegis_cleanup'@'%';
GRANT UPDATE (VERSION_CNT) ON aegis_triage_test_0000000001.CT_TRIAGE_ACTION_EXECUTION TO 'aegis_cleanup'@'%';
GRANT UPDATE (TRIAGE_EVENT_SN) ON aegis_triage_test_0000000001.TB_TRIAGE_FINGERPRINT TO 'aegis_cleanup'@'%';
