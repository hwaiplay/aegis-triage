# Task 5a 사람의 승인·반려 결정

저장된 고정 제안을 사람이 명시적으로 승인하거나 반려한 사실만 원자 저장합니다. 승인된 액션은
`WAITING`이지만 외부 실행기는 없으며 실제 이슈 생성·추가 Slack 전송·LLM·사다리 운영 연동·배포는 포함하지 않습니다.
구현자의 검증과 독립 검증 결과는 마지막 절에서 구분합니다.

## 권한과 입력

기존 운영자 Bearer 인증은 그대로 사용합니다. 수집 Webhook 키는 결정 권한이 아닙니다.
추가 서버 설정은 `AEGIS_DECISION_ENABLED=false`, `AEGIS_DECISION_OPERATOR_ID=operator`,
`AEGIS_DECISION_SOURCES` 기본 빈 목록입니다. 활성화에는 정확한 출처 코드 목록이 필요하며 wildcard는 없습니다.
프로젝트 `SADARI`·환경 `prod`·명시 출처를 모두 확인합니다. actor는 서버 설정에서 지정하며 요청으로 받지 않습니다.
operatorId는 보관 중인 감사의 안정된 식별자이므로 토큰 교체 때문에 바꾸지 않습니다.

인증 실패는 401, 결정 역할/출처 권한 부족은 403입니다. 역할과 출처 권한은 본문·재요청 확인보다 먼저 적용합니다.
조회 권한이 있다는 사실만으로 결정할 수 없으며 설정을 끈 기존 local/db 동작은 유지합니다.

| API | 최초 성공 |
| --- | --- |
| `POST /api/v1/triage/events/{eventId}/approvals` | 202, `APPROVED`, 액션 `WAITING` |
| `POST /api/v1/triage/events/{eventId}/rejections` | 200, `REJECTED`, 액션 `NOT_REQUESTED` |

헤더 `Idempotency-Key`는 영숫자·`.`·`_`·`:`·`-` 1~128자이며 단일 헤더가 필수입니다.
압축 없는 UTF-8 application/json만 받으며 전체 본문 8KiB를 넘기면 413입니다.
본문은 다음 네 필드만 허용하고 중복 키·후행 데이터·잘못된 UTF-8/단독 surrogate·추가 필드·잘못된 타입을 400으로 거절합니다.

```json
{
  "expectedVersion": 2,
  "analysisVersion": 1,
  "actionId": 301,
  "reason": "근거와 고정 대상을 확인했습니다."
}
```

expectedVersion은 이벤트 버전이며 0 이상 정수, 나머지 식별/분석 버전은 양의 정수입니다.
reason은 필수 비공백 문자열·1024 코드포인트 이내이고 절단하지 않습니다. 저장 전 기존 민감정보 패턴과
이번 요청의 실제 운영자 토큰을 마스킹하며 마스킹 후에도 같은 길이/UTF-8 기준을 적용합니다.
원문 본문·토큰·재요청 키를 감사/응답/로그에 저장하지 않습니다.

승인 응답 예시입니다. 반려는 status=`REJECTED`, executionStatus=`NOT_REQUESTED`이며 최초부터 200입니다.
같은 요청 replay는 상태 코드 200과 아래에 저장한 같은 응답 필드를 반환합니다.

```json
{
  "eventId": 101,
  "status": "APPROVED",
  "version": 3,
  "analysisVersion": 1,
  "action": {"actionId": 301, "actionVersion": 1, "executionStatus": "WAITING"},
  "decisionId": 401,
  "decidedAt": "2026-12-07T00:00:00Z"
}
```

## 재요청 계약

재요청 키는 SHA-256만 보관하고 actor+키 해시를 사건/출처 전체에서 유일하게 만듭니다.
원본문은 파싱한 네 필드를 고정 순서로 정규 직렬화한 뒤 actor·eventId·요청 경로·결정 종류·
`triage-decision-v1` 도메인과 함께 기존 HMAC-SHA-256 keyring으로 비교합니다.
마스킹 결과가 같은 두 비밀값도 서로 다른 요청으로 판정하며, JSON 속성 순서/공백 차이는 동일한 의미로 처리합니다.

현재 인증/역할/출처 권한과 유효 보관 기한을 확인한 뒤 기존 결정을 조회합니다.
같은 actor/키/사건/경로/원본문은 저장한 결과를 HTTP 200으로 반환하고 이력·보관 기한·버전을 늘리지 않습니다.
다른 사건/경로/원본문, 새 키로 이미 결정된 사건을 다시 결정하는 요청, 오래된 버전·잘못된 상태는 409입니다.
업무 보관 만료 뒤에는 같은 키 replay도 409이며 사건을 되살리지 않습니다.

