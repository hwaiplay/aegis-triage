# Task 2a 전용 DB 최소 설계

설계일: 2026년 12월 6일
상태: Task 2a~2c의 V1/V2 기준선은 Mac mini 개발/테스트 DB의 4개 테이블·51개 컬럼입니다. Task 3c는 V1/V2를 보존한 V3로 분석 작업·시도·예산·최종 결과·폴백 알림 의도 5개를 추가합니다. 초기 전체 모델 9개에서 시도/예산을 분리해 V3 당시 전체 계획은 11개였습니다. V5 발송 gate로 전체 계획은 12개이며 현재 V6까지 12개/165컬럼이며 불변 결정 감사는 [Task 5a](17-task-5a-decisions.md)를 따릅니다. V3의 정확한 컬럼·제약·검증 환경은 [Task 3c](14-task-3c-analysis.md)와 SQL을 따릅니다. [Task 4a](15-task-4a-approval.md)·V4의 액션/사건 범위 제약이 기존 초안을 갱신합니다. 현재 발송 스키마/권한은 [Task 4b](16-task-4b-slack.md)를 따릅니다. 기존 Mac mini 영구 개발/테스트 DB에 V3~V6를 적용했다는 뜻은 아닙니다. 이전 물리 적용 기록은 [DB 운영 기록](07-mac-mini-database.md)을 따릅니다.

## 범위와 기준

첫 실수집 대상은 사다리 운영만입니다. 이지스의 개발/테스트 DB는 서로 분리하고 합성 이벤트·가상 키를 사용합니다. 사다리 운영 DB·계정·원본 로그를 복사하거나 연결하지 않습니다. [SPEC](../../SPEC.md)의 7개 이벤트 상태와 [POLICY](../../POLICY.md)의 확정 기준선·입력 상한·30일 기산점을 따릅니다.

서버는 apps/server, 기본 패키지는 io.aegistriage입니다. MySQL 8.x·InnoDB·utf8mb4, UTC DATETIME(6), OSIV 비활성·ddl-auto=validate를 유지합니다. db는 AEGIS_DB_URL·AEGIS_DB_USERNAME·AEGIS_DB_PASSWORD를 필수로 받으며 local과 함께 활성화하지 않습니다. 이 문서가 현재의 DB 없는 시작 테스트 1개를 DB 테스트로 바꾸지 않습니다.

아래는 7개 상태·최종 분석·승인 감사를 수용하는 단계별 모델입니다. Task 3c에서 확정한 실제 형식은 아래 5·6·9~11절의 V3 기준을 우선하며, 4a 실제 형식은 V4/구현 기록을 우선하고 4b/5 컬럼은 후속 설계입니다. **Task 2a 구현 범위는 출처·접수·상태 이력 3개이고**, 그룹/분석/승인/알림은 각 Task에서 순차 도입합니다. 나중에 필요한 스키마를 설계했다는 이유로 모든 테이블을 먼저 만들지 않습니다.

