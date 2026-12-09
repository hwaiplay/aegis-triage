# Task 5b·5c 승인된 GitHub 이슈 실행

사람이 승인한 새 고정 제안 하나를 지정된 GitHub 저장소의 이슈 하나로 인계합니다.
제공자는 GitHub(REST 메타데이터 조회·GraphQL 생성), 동작은 CREATE_ISSUE 한 종류입니다.
임의 URL·코드·셸·PR 생성은 지원하지 않습니다.
Task 5b·5c 구현 검증 당시 기본 실행과 운영 승인 결정은 비활성이었으며, 운영의 기존 이미지·V6·이벤트 9를 변경하지 않았습니다.
이후 운영 V7·새 이미지·bind/issues 적용과 사람의 승인 후 실제 이슈 검증은 [27 운영 GitHub](27-operational-github.md), 이전 AI/Slack 활성화 기록은 [25 운영 AI](25-operational-ai.md)를 따릅니다.

## 고정 제안과 불변 목적지

LLM 출력은 기존 v1 논리 액션 계약을 유지합니다. 서버가 새 제안을 구성할 때만 다음 v2 필드를 더하고
정규 JSON 전체를 SHA-256 해시로 고정합니다. 승인 API는 기존 네 필드만 받으며 목적지·인자를 덮어쓰지 않습니다.

```json
{
  "type": "CREATE_ISSUE",
  "targetRef": "sample-github-issues-v1",
  "parameters": {"title": "정제 오류 확인", "description": "정제 근거만 검토"},
  "snapshotVersion": "2",
  "binding": {
    "provider": "github",
    "destinationId": "sample/issues-test#123",
    "registryRevision": "6a4af842a3e6bea794d89f25dae92dd5b5eaf7d2e357a2e4800dc501f3031bb4"
  }
}
```

destinationId는 정확한 `owner/repository#숫자 저장소 ID`입니다. registryRevision은
`github\nowner/repository#숫자 ID`의 SHA-256입니다. 대상 최초 등록 때 TM_TRIAGE_ACTION_TARGET에 결속을 저장하며,
같은 targetRef의 다른 목적지/리비전 등록을 거절합니다. 런타임은 등록 행을 UPDATE/DELETE할 수 없습니다.
대상을 설정에서 제거해도 등록 행은 보존하며, 변경은 새 targetRef와 새 제안·사람의 승인을 요구합니다.
새 실행 대상과 다른 과거 ANALYZED 제안은 원래 v1 고정본으로 인계합니다. 실행 결속을 덧붙이지 않고
기존 차단 사유·조회·반려 경로를 유지합니다. 같은 ref의 다른 등록 결속은 이 호환 경로로 우회하지 않고 거절합니다.

기존 v1 스냅샷·해시·APPROVED/WAITING·불변 감사는 그대로 조회하고 검증합니다.
v1 승인에는 실행 의도를 만들지 않으며 바인딩을 소급 주입하지 않습니다. 목적지를 철회한 v2도
권한 있는 운영자의 반려는 허용합니다. 이미 완료된 결정 replay는 원래 감사의 actionVersion=1·WAITING을 반환합니다.
현재 실행 결과는 인증된 단건/목록의 action.execution에 따로 제공하며 이벤트 APPROVED를 실행 성공으로 표시하지 않습니다.

인증된 action.execution 조회 예시입니다. WAITING은 requestRef/issueNumber/reasonCode가 null일 수 있습니다.
이슈 번호와 고정 제안의 목적지로 실제 대상을 확인하며 원시 제공자 응답을 반환하지 않습니다.

```json
{
  "executionId": 401,
  "version": 2,
  "status": "SUCCEEDED",
  "reasonCode": "ISSUE_CREATED",
  "issueNumber": 7,
  "updatedAt": "2037-01-01T00:10:02Z",
  "requestRef": "00000000-0000-0000-0000-000000000001"
}
```

제안의 제목·설명은 저장 전에 마스킹·길이·Unicode·제어 문자를 검사하고 GitHub 멘션을 만드는 `@`도 거절합니다.
자동으로 글을 고쳐 사람의 승인 대상과 실제 전송을 다르게 만들지 않습니다. 링크 문자열은 승인된 본문의 데이터이며
서버의 호출 목적지로 사용하지 않습니다. 원문 로그·프롬프트·자격 증명을 이슈에 덧붙이지 않습니다.

