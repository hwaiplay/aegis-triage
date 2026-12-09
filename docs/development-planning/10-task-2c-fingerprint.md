# Task 2c 지문 정규화·고정 쿨다운 집계

확인일: 2026년 12월 6일. Task 2b 접수 경계에 fp1 정규화·Flyway V2·600초 중복 판정/집계를 추가했습니다. 합성 데이터로 실제 MySQL과 HTTP를 검증했습니다. 분석 작업·LLM·Slack·승인/실행·실제 사다리 수집기·앱 배포는 추가하지 않았습니다.

## 접수와 응답

인증·입력 검증 → 본문 동일성 해시 준비 → 마스킹 → 진단 절단 전 fp1 계산 → 안전한 저장 본문 준비 순으로 처리합니다. 계산은 제한된 메모리에서 수행하며 원문과 정규화 중간 문자열은 저장/로깅하지 않습니다.

TriageEventService의 쓰기 트랜잭션에서는 출처 행을 FOR UPDATE로 잠근 뒤 UTC Clock을 마이크로초로 절단해 한 번 읽습니다. 출처 활성/키/범위를 재확인하고 전송 멱등성을 먼저 처리합니다. 새 발생만 활성 그룹 조회/생성·카운트·이벤트·상태 이력을 함께 커밋합니다. 실패하면 전부 롤백하고 503으로 응답합니다.

| 조건 | HTTP / 결과 | 집계 영향 |
| --- | --- | --- |
| 같은 출처·발생 ID·같은 HMAC | 200, 기존 상태/버전, replayed=true | 없음 |
| 같은 출처·발생 ID·다른 HMAC | 409 | 없음, 새 저장 없음 |
| 새 발생 ID·활성 동일 지문 | 200, DUPLICATED, replayed=false | 기존 그룹 +1 |
| 새 발생 ID·활성 그룹 없음 | 202, RECEIVED, replayed=false | 새 그룹 1 |

응답의 occurrenceCount는 그룹의 현재 횟수입니다. duplicateOfEventId는 DUPLICATED일 때만 대표 이벤트 ID입니다. 기존 V1/Task 2b의 그룹 없는 행은 소급 정규화/집계하지 않으며 두 값이 NULL일 수 있습니다. 멱등 재전송과 조회는 보관 기한을 연장하지 않습니다.

대표는 마스킹·절단한 진단을 보관합니다. 중복 행은 식별·발생 시각·유형·상태 등 최소 정보만 보관하고 메시지/스택·직전 로그·metadata·requestContext를 중복 저장하지 않습니다. 축소한 경우 truncated=true입니다. analysis·action·notification은 계속 NULL입니다.

## Fingerprint fp1

PAYLOAD_HASH_CN은 Task 2b의 버전 있는 HMAC-SHA-256이며 마스킹 전 의미 본문의 전송 동일성을 검사합니다. FINGERPRINT_CN은 마스킹 후 정규화한 오류 종류의 SHA-256입니다. 서로 대체하지 않습니다.

- 해시 기반 JSON의 고정 필드 순서에 fp1·인증 출처·서비스·환경·HTTP 상태를 포함합니다. occurredAt·발생/요청/트레이스 ID·직전 로그·metadata는 지문 구성 필드가 아닙니다.
- 예외 클래스와 정규화 메시지, 메시지/스택 양쪽의 Caused by: 원인 체인을 반영합니다. 같은 깊이의 같은 원인 헤더를 중복 반영하지 않습니다.
- 가장 안쪽 원인부터 프레임을 선택합니다. 각 원인에서 애플리케이션 패키지 프레임을 우선하고 없으면 해당 원인의 프레임을 사용합니다. 원인 체인 전체에서 최대 3개 클래스/메서드를 사용하며 모듈 접두사·파일 줄 번호는 제외합니다.
- 프레임이 없으면 예외 클래스·정규화 메시지에 HTTP 상태·등록된 method/route를 더합니다. 예외 없는 HTTP_5XX는 서비스 범위·상태·method/route를 사용합니다. 원본 URL을 라우트로 신뢰하지 않습니다.
- ISO 시각, UUID/32자리 trace 값, 메모리 주소, 요청/트레이스/숫자 식별자, 쿼리 값, Java 줄 번호와 공백을 정규화합니다. 클래스/메서드·예외 종류·HTTP/status/errorCode/errno/sqlstate로 표시한 고정 숫자 코드는 보존합니다.
- 마스킹 후이면서 메시지 4096자·스택 상위 50줄 등 저장용 진단 절단 전 계산합니다. 저장 시 사라진 원인/애플리케이션 프레임도 지문에 반영됩니다.

