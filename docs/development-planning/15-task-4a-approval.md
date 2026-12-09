# Task 4a 승인 대기 구성

이 문서의 10개/128컬럼·PENDING 의도·102/62 검증은 Task 4a 당시 기록입니다. 이후 Task 4b의 V5 Slack 발송·11개/148컬럼과 당시 기본 비활성 검증은 [4b 기록](16-task-4b-slack.md), 현재 운영 활성화와 V8 상태는 [README 현재 상태](../../README.md#현재-구현과-운영)를 따릅니다.

Task 3c가 저장한 정상 `ANALYZED` 분석을 고정 제안과 `PENDING_APPROVAL`로 인계합니다.
사람의 승인 결정이나 외부 쓰기 허가는 발급하지 않습니다. LLM 호출·Slack 전송·승인/반려 API·외부 실행·배포는 없습니다.
기능/상태 기준은 [SPEC](../../SPEC.md), 마스킹·승인 게이트는 [POLICY](../../POLICY.md)를 따릅니다.

## 실행과 고정 제안

별도 큐/작업/lease 테이블을 만들지 않고 `ANALYZED`와 `AI` 분석 행을 내구 대기열로 사용합니다.
한 번에 최대 10개를 ID 순서로 읽고 후보마다 짧은 트랜잭션을 수행합니다. 커서는 처리 실패·만료·잘못된
분석 뒤로도 진행하고 마지막 ID에 도달하면 처음부터 다시 확인합니다. 앞의 잘못된 10개가 다음 정상 건을 막지 않습니다.

저장한 분석과 실제 전달 컨텍스트는 기존 3b 스키마/근거 검증기로 다시 검사합니다. 이 검사는 토큰을 새로
계산하거나 생성 권한을 만드는 과정이 아닙니다. 당시 job 설정의 등록 대상 목록으로 과거 제안의 유효성을
확인하고, 현재 등록 대상/출처 상태는 아래 차단 사유로 구분합니다. 임의로 새 제안을 작성하지 않습니다.

제안은 `CREATE_ISSUE`, 논리 `targetRef`, `parameters.title/description`만 포함합니다. 마스킹 재검사로
저장 제안이 달라지면 안전하지 않은 분석으로 보고 인계를 중단합니다. 정상 제안은 고정된 필드 순서의
JSON을 UTF-8 SHA-256으로 해시합니다. MySQL이 JSON 키/공백을 재정렬해도 조회 시 같은 정규 형식으로
해시를 검증합니다. 원래 분석 결과·provenance·analysisVersion은 변경하지 않습니다.

신규 AI 응답의 잔존 `@`/비허용 제어 문자는 3b에서 즉시 폴백하지만, 과거 정상 저장 응답은 당시 v1 검증으로 읽습니다. 이 과거 제안의 텍스트만 새 v2 실행 기준에 맞지 않으면 원래 v1 스냅샷/해시로 기존 `PENDING_APPROVAL`·`APPROVAL_REQUEST` 인계를 유지합니다. 새 결속을 소급 추가하지 않고 공통 검토 전용 판정으로 조회 `ACTION_REVIEW_ONLY`·새 승인 409·반려 허용·Slack 수동 검토 표시·실행 의도 0을 맞춥니다. 민감정보/알려진 키·해시/근거 훼손·동일 ref 목적지 재매핑은 호환 인계의 사유가 아닙니다.

## 원자성·재시도·보관

잠금 순서는 출처 → 지문 그룹 → 이벤트 → 분석/액션입니다. 실제 8개 동시 검증에서 초기 캐시의 낡은 버전/이전 RR 스냅샷을 확인했습니다. 잠금 전 탐색에 사용한 이벤트는 버리고 잠긴
현재 행을 다시 읽습니다. 이미 `PENDING_APPROVAL`인 경우 액션도 current read로 확인해 MySQL RR의
오래된 스냅샷 때문에 성공한 인계를 누락하지 않습니다. 다음 변경은 한 트랜잭션으로 커밋합니다.

1. 대표·`ANALYZED`·유효 보관 기한·AI 분석/버전과 저장 자료를 다시 확인합니다.
2. 이벤트당 액션 1개를 고정하고 실행 상태는 `NOT_REQUESTED`, 액션 버전은 0으로 둡니다.
3. 이벤트를 `PENDING_APPROVAL`로 바꾸고 flush한 실제 `@Version`으로 상태 이력을 추가합니다.
4. 정상 알림 의도 `APPROVAL_REQUEST/PENDING`, 고정 논리 대상 `operator-review`를 함께 저장합니다.

같은 인계의 재요청·동시 실행·서버 재시작은 기존 액션/이력/알림을 다시 만들지 않습니다. 인계 시각+30일과
기존 이벤트/그룹 하한 중 가장 늦은 값을 이벤트·그룹·액션·정상 알림에 적용합니다. 과거 분석/job/attempt는
변조하지 않으며 사건 정리 시 그룹/이벤트 하한을 우선하는 기존 정책을 유지합니다. 조회와 재인계는 기한을 늘리지 않습니다.

DB 실패는 마지막 `ANALYZED` 커밋을 보존합니다. 같은 후보의 DB 작업만 최대 2회·50ms 간격으로
재시도하며 인터럽트 시 중단합니다. 실패/잘못된 분석/만료 후보는 정적 사유와 eventId만 경고하고
프로세스 안에서 5분 동안 재시도를 미룹니다. 이 제한 캐시는 최대 1024개이며 재시작 시 초기화됩니다.
이는 영속 실패 횟수나 작업 큐가 아니며, 재시작 뒤에도 DB 잠금·유일키·원자성이 중복 생성을 막습니다.

## 설정과 조회

| 설정 | 기본값·의미 |
| --- | --- |
| `AEGIS_APPROVAL_ENABLED` | `false`. `db`에서 명시적으로 켜면 저장 분석을 승인 대기로 인계 |
| `AEGIS_APPROVAL_POLL_DELAY` | `5s`. 1초~1분, 밀리초 정밀도 |
| `AEGIS_AI_TARGETS` | 현재 논리 허용 대상 목록을 재사용. 빈 목록도 전체 허용으로 해석하지 않음 |

승인 대기 구성은 `AEGIS_AI_ENABLED`와 독립입니다. AI 비활성·API key 없음에도 저장 분석을 인계할 수
있고, 이 때문에 AI를 켜거나 제공자 키를 요구하지 않습니다. 기본 `local`은 DB 없이 시작하며 기존 AI 기본 비활성도 유지합니다.

기존 인증된 `GET /api/v1/triage/events/{id}`와 목록의 `action`은 actionId/actionVersion,
analysisId/analysisVersion, proposal, actionHash, executionStatus, blockReason, retainUntil을 반환합니다.
`notification`은 notificationId/kind/status/targetRef/retainUntil의 논리 의도이며 Slack 전달 성공이 아닙니다.
기존 폴백 알림 의도도 안전한 조회 대상이고 폴백에 새 액션/정상 알림을 만들지 않습니다. 목록은 액션과 알림을 각각 배치 조회합니다.

현재 출처 해제는 `SOURCE_DISABLED`, 대상 제거/빈 목록은 `TARGET_NOT_ALLOWED`로 표시합니다.
고정본 훼손·마스킹 변경·해시 불일치는 proposal을 숨기고 `STORED_ACTION_INVALID`로 차단합니다.
이 표시가 사람의 승인이나 실행 허가를 뜻하지 않습니다. 만료된 사건 조회는 기존 404 계약을 유지합니다.

## V4와 운영 경계

[V4 SQL](../../apps/server/src/main/resources/db/migration/V4__add_approval_action_snapshots.sql)은 기존
V1~V3를 보존하고 `CT_TRIAGE_ACTION` 1개·12컬럼을 추가합니다. V4 당시 업무 테이블은 10개·128컬럼입니다.
분석의 사건/버전 유일키와 액션의 복합 FK로 다른 사건/버전 연결을 거절합니다. 알림에도 사건 복합 FK를
추가하고 기존 FALLBACK CHECK를 APPROVAL_REQUEST까지 확장합니다. 원래 단일 분석 FK는 유지하며
추가 복합 FK/인덱스의 `_EVENT` 접미사는 같은 부모를 참조하는 사건 범위 제약을 구분합니다.
액션의 runtime 권한은 SELECT/INSERT뿐이며 UPDATE/DELETE/DDL을 부여하지 않습니다.

MySQL의 DDL은 이 마이그레이션 전체가 하나의 트랜잭션으로 롤백되지 않습니다. 실패 시 적용된 문장과
이력부터 확인하고 검증된 이전 상태를 복구해야 합니다. `repair`나 버전 건너뛰기만으로 완료 처리하지 않습니다.
첫 일회용 검증에서 같은 ALTER의 FK DROP/동일 이름 ADD가 1826으로 거절되는 것을 확인했습니다.
기존 FK를 유지하고 새 사건 범위 FK를 추가하도록 보완한 뒤 작업 소유 실패 DB 쌍을 폐기하고 새 DB에서
V1~V4 적용/validate를 확인했습니다. 영구 개발/테스트 DB·사다리 자원에는 V3/V4를 적용하지 않았습니다.

## 구현·검증 기록

주요 구현은 `TriageApprovalPersistence`, `TriageAction`, `web/TriageApprovalSnapshot`,
`web/TriageApprovalWorker`, `web/TriageApprovalConfiguration/Settings`, 이벤트·이력/조회 연결입니다.
알림은 V3의 기존 모델을 확장해 사용합니다. 별도 제공자 SDK·의존성·실행기 추상화를 추가하지 않았습니다.

구현자는 JDK 21에서 `:apps:server:test :apps:server:build :apps:server:integrationTest`를 실행해
기본 102개(기존 96개+신규 6개)·MySQL 62개(기존 53개+신규 9개)를 실패/오류/건너뜀 0,
전체 종료 코드 0으로 확인했습니다. 새 primary의 V1~V4 migrate/validate와 별도 빈 upgrade DB의
V1→V2→V3→V4 자료 보존/재실행도 통과했습니다. 기본 JUnit/Gradle 산출물과 실행 콘솔을 근거로 하며
별도 감사 도구·보고서를 추가하지 않았습니다. 테스트 종료 뒤 Java 줄 길이/SQL 공백과 LF만 정리했습니다.
자체 검증 뒤 최종 파일을 동결해 독립 검증에 인계했으며, 자체 결과와 아래 독립 판정을 구분합니다.
이전 [3c 기록](14-task-3c-analysis.md)은 그 단계의 결과로 보존합니다.

V4의 사건 복합 FK가 다른 사건의 분석을 참조하는 테스트 fixture를 차단하므로, 기존 3c 알림 말단 실패
검증은 실제 트랜잭션의 EntityManager를 테스트용 delegate로 감싸 알림 persist만 실패시키는 방식으로
조정했습니다. 원래 analysis/event/history/job의 롤백/재개 단언은 유지하고 실제 코드에 실패용
분기·DB trigger 권한을 추가하지 않았습니다.

검증은 고정 제안/해시/버전·8개 동시 인계·세 삽입 지점 롤백/재개·실서버 재시작/현재 대상 제거·AI/키 없음·
잘못된 선두 후보 통과·해제/만료·조회 인증/마스킹·고정 쿼리 수·UTC/30일·V3→V4 보존을 대상으로 합니다.
실제 LLM/Slack·사람의 승인 API·외부 액션·사다리 수집·공개 배포는 실행하지 않습니다.

### 독립 검증 완료

2026년 12월 7일 검증 담당이 새 격리 DB에서 직접 실행해 `APPROVE`로 판정했습니다.
JDK 21 기본 102개·MySQL 62개 모두 실패/오류/건너뜀 0이며 다음 명령의 종료 코드는 각각 0입니다.

| 직접 실행한 Gradle 태스크·옵션 | 확인 범위 |
| --- | --- |
| `:apps:server:test :apps:server:build --rerun-tasks --console=plain` | 최종 기본 102개와 빌드 |
| `:apps:server:dbMigrate :apps:server:dbValidate` | 새 primary의 V1~V4 적용·정합성 검증 |
| `:apps:server:integrationTest` | 별도 빈 upgrade DB의 V1→V2→V3→V4 자료 보존/재실행을 포함한 62개 |

실제 메타데이터 10개 테이블·128컬럼과 runtime 10개 테이블의 최소 권한도 확인했습니다.
고정 액션은 SELECT/INSERT만 허용하며 UPDATE/DELETE/DDL 권한을 추가하지 않았습니다.
검증 대상은 동결한 36개 파일의 canonical manifest SHA-256
`24cd30f7f04bef36d324bc2e8ce9d19b5c106f7c9cb15fe2f69aaaacd3d6956a`입니다.
그 뒤 코드·테스트·설정은 그대로 두고 README/SPEC/POLICY의 현재 표기와 이 검증 기록만 정리했습니다.
이 문서 변경은 runtime 검증을 새로 실행한 것으로 합산하지 않으며 최종 커밋은 해당 검증 대상과 연결합니다.

실제 유료 AI·모델 진단 품질, Slack 전송, 승인/반려 결정·외부 실행, 사다리 운영 수집·공개 배포는
검증하지 않았습니다. 영구 개발/테스트 DB에 V3/V4를 적용하지 않았으며 일회용 격리 DB 결과와 구분합니다.
