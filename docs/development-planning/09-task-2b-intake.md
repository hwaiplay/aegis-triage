# Task 2b 인증·정제 접수 및 조회

기준일: 2026년 12월 6일. 구현 범위는 인증·입력 제한·마스킹·동일 전송 멱등성·RECEIVED 접수/조회입니다. 사다리 운영 수집기의 실제 연결·운영 키 등록·공개 배포는 하지 않았습니다.

## 기존 저장 기반과 경계

- apps/server, io.aegistriage.triage.web에 HTTP 경계를 추가했습니다. 기존 TM_TRIAGE_SOURCE·CT_TRIAGE_EVENT·TH_TRIAGE_EVENT_STATE와 Entity/Repository를 재사용합니다.
- 적용한 Flyway V1·업무 테이블 3개·39개 컬럼은 바꾸지 않았습니다. DB 명명·명시적 매핑·OSIV=false·ddl-auto=validate·UTC DATETIME(6)을 유지합니다.
- db에서만 API와 인증 필터를 활성화합니다. 기본 local은 DB·접수/조회 API 없이 시작합니다. local과 db의 동시 활성화는 시작 실패입니다.
- 새 접수는 출처 행을 잠그고 현재 키·활성 여부·출처 범위를 재검사한 뒤 이벤트와 최초 상태 이력을 한 트랜잭션으로 저장합니다. 이력 저장 실패도 이벤트를 롤백하고 503을 반환합니다.
- 출처 잠금은 동일 발생 ID의 동시 전송과 연동 해제를 직렬화하는 용도입니다. Fingerprint 생성·그룹·쿨다운·횟수 집계는 구현하지 않았습니다. 다른 발생 ID는 같은 오류라도 각각 RECEIVED이며 TRIAGE_FINGERPRINT_SN은 NULL입니다.

## 인증과 필수 설정

웹훅은 X-Aegis-Webhook-Key 하나만 받습니다. 키 형식은 독립적으로 생성한 32바이트 난수의 소문자 hex 64자이며 TM_TRIAGE_SOURCE에는 SHA-256 해시만 등록합니다. 평문 키는 생산자와 안전한 비밀 저장소에서 관리하며 저장소·명령 인자·로그에 넣지 않습니다. 운영 출처를 자동 생성하거나 기본 키를 제공하지 않습니다.

누락·공백·형식 오류·중복 헤더·미등록/폐기 키·비활성/해제 출처·source/service/environment 불일치는 모두 401/TRIAGE_UNAUTHORIZED입니다. DB 조회는 필요할 수 있지만 DML·이벤트/이력 생성·후속 작업은 없습니다. 형식이 유효한 키도 저장 트랜잭션 안에서 다시 검증하므로 인증 후 해제/회전된 키를 사용할 수 없습니다.

GET은 별도 단일 운영자의 Authorization: Bearer 자격 증명을 요구합니다. 운영 토큰도 별도 32바이트 이상 난수로 생성한 32~128자 base64url 문자열을 사용하고 서버에는 SHA-256 해시만 주입합니다. 수집 키·세션 쿠키·URL 토큰으로 조회하지 않습니다. 현재 범위는 SADARI/prod이며 보관 중인 해제 출처 기록은 조회할 수 있습니다. 존재하지 않거나 보관 만료된 이벤트는 404입니다. 운영 네트워크의 Tailscale·TLS·프록시 노출 검증은 배포 단계에 남아 있습니다.

기존 AEGIS_DB_URL·AEGIS_DB_USERNAME·AEGIS_DB_PASSWORD 외에 아래 설정이 db 시작에 필요합니다. 표의 값은 이름/형식 안내이며 실제 비밀값이 아닙니다. Spring Boot의 환경 변수 매핑에서 속성의 하이픈은 제거됩니다.

| 환경 변수 | 용도 |
| --- | --- |
| AEGIS_TRIAGE_OPERATORTOKENHASH | 운영자 Bearer 토큰의 소문자 SHA-256 hex 64자 |
| AEGIS_TRIAGE_ACTIVEKEYID | 활성 본문 HMAC 키 ID. 소문자 영숫자 1~8자, 예: k1 |
| AEGIS_TRIAGE_PAYLOADKEYS_K1 | k1용 독립적인 HMAC 난수 키의 hex 64자 |
| AEGIS_TRIAGE_PAYLOADKEYS_K2 등 | 회전 시 추가하는 키. 최대 8개 버전을 유지하며 사용 중인 이전 버전을 제거하지 않음 |
| AEGIS_TRIAGE_ALLOWEDROUTES_0 등 | 선택. 요청에 route를 보내려면 등록할 상대 라우트 템플릿. 예: /api/items/{id} |