| 설정 | 기본값 / 제약 |
| --- | --- |
| aegis.triage.fingerprint.application-packages | org.our.sadari, io.aegistriage. 패키지 접두사 목록, 1~16개·각 128자 이내 |
| aegis.triage.fingerprint.cooldown | 600s. fp1과 V2 CHECK의 고정 계약이며 다른 값이면 시작 실패 |

패키지는 실제 연동 코드에 맞춰 시작 설정에서 바꿀 수 있습니다. 정규화 의미나 쿨다운을 변경할 때는 버전·마이그레이션·문서·회귀 테스트를 함께 검토합니다. 정규화 규칙 변경으로 기존 그룹을 임의 재작성하지 않습니다.

## V2 스키마와 버전

[V1](../../apps/server/src/main/resources/db/migration/V1__create_triage_intake_tables.sql)은 수정하지 않았습니다. SHA-256은 5b592835fa30073e4c2bb4a26b32444a1f768e3aaf905680799822cd6b333814입니다. [V2](../../apps/server/src/main/resources/db/migration/V2__add_fingerprint_cooldown_groups.sql)는 TB_TRIAGE_FINGERPRINT 12개 컬럼과 이벤트 FK/인덱스만 추가합니다. 업무 테이블은 4개·51개 컬럼입니다.

| 컬럼 | 용도 |
| --- | --- |
| TRIAGE_FINGERPRINT_SN | 그룹 BIGINT AUTO_INCREMENT PK |
| TRIAGE_SOURCE_SN | 출처 FK |
| FINGERPRINT_VERSION_CD / FINGERPRINT_CN | fp1 버전 / 64자리 SHA-256, ASCII 이진 비교 |
| TRIAGE_EVENT_SN | 같은 출처의 대표 이벤트 FK. 생성 트랜잭션 안에서만 임시 NULL |
| COOLDOWN_STARTED_DT / EXPIRES_DT | 대표의 서버 접수 T0 / T0+600초, UTC DATETIME(6) |
| OCCURRENCE_CNT | 대표 포함 1부터 시작 |
| RETAIN_UNTIL_DT | 그룹과 소속 이벤트/이력의 보관 하한 |
| VERSION_CNT | @Version, 연결/집계 변경 감지 |
| FRST_REGIST_DT / LAST_UPDT_DT | UTC 생성/최종 변경 시각 |

활성 조회 인덱스는 (출처, 알고리즘 버전, 해시, 만료 시각), 유일키는 (출처, 알고리즘 버전, 해시, 시작 시각)입니다. 보관 기한/PK 및 대표/출처 인덱스도 둡니다. 그룹↔이벤트는 출처를 포함한 복합 FK로 다른 출처 연결을 차단하고 UPDATE/DELETE RESTRICT를 유지합니다. CHECK는 정확히 600초·횟수 1 이상·보관 하한≥쿨다운 만료·버전 0 이상을 강제합니다. 유일키만으로 시간 구간 중첩을 막는다고 가정하지 않습니다.

[06 설계](06-task-2a-database-design.md)의 대표 NOT NULL/이벤트 먼저 생성 초안은 변경했습니다. 그룹 INSERT → 그룹 FK를 가진 이벤트 INSERT/최초 이력 → 대표 연결 순서로 순환 FK를 해소합니다. MySQL에는 지연 FK 검사가 없으므로 대표 컬럼은 DB에서 임시 NULL을 허용합니다. 같은 출처 잠금/트랜잭션에서 연결하고 flush 뒤 대표 존재를 검사해 불완전한 그룹은 커밋하지 않습니다. 직접 SQL이 이 서비스 검증을 대신하지 않습니다.

대표 이벤트의 version은 0이고 최초 이력도 0입니다. 중복 이벤트는 INSERT 시 RECEIVED/version 0 이력 후 DUPLICATED/version 1로 전환하고 두 번째 이력을 저장합니다. 그룹은 INSERT/version 0 → 대표 연결/version 1, 이후 새 발생마다 +1입니다. flush로 실제 이벤트 버전을 확인한 뒤 중복 이력·응답을 만듭니다. 재전송·409·집계로 대표 이벤트 버전/상태는 바꾸지 않습니다.

## 시간·동시성·보관