신규 AI 응답부터 같은 잔존 `@`/비허용 제어 문자 기준으로 `ACTION_NOT_ALLOWED` 폴백을 적용합니다. 과거 정상 저장 응답의 당시 v1 검증은 유지하며 텍스트만 새 v2 실행 기준에 맞지 않으면 원문 v1 고정본으로 수동 검토에 인계합니다. 이 검토 전용 v1은 공통 판정에 따라 조회 `ACTION_REVIEW_ONLY`, 새 승인 409·반려 허용·Slack 승인/외부 실행 불가 표시를 적용하고 실행 의도는 0입니다. 정상 v1의 기존 결정과 완료 replay 계약은 유지합니다. 불변 등록 결속·알려진 GitHub 키·원문 마스킹/근거/해시 검사는 먼저 통과해야 하며 대상 재매핑·변조·비밀 노출을 v1 호환으로 우회하지 않습니다. 스키마는 V8 그대로이고 이 교정의 운영 배포는 [README 현재 상태](../../README.md#현재-구현과-운영)에서 별도로 구분합니다.

## 승인 커밋 이후 한 번의 실행 허가

1. 기존 5a의 인증·역할·정확 출처 범위·버전·근거·고정 해시 검증을 통과한 새 v2 승인만
   APPROVED·WAITING·감사·상태 이력·실행 의도를 한 트랜잭션에 저장합니다. 반려/v1은 실행 의도 0입니다.
2. 작업자는 출처 → 지문 그룹 → 이벤트 → 분석 → 액션 → 실행 의도 순서로 현재 행을 잠급니다.
   SADARI/prod·출처 활성·현재 승인자/승인 권한·정확 대상/등록 결속·근거/해시·그룹 대표/보관 하한을 다시 확인합니다.
   이전의 그룹 없는 사건은 실행하지 않습니다. 철회/만료/불일치는 외부 쓰기 없이 FAILED로 끝냅니다.
   승인 감사의 actor가 현재 서버 운영자 ID와 다르면 ACTOR_AUTHORITY_REVOKED로 차단합니다.
   토큰 회전은 운영자 ID를 바꾸는 작업이 아니며 동일 주체의 키 회전만으로 기존 승인을 무효화하지 않습니다.
3. 전역 게이트는 동시에 한 실행만 허가하고 결과 정산 뒤 최소 1초를 둡니다. UTC 일별 허가 횟수의
   기본 상한은 10회입니다. 허가 단계에서 +1이며 실제 성공 횟수와 다릅니다. 미래 날짜에만 일별 카운트를 초기화하고
   시계가 저장된 날짜보다 과거로 돌아가면 허가를 거절합니다. 상한 초과는 FAILED이고 자동 재승인/재실행은 없습니다.
4. RUNNING·실행 UUID·lease·버전을 커밋한 다음 DB 잠금 밖에서 GitHub 저장소 메타데이터를 읽습니다.
   정확한 이름·숫자 ID·이슈 활성·미보관/미비활성을 확인한 뒤 같은 응답의 node_id를 검증합니다.
   고정 GraphQL createIssue mutation의 repositoryId에 그 불변 Node ID를 넣어 POST합니다.
   이름으로 다시 목적지를 선택하지 않아 GET 이후 삭제/재생성된 다른 저장소에 쓰지 않습니다.
   query는 서버 상수이며 제목·설명은 variables 데이터입니다.
   설명 끝에는 서버의 고정 형식 `<!-- aegis-triage-execution:UUID -->` 추적 표식만 추가합니다.
5. 허가의 차단 기준은 3번의 DB 커밋입니다. 그 뒤 출처가 해제돼도 이미 허가된 요청의 원격 취소/롤백을
   보장하지 않습니다. 네트워크 전후를 하나의 DB 트랜잭션으로 취급하거나 GET 뒤 원자 철회를 보장한다고 설명하지 않습니다.
6. 결과는 같은 실행 UUID·버전·유효 lease에만 반영합니다. 결과 DB 저장만 최대 2회/50ms 간격으로 재개하고
   외부 POST를 다시 호출하지 않습니다. 프로세스 종료/lease 만료는 UNKNOWN으로 복구하며 늦은 응답은 덮어쓰지 못합니다.

GraphQL HTTP 200·errors 필드 부재·clientMutationId와 반환 repository.id 일치·양수 이슈 번호·
정확한 `https://github.com/등록저장소/issues/번호`를 확인하고 번호만 저장합니다.
원시 응답 URL/본문은 저장·로그·응답으로 전달하지 않습니다. 4xx(429 포함)는 FAILED, 3xx/5xx·타임아웃·연결 단절·
부분 성공/errors·잘못된 GraphQL 응답은 UNKNOWN입니다. 메타데이터 조회 실패/저장소 ID 변경은 POST 전 FAILED입니다.
FAILED/UNKNOWN은 자동 재전송하지 않습니다. clientMutationId는 추적 UUID이며 서버 멱등 키가 아닙니다.
GitHub 생성에는 이 구현이 의존할 멱등 키 계약이 없으므로 정확히 한 번의 외부 효과를 보장하지 않습니다.
인증된 action.execution.requestRef로 UUID를 조회합니다. UNKNOWN은 운영자가 저장소와 추적 표식을 먼저 확인하며
재실행·결과 수동 확정 API는 이번 범위에 없습니다.

Java 21 HttpClient의 HTTP/1.1·리다이렉트 금지·본문 재구독 차단을 사용합니다. 앱의 허가당 POST 본문은 최대 한 번이며,
이것이 TCP 연결 시도 수를 한 번으로 제한한다는 뜻은 아닙니다. 인증은 고정 `https://api.github.com`에만 전달하며
쓰기 endpoint는 `/graphql`입니다.
연결/요청/lease 시간과 응답 16 KiB·깊이/숫자/UTF-8·중복 키/후행 JSON을 제한합니다.

## 설정과 운영 적용 전 조건

| 설정 | 기본값·의미 |
| --- | --- |
| AEGIS_EXECUTION_ENABLED | false. 독립 외부 실행 워커 |
| AEGIS_EXECUTION_TARGET_REF | 빈 값. 새 제안의 영구 불변 논리 대상 |
| AEGIS_GITHUB_REPOSITORY | 빈 값. 정확한 owner/repository |
| AEGIS_GITHUB_REPOSITORY_ID | 0. 저장소의 불변 숫자 ID |
| AEGIS_GITHUB_TOKEN | 빈 값. 전용 비밀. 설정 문자열 표현에 포함하지 않음 |
| AEGIS_EXECUTION_SOURCES | 빈 목록. 정확한 출처. 결정 출처 목록과 교집합만 실행 |
| AEGIS_EXECUTION_DAILY_LIMIT | 10. UTC 일별 생성 허가 최대 100 이내 |
| AEGIS_EXECUTION_CONNECT_TIMEOUT | 3s, 1~10초 |
| AEGIS_EXECUTION_REQUEST_TIMEOUT | 10s, 1~20초. 메타데이터/생성 요청 각각 적용 |
| AEGIS_EXECUTION_CLAIM_LEASE | 30s, 10~120초. 요청 시간 두 배+5초 이상 |

논리 대상·저장소 이름·숫자 ID는 함께 설정해야 합니다. 실행 비활성이어도 이 결속을 설정하면
새 승인 대기만 v2로 만들 수 있습니다. 기존 v1의 변경/재분석은 없습니다. AI targets에도 해당 새 targetRef가 필요합니다.
실행 활성화에는 별도 결정 권한/출처와 전용 GitHub 자격이 필요합니다. `compose.app.yml`은 실행을 false로 고정하며
기존 AI/무료 Slack 모드 전환이 외부 실행을 켜지 않습니다. 운영 실행용 override·키 전달·실제 V7·권한 적용은 별도 검증 후 진행합니다.

실제 후보 `hwaiplay/sadari`는 공개 저장소입니다. 현재 이 문서의 예시는 합성 대상이며 실제 생성 목적지로 자동 등록하지 않습니다.
운영에서는 공개될 제목·설명을 확인하고 해당 저장소에만 Issues 읽기/쓰기와 필요한 Metadata 읽기를 가진
전용 fine-grained token을 사용해야 합니다. 개발자 CLI/커넥터 자격을 서버로 복사하지 않습니다.
토큰은 Git 제외·접근 제한 비밀 파일/환경으로 전달하며 조회 API나 문서에 원문을 넣지 않습니다.

## V7·최소 권한·보관

V1~V6 파일은 변경하지 않습니다. [V7 SQL](../../apps/server/src/main/resources/db/migration/V7__add_approved_issue_execution.sql)은
기존 액션 상태 CHECK를 확장하고 대상 마스터·실행 의도/결과·전역 게이트 3개를 추가합니다.
합계는 업무 15개와 Flyway 이력입니다. 기존 결정 감사는 원래 승인 시점 WAITING/버전 1로 불변이며,
새 실행의 복합 FK는 같은 승인·액션·이벤트·분석 버전·고정 해시와 APPROVED를 결속합니다.
이름은 기존 TB_NOTIFICATION_GATE와 같은 TB_TRIAGE_EXECUTION_GATE·명시 IDX_/PK_/UK_/FK_/CHECK 규칙을 따릅니다.

- 대상 마스터: SELECT/INSERT만. 영구 등록 행은 30일 사건 정리 대상이 아닙니다.
- 실행 의도: SELECT/INSERT, 가변 상태·실행 UUID·lease·정적 오류·이슈 번호·버전·보관·수정 시각 열만 UPDATE.
- 게이트: SELECT와 활성 실행·lease·다음 허가·UTC 일자·횟수·버전 열 UPDATE만.
- 기존 액션은 실행 상태·버전·보관·수정 시각 네 열만 UPDATE. 고정 제안/해시·승인 감사 변경/삭제·DDL은 계속 금지.

CI 적용 순서는 기존 별도 migration 계정의 migrate/validate 후
[런타임 권한](../../.github/mysql/runtime-grants.sql)입니다. 운영에는 운영 전용 DB/계정 이름으로 검토해 적용하고,
런타임에 DDL/삭제 권한을 부여하지 않습니다. 새 앱의 JPA validate에 V7이 필요하며 V7 도입 당시 운영 V6에 그대로 배포하지 않습니다. 이후 V8 실제 상태는 [README](../../README.md#현재-구현과-운영)를 따릅니다.
MySQL DDL의 자동 롤백을 가정하지 않고 부분 적용/이력을 확인합니다. repair/skip으로 검증 실패를 덮지 않습니다.

확인된 실행 결과는 부모 그룹·액션·실행 보관 하한을 결과 시각+30일 이상으로 늘립니다.
그룹 하한이 연결된 분석·결정·알림·상태 이력의 유효 보관 하한입니다. APPROVED 이벤트 상태/버전과
승인 감사는 변경하지 않습니다. 폴링·허가·불명확 복구는 보관을 연장하지 않습니다.
자동 정리는 여전히 미구현이며 도입 시 실행 의도를 결정 감사/액션보다 먼저 정리하고 활성 허가를 다시 검사해야 합니다.

## 검증 상태

2026년 12월 8일 구현자는 기존 Wrapper·Java 21과 소유한 일회용 MySQL에서 다음을 직접 실행했습니다.

| 명령·대상 | 자체 결과 |
| --- | --- |
| `:apps:server:dbMigrate :apps:server:dbValidate` | 명시 IDX가 포함된 최종 V1~V7 신규 적용·검증 exit 0 |
| `:apps:server:test build :apps:server:integrationTest --rerun-tasks` | 중간 대상: 기본 153개·build 통과, MySQL 105개 중 2개 실패·103개 통과. 아래 수정 후 해당 검증을 다시 수행 |
| `:apps:server:test build :apps:server:integrationTest --tests io.aegistriage.triage.web.TriageExecutionIntegrationTests --tests io.aegistriage.triage.web.TriageApprovalIntegrationTests` | 최종 코드: 기본 155개·build·관련 MySQL 33개, 실패/오류/건너뜀 각각 0·exit 0 |

최초 실행 통합의 합성 Bearer 토큰이 기존 32자 하한보다 짧아 401이 발생했습니다. 테스트 토큰만 수정했으며
제품 인증 기준을 낮추지 않았습니다. 전체 MySQL의 두 실패는 추가 실행 조회의 SQL 1개와 테스트 통계의
리플렉션 형변환이었습니다. 액션·실행을 1:1 LEFT JOIN해 기존 5개 쿼리 단언을 유지하고,
테스트의 EntityManagerFactory 주입을 기존 방식으로 맞췄습니다. 새 v2 목록도 2건/10건의 쿼리 수가 일정합니다.

실제 HTTP 승인 → 실제 워커 → 격리 GitHub REST/GraphQL 대역의 본문 한 번·결과 저장을 확인했습니다.
정상/타임아웃/연결 단절·부분 GraphQL/errors·다른 저장소 ID·리다이렉트·응답 상한·비밀 미노출,
v1/v2 고정본/Slack·과거 대상 인계 호환·대상 철회·현재 승인자/역할 회수·일별 한도/날짜 역전,
8개 경쟁 선점·허가/결과 롤백·높은 ID 만료 선행 복구·실제 자식 JVM 허가 커밋 직후 강제 종료/UNKNOWN을 검증했습니다.
V1→V7 승격은 중간 전체 실행에서 이전 v1 WAITING 액션·APPROVED 감사 보존과 신규 실행 의도 0을 확인했습니다.

최종 작은 Java 보완 이후 전체 MySQL 105개를 자체 재실행한 결과로 보고하지 않습니다.
이후 새 별도 DB에서 최종 전체 실행을 직접 수행한 독립 검증 결과는 아래와 구분합니다.
명령·JUnit·로그는 Git 제외 `build/verification/task-5bc-worker/`와 Gradle test-results/reports에 보관합니다.

### 독립 검증 — 2026년 12월 8일

독립 검증자는 Microsoft Java 21.0.11·MySQL 8.4.11의 별도 일회용 주 DB와 빈 승격 DB에서
파일을 수정하지 않고 다음 명령을 직접 실행해 `APPROVE_LOCAL_TASK5BC`로 판정했습니다.

| 실제 명령 | 독립 결과 |
| --- | --- |
| `.\gradlew.bat --no-daemon --console=plain :apps:server:dbMigrate :apps:server:dbValidate --rerun-tasks` | V1~V7 신규 적용·검증, exit 0 |
| `.\gradlew.bat --no-daemon --console=plain :apps:server:test build :apps:server:integrationTest --rerun-tasks` | 기본 155개·MySQL 105개·build, 실패/오류/건너뜀 각각 0·exit 0 |

실제 업무 테이블 15개·195개 컬럼·별도 Flyway 이력 성공 7개를 확인했습니다. 새 IDX 명명·대상 등록의
SELECT/INSERT 전용 권한·실행의 불변 범위/가변 8열·게이트의 가변 6열·기존 액션의 가변 4열·
런타임 스키마 권한 부재·승격 후 이전 v1 WAITING 액션/APPROVED 감사 보존과 신규 실행 의도 0 등
메타데이터 검사 9개가 모두 통과했습니다. 문서 10개·내부 링크 409개·UTF-8/LF도 검사했습니다.

검증 전후 변경 파일 37개와 보호 대상 10개의 바이트는 동일했습니다. 실행 검증 대상 37파일의 경로 키 정렬·
개별 SHA-256 소문자·UTF-8 JSON `separators=(',', ':')` 기준 aggregate는
`ece18a54f4a5c90cfd1ee1159f48be1b7267414730efd25d5cffcbcb9381a0f6`입니다.
독립 빌드 JAR SHA-256은 `f9651eb8c8503819c1051fe164a699dcfb04b04d9df9101a56ae23293caea015`이며
운영에 배포한 JAR 해시가 아닙니다. 결과 반영은 이후 README와 이 문서 두 개만 갱신하며
Java·테스트·SQL·설정은 검증한 바이트를 유지합니다.

독립 명령·JUnit·메타데이터·판정은 Git 제외 `build/verification/task-5bc-review/review-summary.json`과
동일 디렉터리의 실행 기록에 보관합니다. 원격 CI 실행 여부와 운영 활성화는 이 로컬 승인에 포함하지 않습니다.
Task 5b·5c 구현 검증 당시의 운영 V6·기존 이미지/플래그·사다리·유료 AI/Slack에는 이 기능을 적용하거나 호출하지 않았습니다. 이후 실제 운영 적용은 [27 기록](27-operational-github.md), 현재 V8 상태는 [README](../../README.md#현재-구현과-운영)를 따릅니다.
실제 GitHub 이슈·전용 자격 증명·장기 부하·자동 보관 정리·자동 백업은 이번 검증 범위가 아닙니다.

근거: [GitHub CreateIssueInput/createIssue](https://docs.github.com/en/graphql/reference/issues#CreateIssueInput),
[REST node_id의 GraphQL 사용](https://docs.github.com/en/graphql/guides/using-global-node-ids),
[저장소 조회](https://docs.github.com/en/rest/repos/repos#get-a-repository),
[GitHub REST API 버전](https://docs.github.com/en/rest/about-the-rest-api/api-versions).
메타데이터 REST API 버전 헤더는 확인한 `2026-03-10`을 고정합니다. GraphQL mutation은 위 공식 스키마를 따릅니다.