인증 필수값 누락·잘못된 키 형식·활성 키 미등록은 기본값으로 우회하지 않고 시작을 거부합니다. @ConfigurationProperties·@Validated·Jakarta Validation을 사용하며 비밀값의 형식 오류는 거절 원문을 포함하지 않는 생성자 검증으로 먼저 차단합니다. 수집 키·운영자 토큰·HMAC 키는 서로 재사용하지 않습니다.

## HTTP 계약

| 요청 | 결과 |
| --- | --- |
| POST /api/v1/triage/events | 새 접수 202, Location에 조회 경로. RECEIVED·version=0·replayed=false |
| 같은 출처/발생 ID와 같은 의미 본문 재전송 | 200·replayed=true, 기존 ID·현재 상태·버전·보관 기한 유지, 이벤트/이력 추가 없음 |
| 같은 발생 ID와 다른 의미 본문 | 409, 마스킹 뒤 동일하게 보이는 비밀값 차이도 충돌 |
| GET /api/v1/triage/events/{eventId} | 인증된 운영자에게 200, 정제 payload와 식별/상태/시각/잘림 여부 반환 |
| GET /api/v1/triage/events?status=RECEIVED&size=20 | ID 내림차순 목록. size 기본 20, 허용 1~100 |
| GET /api/v1/triage/events?size=20&beforeEventId=123 | 123 미만 ID의 다음 페이지. items·nextCursor·hasNext. 마지막 페이지 nextCursor=NULL |

전달했다면 모든 선택 필드를 검증합니다. 목록의 status는 기존 7개 enum 중 하나이며 beforeEventId는 양수입니다. 중복/미허용 쿼리 파라미터도 400입니다. 단건 조회와 POST에는 쿼리 파라미터를 받지 않습니다.

Task 2b의 조회 응답에는 안전한 payload를 포함하고 duplicateOfEventId·occurrenceCount·analysis·action·notification은 NULL입니다. 아직 없는 그룹/분석/승인/알림을 생성하거나 횟수 1을 확정하지 않습니다. Entity·자격 증명 해시·본문 HMAC은 반환하지 않습니다.

오류는 필터와 Controller 모두 application/problem+json이며 type·title·status·detail·instance·code·requestId를 제공합니다. requestId는 서버 UUID이고 instance는 고정 API 경로입니다. 거절한 값·원본 URL/쿼리·헤더·JSON 파서/SQL 예외는 포함하지 않습니다. 400/401/404/405/409/413/415/503/500을 구분하고 인증 실패를 성공으로 바꾸지 않습니다. 응답은 Cache-Control: no-store이며 인증 세션 쿠키를 만들지 않습니다.

## 입력·마스킹·저장 계약

SPEC 6.1의 필드 화이트리스트를 따릅니다. 알 수 없는 필드·상태/권한 주입·중복 JSON 키·후행 JSON·잘못된 UTF-8·짝 없는 surrogate·깊이 10 초과·타입 강제 변환·필수값/시간/수집 범위 위반은 400입니다. HTTP JSON 본문은 Content-Length와 실제 스트림 모두 검사해 262144바이트 초과를 413으로 거절합니다. Content-Length 없는 chunked 전송도 같은 상한을 적용합니다. UTF-8 application/json만 받고 압축 본문은 415입니다. 인증 실패 요청은 본문 파싱 전에 차단합니다.

식별자/코드·예외 클래스·HTTP 위치는 절단하지 않습니다. source/service/environment 32/64/16자, 예외 클래스 256자, 발생/요청/멱등 ID 128 ASCII자, traceId 32자리 소문자 hex입니다. ID에는 영숫자로 시작하는 영숫자·점·밑줄·콜론·하이픈만 허용하고 탐지된 PII/비밀값은 거절합니다. source/service/environment는 영숫자·점·밑줄·하이픈으로 구성한 등록 코드입니다.

exception.message 4096 코드 포인트, 상위 스택 50줄/줄당 512 코드 포인트, 직전 60초 로그 20개/메시지당 1024 코드 포인트를 기본 상한으로 합니다. 범위 밖 직전 로그·초과 항목은 제외하고 TRUNCATED_YN=Y로 기록합니다. 모든 제공 항목의 타입은 제외 전에 검사합니다. 로그는 입력 순서에서 유효한 상위 항목을 남깁니다. 예외 없는 HTTP_5XX는 httpStatus와 requestContext.method/등록 route가 필수이며 예외를 꾸며내지 않습니다.