키 회전 후에도 감사에 저장한 `decision1_{keyId}`의 HMAC 키를 보관하면 200 replay가 가능합니다.
필요한 이전 키가 없으면 검증 불가인 서버 설정 문제로 503을 반환하고 새 결정을 만들지 않습니다.
이 경우를 다른 본문 충돌로 위장하거나 새로운 키로 덮어쓰지 않습니다.

현재 대상 제거/출처 해제는 새 승인을 409로 막지만 권한 있는 사람의 반려는 허용합니다.
당시 등록 대상·원래 분석/근거·고정 스냅샷/해시는 두 결정 모두 재검증하며 제안을 수정하지 않습니다.
기존 완료 요청 replay에는 새 승인용 현재 대상 검사를 다시 실행해 결과를 바꾸지 않습니다.

## 원자 저장·보관·V6

잠금 순서는 출처 → 지문 그룹 → 이벤트 → 분석 → 액션 → 결정입니다.
잠금 전 탐색한 캐시/이전 MySQL RR 스냅샷을 결정에 재사용하지 않고 current read로 재확인합니다.
서로 다른 출처의 동일 actor/키 경쟁도 DB 유일성과 전체 롤백으로 1건만 저장하고 나머지는 안전한 409로 반환합니다.
DB 유일키/교착 충돌 처리에 원문 오류나 비밀을 노출하지 않으며 외부 요청 전체를 자동 재시도하지 않습니다.

이벤트 `APPROVED/REJECTED`, 액션 실행 상태/버전, 불변 결정 감사, 결정 ID와 같은 이벤트/버전을 가리키는
상태 이력은 한 트랜잭션입니다. 승인·반려 모두 액션 버전은 0→1로 한 번만 증가합니다.
동일 마이크로초·이미 더 긴 보관 기한으로 반려 내용이 같아도 낙관적 버전 증가는 보장합니다.
결정 시각+30일과 기존 사건/그룹/액션 하한의 최댓값을 사건·그룹·액션·결정에 반영합니다.
원래 분석/알림·고정 본문은 수정하지 않으며 정리기는 기존 부모 사건/그룹 하한을 우선해야 합니다.
자동 정리 배치는 추가하지 않습니다.

[V6 SQL](../../apps/server/src/main/resources/db/migration/V6__add_operator_action_decisions.sql)은
V1~V5를 보존하고 `TH_TRIAGE_ACTION_DECISION` 17컬럼을 추가합니다. V6 당시 스키마는 12개 업무 테이블·165컬럼입니다.
actor+키 해시·이벤트별 유일성, 결정/사건/분석/고정 액션 해시의 복합 FK와 상태 이력의 결정/사건/버전 FK를 적용합니다.
액션 CHECK는 이 단계의 `NOT_REQUESTED/WAITING`과 버전만 최소 확장합니다.
MySQL DDL 전체는 자동 롤백되지 않으므로 실패 시 부분 적용과 이력을 확인하고 repair/skip을 임의 실행하지 않습니다.

런타임 결정 감사는 SELECT/INSERT만, 액션 UPDATE는 `EXECUTION_STATUS_CD`, `VERSION_CNT`,
`RETAIN_UNTIL_DT`, `LAST_UPDT_DT` 네 열만 허용합니다. 원분석·고정 제안·감사 수정/삭제·DDL 권한은 없습니다.
테스트 정리는 소유 출처의 결정 상태 이력 → 결정 감사 → 기존 알림/액션/분석 순서로 별도 계정에서 처리합니다.

## 검증 상태

2026년 12월 7일 구현자가 JDK 21·기존 Wrapper로 다음 검증을 직접 실행했습니다.

| 명령 | 자체 결과 |
| --- | --- |
| `:apps:server:dbMigrate :apps:server:dbValidate --console=plain` | 새 소유 주 DB V1~V6 적용/검증 exit 0, 별도 승격 DB는 빈 상태 유지 |
| `:apps:server:test :apps:server:build :apps:server:integrationTest --rerun-tasks --console=plain` | 전체 exit 0, 기본 125개·MySQL 82개, 실패/오류/건너뜀 각각 0 |

기존 기본118개에 신규7개, MySQL71개에 결정11개를 더했습니다. 기존 실제 서버 재시작 테스트에도
반려 결정 후 서버를 다시 시작해 같은 HTTP 응답·단일 감사·액션 버전1이 유지되는 검증을 연결했습니다.
승인/반려 경쟁·동일 요청 8개·다른 출처의 같은 전역 키 경쟁·만료/키 회전·키 누락503·동일 시각 반려·
말단 이력 실패의 전체 롤백과 재개·비대기/변조 거절·권한/민감정보·기존 V1→V6 보존/재실행을 확인했습니다.
초기 신규 통합의 만료 fixture는 만료 뒤 요청을 만들면서 GET 404가 먼저 발생했습니다.
만료 전에 요청을 고정하도록 fixture만 수정하고 좁은 재검증과 최종 전체 검증을 통과했습니다.
V6에서 액션 가변4열 권한을 추가하므로 기존 권한 테스트는 버전 UPDATE 거절 대신 고정 해시 UPDATE 거절로 맞췄습니다.