- 활성 범위는 [T0,T0+600초)입니다. 599.999999초는 중복이고 정확히 600.000000초부터 새 대표/새 그룹입니다. 중복은 만료를 연장하지 않으며 클라이언트 occurredAt은 구간 기준이 아닙니다.
- 대표가 APPROVED/REJECTED/FALLBACK_COMPLETED여도 활성 구간의 새 발생은 같은 그룹의 DUPLICATED입니다. 대표의 종료 상태/버전은 유지합니다.
- 같은 출처의 다른 지문도 출처 잠금 때문에 잠깐 직렬화됩니다. 여러 프로세스도 DB 잠금을 공유하며 트랜잭션 안에 외부 호출은 없습니다. 활성 후보가 여러 개이거나 서버 시계가 활성 그룹 시작 이전으로 역행하면 새 그룹을 만들지 않고 503으로 차단합니다.
- 대표 접수는 T0+30일, 새 중복은 max(기존 그룹 기한,새 서버 접수+30일)로 그룹 보관 하한을 갱신합니다. 그룹에 속한 이벤트 조회/재전송의 유효 기한은 그룹 하한이며 DTO retainUntil도 이를 반환합니다. 개별 이벤트 컬럼은 자체 기록의 하한으로 남겨 다른 중복 때문에 대표의 버전을 올리지 않습니다.
- 만료 그룹·이벤트·상태 이력을 600초 후 삭제하지 않습니다. 추후 정리기는 개별 이벤트 컬럼만 보지 말고 그룹의 보관 하한과 FK 순서를 따라야 합니다. Task 3~5 도입 시 새 업무 기록도 같은 그룹 하한을 갱신해야 합니다. Task 2c 당시 삭제 배치/백업은 범위 밖이었습니다. 이후 V8·제한 정리·암호화 백업/복원과 운영 범위는 [30 기록](30-retention-cleanup.md)을 따릅니다.

## 실행·권한과 마이그레이션 검증

관리 명령은 [08](08-task-2a-persistence.md), DB 접근/이력은 [07](07-mac-mini-database.md)을 따릅니다. 서버는 여전히 ddl-auto=validate이며 Flyway 자동 실행을 하지 않습니다. 런타임은 기존 권한에 TB_TRIAGE_FINGERPRINT의 SELECT/INSERT/UPDATE만 추가하고 DDL/DELETE와 상태 이력 UPDATE/DELETE는 허용하지 않습니다.

격리 검증 뒤 Mac mini의 aegis_triage_dev·aegis_triage_test 양쪽에 V2를 적용·validate했습니다. 기존 V1/BASELINE과 새 V2/SQL 성공 이력 및 신규 스키마와 4개 업무 테이블 DDL 일치를 확인했습니다. 실제 앱 배포는 수행하지 않았습니다.

integrationTest는 다음 환경 변수 6개를 요구합니다. 값은 전용 실행 환경에 주입하며 CLI 인자/문서에 비밀을 쓰지 않습니다.

| 변수 | 용도 |
| --- | --- |
| AEGIS_TEST_DB_URL | V1+V2를 적용한 전용 테스트 DB |
| AEGIS_TEST_UPGRADE_DB_URL | 주 테스트 DB와 다른 빈 aegis_triage_test_<소문자/숫자> 스키마. 테스트가 V1 데이터 생성→V2 승격을 수행 |
| AEGIS_TEST_DB_USERNAME / AEGIS_TEST_DB_PASSWORD | 테스트 런타임 최소 권한 |
| AEGIS_TEST_MIGRATION_USERNAME / AEGIS_TEST_MIGRATION_PASSWORD | 두 테스트 스키마의 마이그레이션/합성 데이터 정리 권한 |

승격 DB는 테스트가 Flyway 이력을 생성하므로 매 실행마다 새로운 빈 전용 스키마를 준비합니다. 테스트는 업무 데이터/테이블을 지워 기존 DB를 초기화하지 않습니다. 실행 후 작업이 만든 스키마와 해당 권한만 관리 계정으로 정리합니다. 기본 build에는 integrationTest가 자동 포함되지 않습니다.

```powershell
.\gradlew.bat :apps:server:test build
.\gradlew.bat :apps:server:integrationTest
```

| 검증 | 결과 |
| --- | --- |
| 기본 test | 26개 통과: 시작 1·Y/N 2·마스킹 4·입력 8·설정 4·fp1 7 |
| 실제 MySQL 8.4.11 integrationTest | 32개 통과: 영속성 6·실제 HTTP 24·V1→V2 승격 1·서버 재시작 1 |
| Gradle build | 통과 |
| 정규화 | 동적 값/고정 코드·최대 3프레임·Caused by·프레임 없는 대체·예외 없는 5xx·절단 전 계산·긴 입력 |
| 접수/집계 | 기존 HMAC 200/409·새 발생 DUPLICATED·599.999/599.999999/600초·만료 미연장·종료 대표 유지·동시 8요청·이력 실패 전체 롤백 |
| 영속성/보관 | V1 행/이력 보존·V2 재실행 무변경·복합 FK/CHECK·재시작 후 재전송/중복·30일 그룹 하한·기존 NULL 그룹 무소급·시계 역행 차단 |

실제 LLM 호출 수 0은 아직 검증 대상이 아닙니다. Task 3c에서 분석을 연결할 때 DUPLICATED의 작업/호출 미생성을 검증합니다. 이 단계의 종료 상태 테스트는 합성 상태/감사 이력을 사용하며 승인·폴백 서비스를 구현했다는 뜻이 아닙니다.