중첩 진단 정보는 선택 metadata 객체로만 받습니다. JSON 깊이 10과 전체 256노드, 키 64 ASCII자 상한 위반은 400입니다. 숫자는 signed 64비트 정수 또는 유한 double의 문자열 왕복으로 값을 유지할 수 있는 소수만 허용하며 범위/정밀도 위반은 400입니다. 마스킹 후 객체당 상위 32키·배열당 20항목·문자열당 1024 코드 포인트로 줄이며 metadata의 정제 JSON이 8 KiB를 넘으면 객체 전체를 제외합니다. 이 경우도 잘림으로 기록합니다. 전체 headers·cookies·환경 변수·요청 본문 덤프를 허용하는 필드가 아닙니다.

중첩 객체/배열의 민감 키는 대소문자·밑줄·하이픈·camelCase를 정규화해 값 전체를 ***로 바꿉니다. 메시지/스택/로그/metadata에는 비밀번호·토큰/키 대입, Bearer/Basic, 인증/쿠키 헤더 문자열, 토큰 쿼리 파라미터(인코딩 포함), JWT·주요 키 접두사·이메일·국내/국제 전화번호·주민번호·URL 사용자 정보와 현재 웹훅 키를 마스킹합니다. 마스킹 후 코드 포인트로 절단하므로 한글/이모지 surrogate를 분리하지 않습니다.

정제 JSON은 MySQL JSON 표시 시 구분 공백을 위한 여유 바이트까지 고려해 UTF-8 최대 65536바이트를 지킵니다. 로그 → 하위 프레임(필수 1개 유지) → 메시지 순서로 줄이며 필수 정보를 유지할 수 없으면 400입니다. 원문은 제한된 메모리 안에서만 검증/HMAC 계산하고 DB·파일·로그·작업 큐에 저장하지 않습니다. 애플리케이션 로그에는 서버 requestId·eventId·정적 결과 코드만 남깁니다. HTTP 상세/SQL/바인딩/SQL 예외 원문 로깅도 비활성화했습니다.

명시적 키와 알려진 문자열 패턴을 검증하는 마스킹이며, 의미를 알 수 없는 임의의 무표식 비밀값까지 판별하는 DLP 기능은 아닙니다. 생산자도 비밀 없는 식별자와 허용 진단 데이터만 전송해야 합니다.

## 전송 ID·HMAC·보관

발생 ID 우선순위는 sourceEventId → requestContext.requestId → Idempotency-Key → 서버 UUID입니다. 낮은 우선순위라도 제공한 ID는 검증합니다. 서버 UUID를 sourceEventId로 돌려보내면 동일 전송으로 재사용할 수 있습니다. 최초 응답을 잃고 안정 ID도 없으면 동일 전송의 완전한 식별은 불가능합니다.

의미 본문은 sourceEventId를 제외하고 JSON 객체 키 순서를 재귀 정렬하며 occurredAt을 UTC로 정규화합니다. 제한 메모리의 원문에서 HMAC-SHA-256을 계산해 절단/마스킹으로 가려진 차이도 감지합니다. json1_{키ID} 버전과 해시만 저장합니다. 키 회전 후 기존 버전의 HMAC 키로 비교하고, 보관 중인 버전의 키가 누락되면 503으로 실패하며 새 이벤트로 바꾸지 않습니다.

새 발생은 서버 기준 30일 이전/5분 이후를 거절합니다. 기존 전송은 원래 검증/상태를 재사용하되 보관 만료 이벤트는 404입니다. 최초 보관 기한은 receivedAt+30일이며 조회·재전송·해제는 기한을 늘리지 않습니다. 2c 이후 사건 묶음의 마지막 업무 기록에 따른 갱신과 삭제 배치는 아직 없습니다.

입력 한도는 aegis.triage.limits의 DataSize·Duration·정수 설정으로 묶었습니다. body-size=256KB, stored-size=64KB, message-length=4096, stack-frames=50, frame-length=512, log-count=20, log-length=1024, log-window=60s, max-event-age=30d, future-tolerance=5m가 기본값입니다. 양수와 문서 상한 이하만 허용하며 한도를 키워 정책을 우회할 수 없습니다. 더 낮게 바꾸면 그 값에 맞춰 거절/절단됩니다. JSON 깊이·허용 필드/타입·식별 길이·metadata 구조는 고정 입력 계약입니다.

## 검증과 후속 범위

기본 test는 기존 시작 1·변환 2와 Task 2b 마스킹/파싱/설정 테스트를 포함합니다. MySQL integrationTest는 기존 영속성 6개와 RANDOM_PORT 실제 HTTP 테스트를 별도로 실행합니다. 기본 18개(시작 1·변환 2·마스킹 4·파싱 7·설정 4), MySQL 통합 21개(영속성 6·실제 HTTP 15)를 검증합니다.

