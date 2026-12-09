-- 일회용 GitHub Actions MySQL 전용 합성 계정. 개발/운영 DB에서 실행 금지.
CREATE DATABASE aegis_triage_test_0000000001
    CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE aegis_triage_test_0000000002
    CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER 'aegis_ci_migration'@'%' IDENTIFIED BY 'ci-only-migration-password';
CREATE USER 'aegis_test'@'%' IDENTIFIED BY 'ci-only-runtime-password';
CREATE USER 'aegis_cleanup'@'%' IDENTIFIED BY 'ci-only-cleanup-password';

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES
    ON aegis_triage_test_0000000001.* TO 'aegis_ci_migration'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES
    ON aegis_triage_test_0000000002.* TO 'aegis_ci_migration'@'%';