증거는 Gradle 실행 콘솔과 `apps/server/build/test-results/test/`, `apps/server/build/test-results/integrationTest/`,
`apps/server/build/reports/tests/test/`, `apps/server/build/reports/tests/integrationTest/`입니다.
전체 실행 시작부터 소스/테스트/설정/SQL 28파일을 변경하지 않았으며 경로 키 정렬·개별 SHA-256 소문자·
UTF-8 JSON `separators=(',', ':')` 기준 runtime manifest는
`6ab314d595fe07d3fa9db44e99790e7d278299becca75f42412923065ef596c8`입니다.
독립 검증자가 새 주 DB/빈 승격 DB에서 기본125개·build, V1~V6 migrate/validate, MySQL82개를
직접 실행해 각각 exit 0으로 `APPROVE`했습니다. 기본17개 suite·통합7개 suite의 실패/오류/건너뜀은 모두 0입니다.
실제 업무 테이블12개·165컬럼, 양쪽 Flyway 성공6개, 결정 SELECT/INSERT·액션 UPDATE 정확히4열·
알림 UPDATE12열·gate SELECT/UPDATE를 확인했습니다. V1~V5 바이트와 runtime28파일은 검증 전후 불변이며,
전체40파일 manifest `78479b95071fdba36ebb881672b2f46d2656fbed9c69e5e43d43aa897b5e1ece`도 동일했습니다.
이 단락은 독립 검증 후 문서만 갱신한 기록이며 소스/테스트/설정/SQL은 변경하지 않았습니다.

이전 Task 4b의 기본118/통합71 결과와 1건 Slack 연결/사용자 도착 확인은 과거 범위입니다.
Task 5a에서 추가 Slack·유료 AI·외부 업무 실행·운영 사다리 연동·영구 DB 변경·배포는 수행하지 않았습니다.

2026년 12월 7일 후속 정합성 보완에서는 현재 v1 결정/해시·WAITING 저장을 바꾸지 않고,
targetRef 불변 결속과 후속 5b 새 버전 binding·기존 승인 보존/실행 제외 기준을 SPEC/POLICY에 명시했습니다.
알림 표시 보완을 포함한 기본128개·build는 자체 및 독립 검증자가 각각 직접 실행해 exit 0, 실패/오류/건너뜀 0이며 독립 APPROVE를 받았습니다. 독립 검증은 새 회귀3개·기존 runtime28파일/고정 본문 분기 불변과 소스 변경2개 범위도 확인했습니다.
이번에는 DB/저장 분기를 변경하지 않아 MySQL을 재실행하지 않았고 위82개는 이전 Task 5a 검증 기록으로 유지합니다.
명령·구체적인 범위는 [4b 후속 기록](16-task-4b-slack.md#후속-정합성-보완--2026년-12월-7일)을 따릅니다.

2026년 12월 7일 보안 감사 후속 수정에서는 공통 마스킹과 알림 action의 현재 읽기만 보완했습니다.
승인/반려 서비스·결정 감사·권한·스키마는 변경하지 않았으며,
승인·반려 커밋 이후 알림의 사건/액션 버전 일치를 실제 MySQL 회귀로 추가했습니다.
이번 수정은 구현자와 독립 검증자가 각각 관리 임시 복사본·별도 일회용 DB에서 기본131개·build,
V1~V6 migrate/validate·MySQL85개를 직접 실행해 모두 exit 0, 실패/오류/건너뜀 0으로 독립 APPROVE를 받았습니다.
위 128개/82개는 과거 결과로 유지합니다. 실행 시점 전체144파일 manifest
`15b3534829265e252a3419a50ae884d9e39eb9329f704ee882fff49e96bc28f6`는 전후 불변이며,
이후 결과 반영은 README·Task 4b·이 문서 3개만 변경했습니다.
위 결과는 푸시 전 로컬 검증 기록이며, 원격 CI 결과는 해당 커밋의 Actions에서 확인합니다.
이번 검증에서 실제 Slack·유료 AI·외부 액션·운영 DB 변경·배포는 수행하지 않았습니다.
범위와 검증 상태는 [보안 감사 후속 기록](16-task-4b-slack.md#보안-감사-후속-수정--2026년-12월-7일)을 따릅니다.
