# Task 2a JPA 저장과 스키마 변경 관리

확인일: 2026년 12월 6일. 출처·이벤트·상태 이력의 Entity/Repository와 실제 MySQL 저장 기반을 구현·검증했습니다. 웹훅 인증·마스킹·지문 중복·분석·승인 API는 Task 2b 이후 범위입니다.

이 문서의 3개 테이블·V1 및 아래 V6까지의 검증은 각 Task 당시 기록입니다. 현재 관리 명령은 저장소의 V1~V8을 적용하며 서버의 자동 DDL/Flyway 실행은 없습니다. 환경별 적용 버전과 기능 활성화는 [README 현재 상태](../../README.md#현재-구현과-운영), 실제 운영 V8·최소 권한·백업/복원·정리는 [30 기록](30-retention-cleanup.md)을 따릅니다. 기존 Mac mini 개발/테스트 DB의 V2 기록은 [DB 운영 기록](07-mac-mini-database.md)에 보존합니다.

## 구현 범위

| 대상 | 구현과 검증 |
| --- | --- |
| TriageSource / TriageSourceRepository | TM_TRIAGE_SOURCE, 키 해시만 저장, Y/N 사용 여부, 연동 해제, @Version |
| TriageEvent / TriageEventRepository | CT_TRIAGE_EVENT, 지연 로딩 출처 FK, 최초 RECEIVED, 정제 JSON, 접수+30일 보관 하한 |
| TriageEventState / TriageEventStateRepository | TH_TRIAGE_EVENT_STATE, 최초 버전 0 이력, @Immutable, 삭제 메서드 없는 Repository |
| 물리 매핑 | UPPER_SNAKE_CASE·_SN을 명시하고 PhysicalNamingStrategyStandardImpl 적용 |
| 코드 / 여부 / 시간 | VARCHAR enum, 명시적 Y/N 변환, UTC Instant ↔ DATETIME(6), 마이크로초 절단 |
| 스키마 관리 | 별도 database 소스 세트의 Flyway 12.4.0 / MySQL 모듈, 명시적 Gradle 관리 명령 |

실제 설치 버전은 Spring Boot 4.1.1 BOM으로 해결된 Hibernate 7.4.5.Final·Connector/J 9.7.0·Flyway 12.4.0입니다. 다른 최신 문서 버전으로 교체하지 않았습니다.

서버 실행 JAR에는 Flyway 관리 도구·DDL 계정을 포함하지 않습니다. 앱은 기존 AEGIS_DB_*의 최소 권한 실행 계정과 ddl-auto=validate만 사용합니다. 관리 도구는 별도 AEGIS_MIGRATION_DB_* 설정을 요구합니다. local/db 동시 활성화 금지, OSIV 비활성·UTC·loopback 기본값은 그대로입니다.

Entity의 receive는 인증·마스킹을 마친 내부 데이터용 생성 메서드입니다. 그 메서드가 입력 마스킹/인증을 구현한 것은 아니며 아직 외부 API가 없습니다. 임의 상태 변경 setter·API Entity 노출·연쇄 삭제·외부 호출은 추가하지 않았습니다. 업무 상태 전이와 권한 확인 서비스는 후속 Task에서 구현합니다.

Y/N 변환기는 미지 값이나 DB에서 읽은 null을 false로 바꾸지 않습니다. Hibernate의 메타데이터 생성 과정이 convertToDatabaseColumn(null)을 조회하므로 그 방향의 null만 그대로 반환하며, 실제 컬럼은 NOT NULL·Java primitive boolean·DB CHECK로 제한합니다.

## 실행 명령과 설정

루트에서 기본 테스트와 실행 JAR 빌드를 수행합니다.

```powershell
.\gradlew.bat :apps:server:test
.\gradlew.bat build
```

실제 MySQL 통합 테스트는 아래 값을 환경으로 주입한 후 별도로 실행합니다. 비밀번호를 명령 인자나 저장소 파일에 넣지 않습니다.

| 변수 | 의미 |
| --- | --- |
| AEGIS_TEST_DB_URL | SSH 터널의 loopback 포트와 aegis_triage_test 또는 실행 전용 aegis_triage_test_<소문자/숫자> DB |
| AEGIS_TEST_UPGRADE_DB_URL | Task 2c 이후 필수. 주 테스트 DB와 다른 빈 일회용 승격 스키마, [2c 준비 기준](10-task-2c-fingerprint.md) |
| AEGIS_TEST_DB_USERNAME / AEGIS_TEST_DB_PASSWORD | 해당 테스트 DB의 aegis_test 실행 계정 |
| AEGIS_TEST_MIGRATION_USERNAME / AEGIS_TEST_MIGRATION_PASSWORD | 같은 DB의 합성 데이터 정리 전용 마이그레이션 계정 |

```powershell
.\gradlew.bat :apps:server:integrationTest
```

통합 테스트는 환경 변수 누락 시 실패하며 기본 build에서 자동 실행하지 않습니다. 테스트용 URL과 실제 연결 catalog/계정을 확인하고 개발/운영 DB를 테스트 대상으로 사용하지 않습니다. 테스트 JVM은 Asia/Seoul로 실행해 UTC 왕복이 시스템 기본 시간대에 우연히 의존하지 않는지 확인합니다.

각 테스트는 무작위 합성 출처를 만들고 그 ID로만 이력→이벤트→출처를 정리합니다. 런타임에는 DELETE를 추가하지 않으며 정리는 별도 계정의 제한된 트랜잭션으로 수행합니다. URL의 connectionTimeZone=UTC·forceConnectionTimeZoneToSession=true와 호스트 키를 검증한 SSH 터널로 연결했습니다. 이 검증을 공개 네트워크의 운영 TLS/인증서 검증 완료로 확대하지 않습니다.

## Flyway 명령과 기존 V1 편입

database 소스 세트는 공식 org.flywaydb 모듈을 사용하며 서버 자동 기동과 분리합니다. 마이그레이션에는 다음 세 값이 필수입니다.

- AEGIS_MIGRATION_DB_URL
- AEGIS_MIGRATION_DB_USERNAME
- AEGIS_MIGRATION_DB_PASSWORD

```powershell
.\gradlew.bat :apps:server:dbMigrate
.\gradlew.bat :apps:server:dbValidate
```

빈 전용 DB는 관리자가 먼저 생성하고 최소 권한 계정을 준비합니다. dbMigrate가 V1을 적용하고, dbValidate가 마이그레이션 이력을 확인합니다. cleanDisabled=true·createSchemas=false·baselineOnMigrate=false이며 빈 DB 여부를 무시한 자동 초기화/기준선 편입을 하지 않습니다.

기존 수동 V1 DB의 편입은 다음 순서입니다.

1. 적용 SQL의 SHA-256이 5b592835fa30073e4c2bb4a26b32444a1f768e3aaf905680799822cd6b333814인지 확인합니다.
2. 별도 빈 테스트 DB에 같은 V1을 dbMigrate로 적용합니다.
3. 기존 3개 업무 테이블의 SHOW CREATE TABLE을 신규 DB와 대조합니다. 컬럼·형식·NULL·PK/FK·CHECK·인덱스·문자열 비교까지 일치해야 하며 AUTO_INCREMENT의 현재 순번만 제외합니다.
4. 일치한 DB에 대해서만 AEGIS_BASELINE_V1_CONFIRMED=true를 이번 관리 명령의 환경에 주입하고 dbBaseline을 한 번 실행합니다. 관리 명령은 이 명시적 확인 없이 baseline을 거부합니다. 실제 구조 대조를 대신 수행하는 명령은 아닙니다.
5. 확인 변수를 해제하고 dbValidate·dbMigrate를 실행해 버전 1, 추가 실행할 변경 없음, 정상 이력을 확인합니다.

```powershell
.\gradlew.bat :apps:server:dbBaseline
.\gradlew.bat :apps:server:dbValidate
.\gradlew.bat :apps:server:dbMigrate
```

이번 작업에서 기존 aegis_triage_dev와 aegis_triage_test를 위 절차로 편입했고 양쪽에 version=1·type=BASELINE·success=1을 확인했습니다. V1은 수정·재실행하지 않았으며 두 DB의 업무 데이터는 각 0행입니다.

baseline은 해당 버전까지 이미 적용된 것으로 이력을 남깁니다. 기존 DB의 실제 DDL이나 V1 체크섬을 자동 증명하지 않으므로 편입 전 구조 대조가 필수입니다. 후속 변경은 V2 이후 파일로 추가하며 이미 적용한 V1을 수정하지 않습니다. [Flyway baseline](https://documentation.red-gate.com/flyway/reference/commands/baseline), [Java API](https://documentation.red-gate.com/flyway/reference/usage/api-java)

flyway_schema_history는 공식 이름과 컬럼을 유지하는 프레임워크 관리 테이블입니다. 업무 테이블 3개·39개 컬럼과 별도로 DB마다 이 테이블 1개·10개 컬럼이 존재합니다. 제품 명명 규칙을 강제로 적용하거나 JPA Entity로 매핑하지 않습니다.

## 실제 검증 결과

| 검사 | 결과 |
| --- | --- |
| 기본 test | 시작 테스트 1개 + Y/N 변환 테스트 2개 통과 |
| 빈 임시 MySQL | V1 신규 적용·Flyway validate·기존 스키마 대조 통과 |
| MySQL integrationTest | 빈 DB에 적용한 스키마와 기존 테스트 DB에서 각각 같은 6개 테스트 통과 |
| 저장·조회 | 실제 커밋 뒤 다른 트랜잭션으로 출처·이벤트·최초 이력 조회 |
| 실패·경쟁 | 이벤트/이력 동시 롤백, 동일 발생 ID 중복 거부, 오래된 @Version 갱신 거부 |
| 문자·시간·권한 | 마스킹한 한글/이모지 JSON·Y/N·비 UTC JVM의 UTC 마이크로초, 런타임 이력 UPDATE/DELETE 거부 |
| build | 실행 JAR 빌드와 기본 테스트 통과. 관리 도구/Flyway는 서버 JAR에 포함하지 않음 |
| 정리 | 합성 행 0, 이번 실행의 임시 DB/권한·SSH 터널 정리 |

이번 단계로 Task 2a를 완료합니다. 수집 인증·원문 마스킹·전송 멱등성·HTTP 오류 응답은 다음 Task 2b이고, 지문 그룹/쿨다운·LLM·Slack·승인·30일 삭제 배치·백업/복원·운영 배포는 아직 구현/검증하지 않았습니다.

## Task 2b 이후 실행 참고

위 결과는 Task 2a 완료 당시 기록입니다. 이후 [Task 2b](09-task-2b-intake.md)에서 인증·정제 접수/조회와 테스트를 추가했으며 db 프로필 시작에는 DB 설정 외에 별도 운영자 토큰 해시·HMAC 키 설정이 필요합니다. 기존 2a 통합 테스트에도 테스트 전용 합성 인증 설정을 주입했습니다. V1과 테이블/컬럼 수는 그대로 유지합니다. Flyway 관리 명령에는 업무 API의 인증 설정이 필요하지 않습니다.

## Task 2c 이후 적용 사항

위 테스트 수·3개 테이블/39개 컬럼·NULL 그룹 응답은 해당 Task 완료 당시 기록입니다. [Task 2c 구현](10-task-2c-fingerprint.md)에서 V1을 유지한 채 V2 지문 그룹을 추가했고 Task 2c 당시에는 4개 업무 테이블·51개 컬럼이었습니다. 이후 현재 스키마/환경별 적용은 [README](../../README.md#현재-구현과-운영)를 따릅니다. fp1·600초·200/202/409·그룹 횟수/보관·동시성/재시작 검증과 기본 26개·MySQL 32개·build 결과는 2c 기록을 따릅니다. 새 발생의 동일 지문은 200/DUPLICATED이며 기존 HMAC 재전송/충돌 계약은 유지합니다.

Task 2c 당시 integrationTest의 필수 변수는 6개였습니다. 현재는 [build.gradle](../../apps/server/build.gradle)의 8개를 준비하며 정리 전용 AEGIS_TEST_CLEANUP_DB_USERNAME/PASSWORD와 [격리 권한](../../.github/mysql/retention-grants.sql)을 포함합니다. 승격 DB는 주 테스트 DB와 다른 빈 일회용 aegis_triage_test_<소문자/숫자> 스키마로 준비하며 같은 테스트 마이그레이션 계정에 접근 권한이 필요합니다. 반복 실행 전 새 빈 승격 스키마를 준비하고 작업 소유 자원만 정리합니다. 기본 build에는 integrationTest가 포함되지 않습니다.