개발/테스트 DB는 Mac mini 전용 MySQL 8.4.11 이미지 다이제스트로 확인하고 수동 V1 SQL을 적용했습니다. Flyway 12.4.0으로 신규 적용과 기존 기준선 편입을 검증했습니다. 운영 DB 배포 버전은 이후 별도로 검증합니다. CHECK 강제를 사용하는 호환성 하한은 8.0.16이며 최신 설치 권고 버전이라는 뜻은 아닙니다. 실제 선택 버전에서 제약·FK·잠금·시간 왕복을 확인합니다. [MySQL CHECK](https://dev.mysql.com/doc/refman/8.0/en/create-table-check-constraints.html)

## 명명과 공통 컬럼

[DB 명명](rules/databaseNamingRules.md)·[SQL](rules/sqlRules.md)·[JPA](rules/jpaRules.md) 규칙을 적용합니다.

- 마스터 TM_, 업무 CT_, 파생 그룹 TB_, 당시 상태/결정 감사 TH_를 사용합니다. 필수 감사 기록을 TL_ 진단 로그에 대신 저장하지 않습니다.
- 모든 PK는 접두사를 뺀 업무명 + _SN, BIGINT AUTO_INCREMENT·Java Long/JPA IDENTITY 설계입니다. 아래 각 표의 PK는 자동 증가이며 FK의 동일 이름은 참조 대상 PK와 타입/부호를 일치시킵니다.
- 상태/유형은 VARCHAR _CD, 내용/해시는 _CN, 횟수/버전은 _CNT, 일시는 _DT, 여부는 CHAR(1) _YN의 Y/N입니다.
- sourceEventId 등 외부 문자열 식별자만 _ID를 유지합니다. 이들은 DB FK가 아니며, 내부 참조는 모두 _SN입니다. EVENT_ID_ORIGIN_CD는 ID 생성 방식 코드이고 실제 FK가 아닙니다.
- 변경 가능한 행은 FRST_REGIST_DT·LAST_UPDT_DT를 DATETIME(6) NOT NULL로 관리합니다. TH_ 이력에는 최초 기록만 있고 수정/추가 덮어쓰기를 하지 않습니다. IP·개인 이름/이메일을 공통 컬럼으로 수집하지 않습니다.
- VERSION_CNT는 BIGINT NOT NULL DEFAULT 0, 0 이상입니다. PK 자체를 CHECK에서 참조하지 않습니다. 표의 N은 NOT NULL, Y는 NULL 허용이며 생략한 기본값은 임의 설정하지 않습니다.
- 일반 내용은 utf8mb4, 코드/외부 불투명 ID/hex 해시는 길이를 제한한 ASCII·대소문자 구분 비교를 사용합니다. 마스킹한 한글·이모지는 JSON/내용에 보존합니다.
- Task 2a의 @Table/@Column/@JoinColumn과 물리 이름 보존 전략은 구현·검증했고 후속 Entity도 같은 기준을 따릅니다. 공유 MySQL의 lower_case_table_names를 변경하지 않습니다.
- PK_<테이블>, FK_<테이블>_<참조대상>, UK_<테이블>_<업무조건>, IDX_<테이블>_<조회목적> 형식을 사용합니다. CHECK 접두사는 기존 규칙에 별도 정의가 없어 CK_<테이블>_<업무조건>으로 보완하며 64자 이내로 검증합니다. 초기 2a/2c 명명 예외는 없고, 3c의 같은 예산 부모를 두 번 참조하는 일/월 역할 컬럼 예외는 10절에 명시합니다.

## 테이블별 컬럼

### 1. TM_TRIAGE_SOURCE — 수집 출처·연동 제어

도입: Task 2a. 단일 프로젝트라도 수신 인증과 해제 상태를 업무 기록과 분리해야 하므로 출처 마스터 1개를 둡니다. 회원/다중 역할 테이블은 만들지 않습니다.

| 컬럼 | 타입 | NULL | 의미 |
| --- | --- | --- | --- |
| TRIAGE_SOURCE_SN | BIGINT | N | PK |
| PROJECT_CD, SOURCE_CD | VARCHAR(32) 각각 | N | MVP 논리 등록값 SADARI, SADARI_SERVER |
| SERVICE_NM | VARCHAR(64) | N | 논리 서비스명 sadari-api. 실제 배포 설정을 읽었다는 뜻은 아님 |
| ENVIRONMENT_CD | VARCHAR(16) | N | MVP prod만 허용 |
| API_KEY_HASH_CN | CHAR(64) | N | 충분히 무작위인 수집 키의 검증용 SHA-256 hex, 원문 재조회 없음 |
| API_KEY_VERSION_CNT | BIGINT | N | 키 교체 버전, 1 이상 |
| USE_YN | CHAR(1) | N | Y/N, 자동 재활성화 없음 |
| DISABLED_DT | DATETIME(6) | Y | 해제 시각 |
| VERSION_CNT | BIGINT | N | 제어 상태 경쟁 방지 |
| FRST_REGIST_DT, LAST_UPDT_DT | DATETIME(6) 각각 | N | 공통 시각 |

등록 범위(PROJECT_CD·SOURCE_CD·SERVICE_NM·ENVIRONMENT_CD)는 사건 생성 뒤 바꾸지 않습니다. 범위 변경은 새 등록으로 다루고 기존 이력의 의미를 보존합니다.

평문 키·운영자 토큰·LLM/Slack 자격 증명은 저장하지 않습니다. 수집 키와 운영자 자격 증명은 별개입니다. 키 회전 후 과거 키는 401, 유효 키의 출처/서비스/환경 불일치·해제도 401입니다. 출처 행은 기존 FK/감사 해석에 필요하므로 해제만으로 삭제하지 않습니다.

### 2. CT_TRIAGE_EVENT — 정제 수신 이벤트

도입: Task 2a, Fingerprint 그룹 연결은 2c에서 추가합니다.

| 컬럼 | 타입 | NULL | 의미 |
| --- | --- | --- | --- |
| TRIAGE_EVENT_SN | BIGINT | N | PK, API eventId |
| TRIAGE_SOURCE_SN | BIGINT | N | 출처 FK |
| SOURCE_EVENT_ID | VARCHAR(128) | N | 외부/요청 ID·멱등 키 또는 한 번 생성한 UUID |
| EVENT_ID_ORIGIN_CD | VARCHAR(16) | N | SOURCE / REQUEST / IDEMPOTENCY / SERVER |
| EVENT_TYPE_CD | VARCHAR(24) | N | UNHANDLED_EXCEPTION / HTTP_5XX |
| HTTP_STATUS_CD | CHAR(3) | Y | 실제 5xx가 있으면 500~599, 정수 API 입력과 명시 매핑 |
| PAYLOAD_HASH_CN | CHAR(64) | N | 제한 메모리에서 계산한 HMAC-SHA-256, 원문 아님 |
| PAYLOAD_HASH_VERSION_CD | VARCHAR(16) | N | 본문 동일성/해시 키 버전 |
| OCCURRED_DT | DATETIME(6) | N | 원본 발생 시각 UTC |
| SANITIZED_PAYLOAD_CN | JSON | N | 최대 64 KiB의 정제 데이터. 필수/타입/마스킹은 서버 검증 |
| TRUNCATED_YN | CHAR(1) | N | 진단 내용 절단 여부 Y/N |
| TRIAGE_FINGERPRINT_SN | BIGINT | Y | 2c 그룹 FK. 생성/연결 중 또는 2a~2b 단계에만 미연결 허용 |
| STATUS_CD | VARCHAR(32) | N | 이벤트 7개 상태 |
| RETAIN_UNTIL_DT | DATETIME(6) | N | 초기 접수+30일, 의미 있는 업무 기록 시 갱신하는 사건 보관 하한 |
| VERSION_CNT | BIGINT | N | 이벤트 전이 버전 |
| FRST_REGIST_DT, LAST_UPDT_DT | DATETIME(6) 각각 | N | 접수/최종 갱신 시각 |

일시는 요청값으로 수신 시각/권한을 바꾸지 않습니다. 발생 ID는 절단하지 않으며 초과 400입니다. 정제 JSON의 valid JSON 여부만 DB가 보장하고 길이·의미·PII 제거를 보장하지는 않습니다. 마스킹 전 JSON이나 헤더는 저장하지 않습니다.

### 3. TH_TRIAGE_EVENT_STATE — 상태 전이 감사

도입: Task 2a, 결정 연결은 5a에서 추가합니다.

| 컬럼 | 타입 | NULL | 의미 |
| --- | --- | --- | --- |
| TRIAGE_EVENT_STATE_SN | BIGINT | N | PK |
| TRIAGE_EVENT_SN | BIGINT | N | 이벤트 FK |
| EVENT_VERSION_CNT | BIGINT | N | 최초 0, 전이마다 +1 |
| PREVIOUS_STATUS_CD | VARCHAR(32) | Y | 최초 접수만 NULL |
| STATUS_CD | VARCHAR(32) | N | 전이 결과 |
| REASON_CD | VARCHAR(64) | N | 안정적인 원인 분류, 원문 예외 아님 |
| ACTOR_TYPE_CD | VARCHAR(16) | N | SYSTEM / OPERATOR |
| ACTOR_ID | VARCHAR(64) | N | 서버의 불투명 운영자/시스템 ID |
| TRIAGE_ACTION_DECISION_SN | BIGINT | Y | 5a 승인/반려 감사 FK |
| FRST_REGIST_DT | DATETIME(6) | N | 추가 시각 |

이력은 append-only이며 정상 런타임 계정에 수정/임의 삭제 권한을 주지 않습니다. 승인자·시각은 인증 문맥/서버 시각으로 결정하고 요청의 승인자 값을 저장하지 않습니다.

### 4. TB_TRIAGE_FINGERPRINT — 쿨다운 그룹·횟수

도입: Task 2c, V2 적용·검증 완료.

| 컬럼 | 타입 | NULL | 의미 |
| --- | --- | --- | --- |
| TRIAGE_FINGERPRINT_SN | BIGINT | N | PK |
| TRIAGE_SOURCE_SN | BIGINT | N | 출처 FK, 프로젝트/환경 범위 계승 |
| FINGERPRINT_VERSION_CD | VARCHAR(16) | N | 정규화 알고리즘 버전 |
| FINGERPRINT_CN | CHAR(64) | N | SHA-256 hex |
| TRIAGE_EVENT_SN | BIGINT | Y | 그룹 생성 트랜잭션에서만 임시 NULL, 커밋 전 같은 출처의 대표 연결 필수·이후 변경 금지 |
| COOLDOWN_STARTED_DT | DATETIME(6) | N | 대표 서버 접수 시각 |
| EXPIRES_DT | DATETIME(6) | N | 시작+600초, 중복으로 연장 금지 |
| OCCURRENCE_CNT | BIGINT | N | 대표 포함 1부터 원자 증가 |
| RETAIN_UNTIL_DT | DATETIME(6) | N | 그룹 내 사건 보관 하한의 최댓값 |
| VERSION_CNT | BIGINT | N | 연결/집계 변경 @Version, 0 이상 |
| FRST_REGIST_DT, LAST_UPDT_DT | DATETIME(6) 각각 | N | 공통 시각 |

외부 API duplicateOfEventId는 그룹의 TRIAGE_EVENT_SN에서 구합니다. 쿨다운 만료 뒤에도 이 행을 보관하지만 활성 중복 판정에는 쓰지 않습니다. 별도 캐시/Redis/잠금 테이블은 초기 도입하지 않습니다.

V2는 SOURCE_PAIR 및 (출처,버전,해시,시작) 유일키, (출처,버전,해시,만료) 활성 조회·보관 기한/PK·대표/출처 인덱스를 추가했습니다. 이벤트의 (그룹,출처) 인덱스/복합 FK도 추가했으며 실제 DDL은 [V2](../../apps/server/src/main/resources/db/migration/V2__add_fingerprint_cooldown_groups.sql)를 따릅니다. 그룹 version 0 INSERT→대표 연결 1→새 중복마다 +1, 이벤트는 대표 0/중복 1과 이력을 일치시킵니다.

### 5. CT_TRIAGE_ANALYSIS_JOB — 호출·복구 제어

도입: Task 3c. 이벤트별 고유 작업과 `WAITING/RUNNING/COMPLETED` 보조 상태, 최대 2회 시도, 실행 UUID·선점/전체 기한·비밀 없는 설정 스냅샷·실제 전달 컨텍스트·보관 하한·버전을 저장합니다. 제공자 요청 ID와 사용량은 아래 시도 테이블로 분리합니다. 실행을 선점하는 짧은 트랜잭션 뒤에 외부 호출을 수행하고, 선점 만료를 새 생성 권한으로 사용하지 않습니다.

실제 컬럼은 [V3](../../apps/server/src/main/resources/db/migration/V3__add_durable_analysis_and_budgets.sql), 전이·동시성·정확한 토큰과 복구 계약은 [Task 3c](14-task-3c-analysis.md)를 따릅니다. 이전 READY/UNKNOWN 작업 상태 초안 대신 불명확 여부는 시도의 `UNKNOWN`과 분류 사유로 보존합니다. 이벤트 상위 상태 7개는 바꾸지 않습니다.

### 6. CT_TRIAGE_ANALYSIS — AI/폴백 최종 결과

도입: Task 3c. `TRIAGE_EVENT_SN`과 `TRIAGE_ANALYSIS_JOB_SN` 각각 유일한 불변 최종 결과입니다. `KIND_CD=AI/FALLBACK`, `RESULT_CN` 정제 JSON, `REASON_CD` 폴백 사유, `PROVENANCE_CN`의 모델/프롬프트/스키마/평가 버전, `ANALYSIS_VERSION_CNT=1`, 보관·확정 시각을 저장합니다. 모델별 개별 컬럼·별도 근거 JSON의 이전 초안은 이 형식과 작업의 `CONTEXT_CN`으로 대체합니다.

정상 JSON은 Task 3b v1 검증 결과만, 폴백은 원인·신뢰도·실행 액션을 꾸며내지 않은 별도 결과만 저장합니다. 최종 결과·이벤트 버전/상태 이력·작업 완료와 폴백 알림 의도를 원자적으로 확정합니다. 컬럼/형식·FK·고유/CHECK의 실행 기준은 [V3](../../apps/server/src/main/resources/db/migration/V3__add_durable_analysis_and_budgets.sql)입니다. 액션의 분석/사건/버전 복합 FK와 알림 사건 FK·인덱스는 V4에 추가합니다.

### 7. CT_TRIAGE_ACTION — 고정 제안·실행 결과

도입: Task 4a, 결정 시 갱신은 Task 5a. 고정 제안은 [V4](../../apps/server/src/main/resources/db/migration/V4__add_approval_action_snapshots.sql), 현재 상태/버전/CHECK는 [V6](../../apps/server/src/main/resources/db/migration/V6__add_operator_action_decisions.sql)와 [5a 기록](17-task-5a-decisions.md)을 따릅니다.

| 컬럼 | 타입 | NULL | 의미 |
| --- | --- | --- | --- |
| TRIAGE_ACTION_SN | BIGINT | N | PK |
| TRIAGE_EVENT_SN, TRIAGE_ANALYSIS_SN | BIGINT 각각 | N | 같은 사건/분석의 복합 참조 |
| ANALYSIS_VERSION_CNT | BIGINT | N | 고정 분석 버전 1 |
| ACTION_TYPE_CD | VARCHAR(32) | N | CREATE_ISSUE 제안 |
| ACTION_SNAPSHOT_CN | JSON | N | 마스킹/재검증된 논리 대상과 title/description |
| ACTION_HASH_CN | CHAR(64) | N | 정규 고정본 UTF-8 SHA-256 |
| EXECUTION_STATUS_CD | VARCHAR(32) | N | NOT_REQUESTED 또는 승인 후 WAITING. 실제 실행기 없음 |
| VERSION_CNT | BIGINT | N | 생성 0, 승인/반려 결정 시 정확히 1로 증가 |
| RETAIN_UNTIL_DT | DATETIME(6) | N | 결정 시각+30일과 기존 사건/그룹/액션 하한의 최댓값 |
| FRST_REGIST_DT, LAST_UPDT_DT | DATETIME(6) 각각 | N | 최초 등록 UTC·결정 시 최종 수정 UTC. 결정 후에도 같은 마이크로초일 수 있음 |

승인자/결정 감사는 [Task 5a](17-task-5a-decisions.md)의 V6로 추가했습니다. 액션의 상태·버전·보관·수정 시각 네 열만 결정 시 갱신하고 고정 제안과 원분석은 덮어쓰지 않습니다. 실제 실행 선점·외부 결과/실패 컬럼은 Task 5c에서 필요한 최소 마이그레이션으로 추가할 후속 범위입니다.

### 8. TH_TRIAGE_ACTION_DECISION — 승인/반려·멱등 응답 감사

도입: Task 5a. 현재 단일 기준은 [V6](../../apps/server/src/main/resources/db/migration/V6__add_operator_action_decisions.sql)와 [5a 기록](17-task-5a-decisions.md)이며 다음 17개 컬럼을 사용합니다.

| 컬럼 | 타입 | NULL | 의미 |
| --- | --- | --- | --- |
| TRIAGE_ACTION_DECISION_SN | BIGINT | N | PK |
| TRIAGE_EVENT_SN | BIGINT | N | 결정 대상 대표 이벤트, 이벤트당 최종 결정 1개 |
| TRIAGE_ANALYSIS_SN | BIGINT | N | 같은 사건의 확정 분석 복합 참조 |
| ANALYSIS_VERSION_CNT | BIGINT | N | 고정 분석 버전 1 |
| TRIAGE_ACTION_SN | BIGINT | N | 같은 사건/분석/버전/해시의 고정 액션 복합 참조 |
| ACTOR_ID | VARCHAR(64) | N | 서버가 지정한 운영자 식별자 |
| DECISION_CD | VARCHAR(16) | N | APPROVED / REJECTED |
| ACTION_HASH_CN | CHAR(64) | N | 결정 대상 정규 고정본 SHA-256 |
| IDEMPOTENCY_KEY_HASH_CN | CHAR(64) | N | 재요청 키 SHA-256, actor와 함께 전역 유일 |
| REQUEST_HASH_CN | CHAR(64) | N | 도메인·actor·사건·경로·결정에 묶은 원본문 HMAC-SHA-256 |
| REQUEST_HASH_VERSION_CD | VARCHAR(24) | N | decision1_{keyId} HMAC 키 버전 |
| REASON_CN | TEXT | N | 마스킹 완료 결정 사유, CHAR_LENGTH 1~1024·앱의 코드포인트 검사 |
| EVENT_VERSION_CNT | BIGINT | N | 결정 후 이벤트 버전 3 이상, 상태 이력 복합 FK의 기준 |
| ACTION_VERSION_CNT | BIGINT | N | 결정 후 액션 버전 1 |
| EXECUTION_STATUS_CD | VARCHAR(32) | N | 승인 WAITING / 반려 NOT_REQUESTED, 실제 실행 없음 |
| RETAIN_UNTIL_DT | DATETIME(6) | N | 결정 시각+30일 이상인 사건 묶음 보관 하한 UTC |
| FRST_REGIST_DT | DATETIME(6) | N | 서버 결정 시각 UTC |

감사는 SELECT/INSERT 전용이며 응답 JSON 컬럼 없이 저장한 결과 상태·버전·식별자·결정 시각으로 최소 응답을 구성합니다. 같은 주체/동작/대상/키/본문의 재전송은 이 저장 결과만 반환합니다. 다른 본문·새 키 재결정·반대 결정과 보관 만료 replay는 409이며, 필요한 보관 HMAC 키가 없으면 503입니다. 연동 해제는 새 승인을 막고 권한 있는 반려는 허용합니다. 실행 선점/외부 결과 컬럼은 아직 없으며 후속 5c 범위입니다.

### 9. CT_TRIAGE_NOTIFICATION — 영속 Slack 전송 의도

현재 Task 3c는 이벤트·분석 FK, `KIND_CD=FALLBACK`, 고정 논리 `TARGET_REFERENCE_CN=operator-review`, `STATUS_CD=PENDING`, 보관/등록 시각의 최소 8개 컬럼만 제공합니다. 실제 형식은 V3입니다. V4는 같은 8개 컬럼에 APPROVAL_REQUEST를 허용하고 사건/분석 복합 FK를 추가합니다. 실제 전송은 4b이며 아래 표는 그 시점에 검토할 확장 초안입니다. V3가 이미 전송/시도 컬럼을 갖췄다고 해석하지 않습니다. 변경 시 새 마이그레이션과 최소 권한 갱신이 필요합니다.

| 컬럼 | 타입 | NULL | 의미 |
| --- | --- | --- | --- |
| TRIAGE_NOTIFICATION_SN | BIGINT | N | PK |
| TRIAGE_EVENT_SN | BIGINT | N | 대표 이벤트 FK |
| NOTIFICATION_TYPE_CD | VARCHAR(32) | N | APPROVAL_REQUEST / FALLBACK_REVIEW |
| TARGET_REFERENCE_CN | VARCHAR(128) | N | 등록된 논리 운영 알림 경로, 채널/자격 증명은 4b |
| STATUS_CD | VARCHAR(16) | N | PENDING / SENT / FAILED / UNKNOWN |
| EXTERNAL_MESSAGE_ID | VARCHAR(128) | Y | 실제 확인된 Slack 메시지 ID |
| ATTEMPT_CNT | INT | N | 전송 시도 횟수 0 이상, 상한 4b에서 확정 |
| NEXT_ATTEMPT_DT, CLAIM_EXPIRES_DT | DATETIME(6) 각각 | Y | 다음 시도/선점 기한 |
| EXECUTION_REQUEST_ID | VARCHAR(128) | Y | 현재 전달 식별자 |
| LAST_ERROR_CD | VARCHAR(64) | Y | 분류된 전송 오류 |
| VERSION_CNT | BIGINT | N | 동일 의도 경쟁 선점/늦은 응답 방어 |
| FRST_REGIST_DT, LAST_UPDT_DT | DATETIME(6) 각각 | N | 공통 시각 |

분석/폴백 의도 저장 실패는 해당 DB 전이를 롤백합니다. 커밋 후 Slack 실패는 이 행만 갱신하고 접수/분석/승인 결정을 되돌리지 않습니다. 본문을 별도 원문 덤프로 복제하지 않고 정제된 저장 결과로 렌더링합니다.

### 10. CT_TRIAGE_ANALYSIS_ATTEMPT — 생성 시도·정산

도입: Task 3c. `(TRIAGE_ANALYSIS_JOB_SN, ATTEMPT_CNT)`는 유일하고 시도 번호는 1 또는 2입니다. `RESERVED/CONFIRMED/UNKNOWN`, 예약 당시 일/월 예산 FK와 최대 USD 금액, 전송 직전 표시, 서버/제공자 식별자·반환 모델·확인한 토큰/금액·보관/버전을 저장합니다. 상태를 갱신하는 필수 업무 데이터이므로 CT_로 분리하며 원문 요청/응답을 TL_ 로그에 보관하지 않습니다. 일/월이 같은 부모 예산을 두 역할로 참조하므로 `DAY_BUDGET_SN`·`MONTH_BUDGET_SN`은 부모 PK 동일 이름 원칙의 명시적 역할 구분 예외입니다.

### 11. TB_TRIAGE_AI_BUDGET — 기간별 예산·전역 선점

도입: Task 3c. 앱 전체 `AEGIS` 범위·UTC 기간 종류/시작은 유일합니다. `DAY/MONTH`는 USD 한도·미확정 예약·확인 금액·보수적 시도 횟수, `GLOBAL` 고정 행은 금액 없는 현재 작업/실행/선점 기한을 관리합니다. 전역 행은 월/일 경계에도 바뀌지 않아 동시 실행 허가를 직렬화합니다. 사건 삭제로 현재 기간 사용량을 초기화하지 않습니다. 별도 런타임 DELETE·TTL 삭제는 구현하지 않습니다.

5·6·9의 현재 최소형과 10·11의 모든 컬럼·인덱스·제약은 V3를 단일 기준으로 삼습니다. 아래 초기 액션/승인/Slack 확장안은 설계 이력입니다. 현재 액션은 V4, 실제 알림/gate는 [Task 4b](16-task-4b-slack.md)의 V5 SQL/검증을 단일 기준으로 삼으며 결정 감사의 현재 최소형·키/제약은 [Task 5a](17-task-5a-decisions.md)의 V6를 기준으로 합니다.

## 키·인덱스·참조 제약

아래 표는 초기 설계 이력이며 적용된 키/인덱스/FK의 단일 기준은 실제 V1~V6 SQL입니다. 실행 요청·lease 선점 인덱스는 Task 5c 미구현 범위로, 표에 있다는 이유로 현재 존재한다고 해석하지 않습니다. 현재 V6 결정은 `UK_TH_TRIAGE_ACTION_DECISION_ACTOR_KEY(ACTOR_ID, IDEMPOTENCY_KEY_HASH_CN)`로 출처 전체의 actor+키를 유일하게 하고 `UK_TH_TRIAGE_ACTION_DECISION_EVENT(TRIAGE_EVENT_SN)`로 사건당 1건을 보장합니다. 상태 이력은 `(TRIAGE_ACTION_DECISION_SN, TRIAGE_EVENT_SN, EVENT_VERSION_CNT)` 복합 FK로 결정의 같은 사건/버전을 참조합니다. 정확한 현재 제약은 [V6 SQL](../../apps/server/src/main/resources/db/migration/V6__add_operator_action_decisions.sql)과 [Task 5a](17-task-5a-decisions.md)를 따릅니다.

모든 테이블의 DDL에 PK_<실제 테이블명>으로 해당 _SN PK를 선언합니다. MySQL의 실제 PK 메타데이터 이름은 PRIMARY이며 중복 인덱스를 생성하지 않습니다. 아래는 추가 인덱스/제약의 설계 이름입니다. 컬럼 순서는 인덱스 순서이며 모든 조합은 전체 컬럼을 참조합니다.

| 이름 | 컬럼·목적 |
| --- | --- |
| UK_TM_TRIAGE_SOURCE_SCOPE | PROJECT_CD, SOURCE_CD, ENVIRONMENT_CD — 등록 출처 유일 |
| UK_TM_TRIAGE_SOURCE_KEY | API_KEY_HASH_CN — 키 매핑 모호성 방지 |
| UK_CT_TRIAGE_EVENT_SOURCE_EVENT | TRIAGE_SOURCE_SN, SOURCE_EVENT_ID — 전송 중복 방지 |
| UK_CT_TRIAGE_EVENT_SOURCE_PAIR | TRIAGE_EVENT_SN, TRIAGE_SOURCE_SN — 그룹 대표의 범위 FK 대상 |
| IDX_CT_TRIAGE_EVENT_STATUS_DT | TRIAGE_SOURCE_SN, STATUS_CD, FRST_REGIST_DT, TRIAGE_EVENT_SN — 범위별 안정적 조회/복구 |
| IDX_CT_TRIAGE_EVENT_RETAIN_DT | RETAIN_UNTIL_DT, TRIAGE_EVENT_SN — 만료 후보 조회 |
| UK_TH_TRIAGE_EVENT_STATE_VERSION | TRIAGE_EVENT_SN, EVENT_VERSION_CNT — 버전당 전이 1개 |
| UK_TB_TRIAGE_FINGERPRINT_SOURCE_PAIR | TRIAGE_FINGERPRINT_SN, TRIAGE_SOURCE_SN — 이벤트 연결의 범위 FK 대상 |
| UK_TB_TRIAGE_FINGERPRINT_SCOPE_START | TRIAGE_SOURCE_SN, FINGERPRINT_VERSION_CD, FINGERPRINT_CN, COOLDOWN_STARTED_DT — 동일 시작 그룹 중복 방지 |
| IDX_TB_TRIAGE_FINGERPRINT_ACTIVE | TRIAGE_SOURCE_SN, FINGERPRINT_VERSION_CD, FINGERPRINT_CN, EXPIRES_DT — 활성 구간 조회 |
| IDX_TB_TRIAGE_FINGERPRINT_RETAIN_DT | RETAIN_UNTIL_DT, TRIAGE_FINGERPRINT_SN — 그룹 정리 후보 |
| UK_CT_TRIAGE_ANALYSIS_JOB_EVENT | TRIAGE_EVENT_SN — 작업 1개 |
| UK_CT_TRIAGE_ANALYSIS_EVENT | TRIAGE_EVENT_SN — 최종 결과 1개 |
| UK_CT_TRIAGE_ANALYSIS_EVENT_PAIR | TRIAGE_ANALYSIS_SN, TRIAGE_EVENT_SN — 액션 복합 FK 대상 |
| UK_CT_TRIAGE_ACTION_ANALYSIS | TRIAGE_ANALYSIS_SN — 분석당 액션 1개 |
| UK_CT_TRIAGE_ACTION_SCOPE | TRIAGE_ACTION_SN, TRIAGE_EVENT_SN, TRIAGE_ANALYSIS_SN — 결정의 복합 FK 대상 |
| UK_CT_TRIAGE_ACTION_EXECUTION_REQUEST | EXECUTION_REQUEST_ID — NULL 아닌 실행 의도 중복 방지 |
| IDX_CT_TRIAGE_ACTION_EXECUTION | EXECUTION_STATUS_CD, CLAIM_EXPIRES_DT, TRIAGE_ACTION_SN — 실행 선점/확인 |
| UK_TH_TRIAGE_ACTION_DECISION_ACTION | TRIAGE_ACTION_SN — 최종 결정 1개 |
| UK_TH_TRIAGE_ACTION_DECISION_KEY | ACTOR_ID, DECISION_CD, TRIAGE_EVENT_SN, IDEMPOTENCY_KEY_HASH_CN — 결정 멱등 응답 |
| IDX_CT_TRIAGE_EVENT_FINGERPRINT | TRIAGE_FINGERPRINT_SN, TRIAGE_SOURCE_SN — 그룹 복합 FK |
| IDX_TB_TRIAGE_FINGERPRINT_EVENT | TRIAGE_EVENT_SN, TRIAGE_SOURCE_SN — 대표 복합 FK |
| IDX_CT_TRIAGE_ACTION_ANALYSIS_EVENT | TRIAGE_ANALYSIS_SN, TRIAGE_EVENT_SN — 분석 복합 FK |
| IDX_TH_TRIAGE_ACTION_DECISION_SCOPE | TRIAGE_ACTION_SN, TRIAGE_EVENT_SN, TRIAGE_ANALYSIS_SN — 액션 복합 FK |
| IDX_TH_TRIAGE_EVENT_STATE_DECISION | TRIAGE_ACTION_DECISION_SN — 결정 감사 FK |
| UK_CT_TRIAGE_NOTIFICATION_EVENT_TYPE | TRIAGE_EVENT_SN, NOTIFICATION_TYPE_CD — 같은 통지 의도 1개 |
| IDX_CT_TRIAGE_NOTIFICATION_DUE | STATUS_CD, NEXT_ATTEMPT_DT, TRIAGE_NOTIFICATION_SN — 전송 후보 |

FK는 FK_<자식 테이블>_<부모 테이블>로 명명합니다. 예: FK_CT_TRIAGE_EVENT_TM_TRIAGE_SOURCE, FK_TH_TRIAGE_EVENT_STATE_CT_TRIAGE_EVENT. 아래 참조 목록을 모두 도입하며 실제 DDL에서 자동 생성 이름에 맡기지 않습니다.

| 자식 | 참조 |
| --- | --- |
| CT_TRIAGE_EVENT, TB_TRIAGE_FINGERPRINT | TRIAGE_SOURCE_SN → TM_TRIAGE_SOURCE |
| TB_TRIAGE_FINGERPRINT | (TRIAGE_EVENT_SN, TRIAGE_SOURCE_SN) → CT_TRIAGE_EVENT의 SOURCE_PAIR 유일키 |
| CT_TRIAGE_EVENT | (TRIAGE_FINGERPRINT_SN, TRIAGE_SOURCE_SN) → TB_TRIAGE_FINGERPRINT의 SOURCE_PAIR 유일키 |
| TH_TRIAGE_EVENT_STATE, CT_TRIAGE_ANALYSIS_JOB, CT_TRIAGE_ANALYSIS, CT_TRIAGE_NOTIFICATION | TRIAGE_EVENT_SN → CT_TRIAGE_EVENT |
| CT_TRIAGE_ACTION | (TRIAGE_ANALYSIS_SN, TRIAGE_EVENT_SN) → CT_TRIAGE_ANALYSIS의 EVENT_PAIR 유일키 |
| TH_TRIAGE_ACTION_DECISION | (TRIAGE_ACTION_SN, TRIAGE_EVENT_SN, TRIAGE_ANALYSIS_SN) → CT_TRIAGE_ACTION의 SCOPE 유일키 |
| TH_TRIAGE_EVENT_STATE | TRIAGE_ACTION_DECISION_SN → TH_TRIAGE_ACTION_DECISION |

FK의 기본 설계는 UPDATE/DELETE RESTRICT이며 연쇄 삭제하지 않습니다. CHECK는 FK 컬럼/자동 증가 PK를 참조하지 않는 행 내부 값에만 적용합니다. 8.4의 비고유/부분 키 참조 호환성에 의존하지 않고 위의 명시적 유일키를 대상으로 합니다. 자식의 FK 선두 인덱스는 위의 유일/조회 인덱스와 5개 명시적 FK 인덱스로 충족합니다. 같은 부모 PK를 참조하더라도 복합 FK의 전체 컬럼/순서를 포함해야 하며 단일 컬럼 유일키만으로 복합 자식 인덱스를 대신하지 않습니다. [MySQL FK 기준](https://dev.mysql.com/doc/refman/8.4/en/create-table-foreign-keys.html)

다른 이벤트의 승인 감사를 상태 이력에 연결하는 등 행 간 의미 검증은 Service에서 같은 트랜잭션으로 수행합니다. FK 존재나 JSON 타입만으로 승인 권한·정상 AI 결과·대표 여부를 보장한다고 표현하지 않습니다.

## CHECK와 상태 전이 경계

다음 이름으로 행 내부 값을 검증합니다. CHECK가 NULL을 성공으로 취급할 수 있으므로 필수 컬럼은 별도 NOT NULL과 함께 정의합니다. 다른 행의 상태·현재 사용자·현재 시각은 CHECK로 판단하지 않습니다. [MySQL CHECK 제한](https://dev.mysql.com/doc/refman/8.4/en/create-table-check-constraints.html)

| CHECK 이름 | 조건 |
| --- | --- |
| CK_TM_TRIAGE_SOURCE_SCOPE | PROJECT_CD=SADARI, ENVIRONMENT_CD=prod |
| CK_TM_TRIAGE_SOURCE_KEY_VERSION | API_KEY_VERSION_CNT >= 1 |
| CK_CT_TRIAGE_EVENT_ORIGIN | SOURCE / REQUEST / IDEMPOTENCY / SERVER만 허용 |
| CK_TH_TRIAGE_EVENT_STATE_ACTOR | SYSTEM / OPERATOR만 허용 |
| CK_TM_TRIAGE_SOURCE_USE | USE_YN은 Y/N, Y이면 DISABLED_DT NULL, N이면 NOT NULL |
| CK_CT_TRIAGE_EVENT_STATUS | STATUS_CD는 정해진 7개 값 |
| CK_CT_TRIAGE_EVENT_TYPE | EVENT_TYPE_CD는 UNHANDLED_EXCEPTION/HTTP_5XX, HTTP_5XX이면 HTTP_STATUS_CD IS NOT NULL이며 500~599의 3자리 숫자. 다른 유형도 값이 있으면 5xx만 허용. 조건부 필수값에 NULL의 UNKNOWN 통과를 허용하지 않음 |
| CK_CT_TRIAGE_EVENT_TRUNCATED | TRUNCATED_YN은 Y/N |
| CK_TH_TRIAGE_EVENT_STATE_TRANSITION | NULL→RECEIVED 또는 아래 6개 전이만 허용 |
| CK_TB_TRIAGE_FINGERPRINT_WINDOW | EXPIRES_DT=COOLDOWN_STARTED_DT+600초, OCCURRENCE_CNT >= 1 |
| CK_TB_TRIAGE_FINGERPRINT_RETAIN | RETAIN_UNTIL_DT >= EXPIRES_DT |
| CK_CT_TRIAGE_ANALYSIS_JOB_ATTEMPT / STATUS | ATTEMPT_CNT는 0~2, 작업은 WAITING/RUNNING/COMPLETED. 실제 이름·추가 선점 제약은 V3 |
| CK_CT_TRIAGE_ANALYSIS_KIND | AI/FALLBACK만 허용. AI는 원인 코드 NULL, FALLBACK은 원인 코드 NOT NULL |
| CK_CT_TRIAGE_ACTION_EXECUTION | 정해진 6개 액션 실행 상태 |
| CK_TH_TRIAGE_ACTION_DECISION_TYPE | APPROVED/REJECTED만 허용 |
| CK_CT_TRIAGE_NOTIFICATION_STATUS | 정해진 4개 알림 상태, ATTEMPT_CNT >= 0 |

명시한 VERSION_CNT에는 각각 CK_<테이블>_VERSION으로 0 이상을 검사합니다. 원인/예외/액션의 세부 스키마·키 해시 길이/hex 형식·문자열 공백·JSON 바이트·마스킹 검사는 서버가 수행합니다.

| 이벤트 전이 | 같은 트랜잭션의 필수 저장 |
| --- | --- |
| 미접수 → RECEIVED | 정제 이벤트·최초 이력(version 0), 출처 활성/범위 확인 |
| RECEIVED → DUPLICATED | 그룹 연결·횟수 +1·중복 이력. 작업/분석/액션/추가 통지 없음 |
| RECEIVED → ANALYZED | 유효한 정상 분석·분석 작업 완료·이벤트 버전/이력 |
| RECEIVED → FALLBACK_COMPLETED | 규칙 폴백·논리 알림 의도·작업 완료·이벤트 버전/이력 |
| ANALYZED → PENDING_APPROVAL | 저장된 제안과 일치하는 액션·알림 의도·이력 |
| PENDING_APPROVAL → APPROVED | 불변 결정 감사·실행 의도 WAITING·버전/이력 |
| PENDING_APPROVAL → REJECTED | 불변 결정 감사·버전/이력, 실행 의도 없음 |

행의 7개 상태 CHECK만으로 과거→현재 전이를 보장하지 않습니다. Service가 현재 상태+VERSION_CNT 조건의 변경 결과 1행을 확인하고 이력을 함께 저장합니다. 표 밖 전이·종료 상태 되돌리기는 금지합니다. 동일 키 재요청은 기존 결과만 반환하고 새 키 재결정/반대 결정은 409입니다. APPROVED는 실행 성공이 아니며 실행 결과·Slack 상태는 따로 관리합니다.

## 수신·중복·연동 해제 트랜잭션

1. 본문 크기/형식·API Key를 확인하고 마스킹·정규화·발생 ID/동일성 해시/지문을 메모리에서 준비합니다. 제외 이벤트는 400, 비활성/출처 범위 위반/인증 실패는 모두 401이며 이벤트를 만들지 않습니다.
2. 짧은 쓰기 트랜잭션에서 TM_TRIAGE_SOURCE를 PK로 잠그고 활성·키 버전·프로젝트/환경을 재확인합니다. 이미 발생 ID가 있으면 보관 기한·해시 버전으로 동일성을 검사하고 기존 결과 또는 409를 반환합니다. 보관 중인 동일 전송에는 최초 시각 검증을 재사용하며 현재 시각 기준 30일 경과만으로 충돌시키지 않습니다. 재요청은 카운트를 늘리지 않습니다.
3. 기존 사건이 없는 새 발생에만 과거 30일/미래 5분 허용 범위를 검사합니다. 삭제된 오래된 사건을 재전송해 새 접수로 되살리지 않습니다. 같은 출처·버전·지문의 활성 그룹을 먼저 조회합니다. 없으면 그룹 생성 후 그룹 FK를 가진 새 대표 이벤트/최초 이력을 만들고 대표를 연결합니다. 있으면 그룹 FK를 가진 새 이벤트/최초 이력을 만들고 DUPLICATED 전이·횟수 +1/이력을 저장합니다. 기존 V1의 미연결 행은 보존하지만 2c 신규 수신은 커밋 시 그룹과 대표가 모두 연결되어야 합니다.
4. 그룹 INSERT → 그룹 FK를 가진 이벤트 INSERT(version 0) → 대표 연결 순서로 순환 참조를 해소합니다. 대표를 잠깐 NULL 허용하는 것으로 기존 NOT NULL 초안을 변경했습니다. MySQL의 지연 FK 검사 부재와 최초 이벤트/이력 버전 0 보존을 위한 선택이며 서비스가 flush 후 대표 존재를 확인합니다. 대표는 같은 출처여야 하고 최초 대표에서 변경하지 않습니다. 두 그룹의 시간 구간 중첩 방지는 출처 잠금 아래에서 수행하므로 시작 시각 유일키만 믿지 않습니다.
5. 커밋 후 RECEIVED 대표만 분석 대상으로 인계합니다. 분석/Slack/외부 변경은 잠금 밖에서 수행합니다. rollback/commit 실패는 503이며 2xx나 FALLBACK_COMPLETED로 위장하지 않습니다.

MVP는 사다리 운영 한 출처이므로 출처 행 1개 직렬화를 선택합니다. 같은 출처의 다른 지문도 잠깐 직렬화되는 비용이 있으며 외부 호출을 포함하지 않습니다. 처리량 문제가 확인되면 별도 지문 잠금 구조를 설계하는 후속 변경으로 진행하고 Redis를 선행 도입하지 않습니다. FOR UPDATE는 실제 트랜잭션에서 사용하고 재시작/동시 접수로 검증합니다. [MySQL 잠금 읽기](https://dev.mysql.com/doc/refman/8.4/en/innodb-locking-reads.html)

해제도 같은 출처 행 잠금으로 USE_YN=N·DISABLED_DT·VERSION_CNT를 갱신합니다. 새 수신·승인/실행 허가와의 순서를 정하고 해제 후 허가를 발급하지 않습니다. 외부 요청과 DB는 원자적 롤백 대상이 아니므로 허가/전송이 이미 끝난 요청의 결과 확인·불명확 기록은 허용하고 자동 재전송하지 않습니다. 기존 데이터와 단일 운영자의 조회/반려 권한을 출처 해제만으로 삭제하지 않습니다.

## 보관·정리와 복구

보관 기간의 기산점은 POLICY의 사건 묶음 마지막 업무 기록입니다. CT_TRIAGE_EVENT.RETAIN_UNTIL_DT는 새 발생/분석 확정/승인 대기 구성/결정/확인된 실행 결과 시각+30일의 최댓값, 그룹의 RETAIN_UNTIL_DT는 소속 이벤트 하한의 최댓값입니다. 연결 이벤트/이력의 조회·재전송·정리는 그룹 하한을 우선하고 DTO retainUntil도 그룹 기한을 반환합니다. 다른 중복 때문에 기존 대표/이력의 자체 하한·상태·버전을 일괄 수정하지 않습니다. 기존 그룹 없는 V1 행은 자체 하한을 유지합니다. 신규 의미 있는 업무 기록과 하한 갱신을 같은 트랜잭션으로 저장합니다. 단순 조회·전송 재요청·Slack 재시도·연동 해제로 하한을 늘리지 않습니다. 600초 EXPIRES_DT와 혼용하지 않습니다.

사건/그룹 기한이 지나면 신규 결정·실행 허가·LLM 선점을 차단합니다. 진행 중 제어 버전을 무효화하고 늦은 응답을 거절하며, 원격 실행 결과를 이미 확인한 경우만 감사 기록으로 반영합니다. 만료 뒤 새 업무를 시작해 보관을 무한 연장하지 않습니다. 정리 주기·배치 크기·실제 백업/복원/운영 실행 권한은 도입 전에 정하고 현재 스케줄러가 있다고 가정하지 않습니다.

후속 정리기는 만료 작업의 실행 버전을 무효화하고 GLOBAL의 해당 작업 참조를 해제한 뒤 알림 → 상태 이력 → 결정 감사 → 액션 → 분석 → 생성 시도 → 분석 작업 → 이벤트의 그룹 FK 해제 → 그룹 삭제 → 이벤트 삭제 순서를 따릅니다. V6 결정 감사의 실제 테스트 정리도 부모 FK 하한을 지키는 이 순서를 따릅니다. 기간별 예산은 현재 기간 통제를 보존하고 참조가 없는 별도 운영 정리 계약 전에는 함께 삭제하지 않습니다. 만료된 사건 묶음만 전용 정리 권한으로 제한 트랜잭션에서 수행합니다. 순환 FK 해제는 정리 트랜잭션 안에서만 허용하고 완료/실패 시 전체 정합성을 확인합니다. 출처 마스터는 해제 상태로 보존합니다. FK 비활성화·전역 삭제·볼륨 삭제를 사용하지 않습니다.

MySQL DDL의 전체 롤백을 가정하지 않습니다. 적용 전 빈 격리 DB와 기존 버전에서의 변경을 각각 확인하고, 부분 적용 실패 시 마이그레이션을 중단합니다. 사다리 운영 데이터로 복구 테스트를 하지 않습니다. 런타임·스키마 변경·만료 정리 계정의 권한을 분리하고 DB 밖 비밀 관리·로그 마스킹·예외 코드 기준을 유지합니다.

## 단계별 검증 기준

다음은 단계별 완료 기준입니다. Task 2a의 물리 제약·Flyway·Hibernate validate·JPA 커밋/롤백·UTC·권한을 검증했습니다. [DB 운영 기록](07-mac-mini-database.md)과 [저장 구현](08-task-2a-persistence.md)을 따르며 2b/2c 검증은 [접수 기록](09-task-2b-intake.md)·[지문 기록](10-task-2c-fingerprint.md)을 따릅니다. 분석/고정 제안 인계의 실제 검증은 [3c](14-task-3c-analysis.md)·[4a](15-task-4a-approval.md)를 따르며 사람의 승인/실행·운영은 아직 검증하지 않았습니다.

| 단계 | 검증 |
| --- | --- |
| 2a | 전용 개발/테스트 MySQL 분리, 빈 DB 마이그레이션/validate, 출처·이벤트·상태 이력의 PK/FK/유일/NOT NULL/CHECK, 실제 커밋/롤백, UTF-8·DATETIME(6) UTC 왕복. 다른 6개 업무 테이블은 아직 생성하지 않음 |
| 2b | 사다리 운영/수집 범위·헤더 키/단일 운영자 경계, UUID 반환과 안정 ID 재전송, 마스킹·크기/필드 경계·413/400/401/409/503, HMAC 회전/본문 충돌 |
| 2c | 제어 Clock의 599.999999초/600초 경계, 동시 동일/다른 지문·동일 전송, 대표/횟수/이력 원자성, 잠금 충돌/재시작, 그룹 보관과 쿨다운의 분리 |
| 3c | 결과/호출 예약 분리, 정상 1회·보정 최대 총 2회·타임아웃/429 즉시 폴백, DB 장애/불명확 뒤 새 생성 없음, 정상/폴백 결과/상태/작업 완료 원자성 |
| 4a~4b | 분석당 액션·이벤트/유형당 알림 1개, 커밋 뒤 전송, Slack 실패가 본 상태/결정을 되돌리지 않음 |
| 5a~5c | 승인/반려 경쟁·동일 키 재요청·다른 키 재결정, 다른 사건 참조 차단, 승인 전/해제 후/보관 만료 후 새 외부 쓰기 0, UNKNOWN 자동 재호출 0 |
| 정리 도입 전 | 늦은 승인 이력의 30일 보관, 키 TTL 만료로 이력 삭제 없음, 해제 후 이력 유지, 순환 FK 정리·만료 경쟁·진행 작업·롤백/격리 백업 복원 |

개발/테스트 호스트·MySQL 패치·수동 V1 적용은 확인했습니다. Flyway와 Task 2a JPA 저장은 도입·검증했고 모델 연결은 3c 기록을 따르며 Slack/실제 후속 액션 제공자는 아직 연결하지 않았습니다. 설계의 검증 완료와 애플리케이션 구현 완료를 구분합니다.