| 검증 대상 | 확인 내용 |
| --- | --- |
| 인증 | 키 누락/공백/형식/중복/미등록/비활성/범위 불일치 401, 테이블 행 수 불변, 운영자 인증 분리 |
| 저장/로그/응답 | 중첩 객체/배열·키 변형·쿼리/Bearer/Basic/PII 마스킹, 원본 키·합성 비밀값의 DB/응답/예외 로그 비출력 |
| 입력 경계 | 256 KiB 정확 경계와 1바이트 초과, chunked 요청, 한글/이모지 코드 포인트와 실제 MySQL UTF-8 저장 예산 |
| JSON/설정 | 중복 키·후행 값·깊이·잘못된 UTF-8/surrogate·필드 타입/ID/라우트, 설정 누락/상한/동시 프로필과 실제 환경 변수 이름 |
| 전송 멱등성 | 객체 순서/UTC 정규화, 마스킹으로 가려지는 본문 차이 409, 서버 UUID 재사용, 동시 전송 202 1회+200 3회 |
| 조회/복구 | 커서/상태/크기 제한·만료/해제 출처·종료 상태 유지, 이전 HMAC 버전·키 누락 503, 이력 실패 시 이벤트 롤백 |
| 스키마/정리 | V1 migrate/validate 및 기존 DDL 대조, 합성 행/임시 DB 권한/SSH 터널 정리. 기존 개발/테스트 DB 변경 없음 |

```powershell
.\gradlew.bat :apps:server:test
.\gradlew.bat :apps:server:integrationTest
.\gradlew.bat :apps:server:build
```

Task 2b 당시 integrationTest의 DB 환경 변수 5개와 최소 권한/정리 계정 구분은 [Task 2a](08-task-2a-persistence.md)를 따릅니다. 인증·HMAC·운영자 토큰은 테스트 전용 합성 값으로 동적 주입하며 운영 키를 읽지 않습니다. 실제 HTTP 요청의 변경을 테스트 트랜잭션 롤백에 맡기지 않고 해당 테스트가 만든 출처 ID의 행만 정리합니다.

이번 검증은 Mac mini MySQL 8.4.11에 새 임시 테스트 스키마를 만들어 V1 migrate/validate·기존 개발/테스트 SHOW CREATE TABLE 대조 후 수행합니다. 기존 개발/테스트 스키마·업무 행을 변경하지 않고 작업 소유 임시 스키마/권한·SSH 터널을 정리합니다.

Task 2c의 지문·600초 쿨다운·발생 횟수, Task 3~5의 LLM·폴백·Slack·승인/실행 서비스·상태 전이와 30일 삭제 배치·실제 사다리 연동·운영 배포는 후속 범위입니다. 이를 호출하는 빈 작업기나 가짜 완료 상태도 추가하지 않았습니다.

## Task 2c 이후 적용 사항

사다리의 기본 비활성 생산자 추가와 DB 없는 실제 수신 파서 계약 테스트는 [수집기 기록](18-sadari-collector.md)을 따릅니다. 아래의 최초 Task 2b 검증과 운영 출처/키 등록·실제 연결/배포를 구분합니다.

위 테스트 수·3개 테이블/39개 컬럼·NULL 그룹 응답은 해당 Task 완료 당시 기록입니다. [Task 2c 구현](10-task-2c-fingerprint.md)에서 V1을 유지한 채 V2 지문 그룹을 추가했고 Task 2c 당시에는 4개 업무 테이블·51개 컬럼이었습니다. 이후 현재 스키마/환경별 적용은 [README](../../README.md#현재-구현과-운영)를 따릅니다. fp1·600초·200/202/409·그룹 횟수/보관·동시성/재시작 검증과 기본 26개·MySQL 32개·build 결과는 2c 기록을 따릅니다. 새 발생의 동일 지문은 200/DUPLICATED이며 기존 HMAC 재전송/충돌 계약은 유지합니다.

Task 2c 당시 integrationTest의 필수 변수는 6개였습니다. 현재는 [build.gradle](../../apps/server/build.gradle)의 8개를 준비하며 정리 전용 AEGIS_TEST_CLEANUP_DB_USERNAME/PASSWORD와 [격리 권한](../../.github/mysql/retention-grants.sql)을 포함합니다. 승격 DB는 주 테스트 DB와 다른 빈 일회용 aegis_triage_test_<소문자/숫자> 스키마로 준비하며 같은 테스트 마이그레이션 계정에 접근 권한이 필요합니다. 반복 실행 전 새 빈 승격 스키마를 준비하고 작업 소유 자원만 정리합니다. 기본 build에는 integrationTest가 포함되지 않습니다.
