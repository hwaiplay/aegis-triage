# Task 3c AI 호출·비용 가드·분석 결과 확정

이후 추가한 명시적 무료 폴백 모드와 운영 Slack 활성화는 [23 기록](23-operational-slack.md)을 따릅니다. 아래의 실제 AI 호출·대역 검증 기록과 구분하며 기존 `Snapshot`/DB 스키마는 유지합니다.

Task 3a의 정제 컨텍스트와 Task 3b의 검증·폴백 판정을 실제 분석 작업에 연결합니다. 정상 결과는 `ANALYZED`, 실패 결과는 `FALLBACK_COMPLETED`까지 저장합니다. Slack 전송·승인 대기 구성·승인/실행·사다리 운영 연동·공개 배포는 포함하지 않습니다.

이 문서는 구현 인계와 검증 기록입니다. 실행 결과는 마지막 절에 기록하며, 설계값만으로 제공자 실연결이나 MySQL 검증 완료를 주장하지 않습니다.

이 문서의 action/notification NULL·9개 테이블 설명은 Task 3c 당시 범위입니다. 이후 고정 액션·승인 대기와
알림 의도 조회를 추가한 V4 계약은 [Task 4a](15-task-4a-approval.md), 이후 V5 발송 상태/조회는 [Task 4b](16-task-4b-slack.md)를 우선합니다.

## 제공자와 비용 기준

사용자는 OpenAI의 경량/실속 모델과 설정 가능한 월 USD 10 상한을 지정했습니다. 2026년 12월 7일 공식 문서를 확인해 `gpt-6-luna`를 기본 모델로 선택합니다. 기본 제공자는 OpenAI이며 다른 제공자의 어댑터를 미리 만들지 않습니다.

| 항목 | 기본 기준 |
| --- | --- |
| API | Responses API, 고정된 `https://api.openai.com/v1` 목적지 |
| 모델 | `gpt-6-luna`, 추론 effort `none` |
| 요금 기준 | Standard 입력 USD 0.10 / 출력 USD 0.50, 각각 100만 토큰당 |
| 월 비용 | UTC 달력 월 USD 10, 설정 가능 |
| 일 비용 / 생성 횟수 | UTC 달력 일 USD 1 / 100회, 구현 기본값이며 최초·보정 생성 모두 포함 |
| 입력 / 출력 | 전체 입력 최대 4096 / 출력 최대 1024 토큰 |
| 동시 실행 허가 | 전체 실행기에서 1개, DB의 고정 제어 행으로 선점 직렬화 |
| 활성화 | 기본 비활성. `db`에서 명시적으로 활성화하고 필수 비밀·설정 검증을 통과해야 실행 |

단가는 확인일의 공식 Standard 기준입니다. 모델이나 요금이 바뀌면 검증한 단가·호환 요청 설정도 함께 변경해야 합니다. 이 서버의 가드는 이 서버가 예약한 호출에 적용되며 같은 OpenAI 계정의 다른 앱 사용액·세금·환율까지 제한하지 않습니다. 운영 계정/프로젝트를 분리하고 제공자의 사용량도 대조해야 합니다.

요청은 `service_tier=default`로 Standard를 고정합니다. 새 모델의 암묵적 캐시 쓰기는 입력 단가보다 비쌀 수 있으므로 `prompt_cache_options.mode=explicit`과 명시적 breakpoint 없음으로 캐시를 사용하지 않습니다. 도구·파일·웹 검색·백그라운드 생성은 사용하지 않습니다. `store=false`로 제공자 응답 저장을 요청하지 않으며, 이를 제공자의 모든 보관을 없앤다는 의미로 설명하지 않습니다.

동시성 한도는 서버의 실행 허가에 대한 제한입니다. 타임아웃 뒤 제공자 내부 처리가 실제 취소됐다고 보장하지 않습니다. 불명확 요청은 다시 생성하지 않고 최대 예약 금액을 보수적으로 유지합니다.

별도 메모리 작업 대기열을 만들지 않고 한 번에 작업 하나만 실행합니다. 기존 미등록 작업 보완 조회는 최대 10개이며 호출량은 모든 출처가 전역 일 한도를 공유합니다. 영속 사건/백로그의 총 저장량, 공개 수신 속도 제한과 30일 정리 배치는 운영 노출 전 준비 범위이며 이 Task의 생성 호출 상한과 구분합니다.

## JSON 계약과 정확한 토큰 검사

기존 v1 스키마는 근거 필드와 `recommendations` 생략을 허용합니다. 모든 속성을 필수로 요구하는 제공자 strict 스키마의 부분집합에 맞추려고 기존 계약을 바꾸지 않습니다. Responses의 `text.format={"type":"json_object"}`와 고정 프롬프트의 v1 스키마를 사용하고, Task 3b가 구조·실제 근거·허용 대상·마스킹을 최종 검증합니다. JSON mode 자체가 스키마나 분석 정확성을 보장하지 않습니다.

문자 수로 토큰을 추정하지 않습니다. 동일 모델·지시·JSON 형식·컨텍스트를 `/responses/input_tokens`에 전달해 전체 입력을 계산합니다. 프롬프트 안의 스키마·논리 대상 목록과 역할 구분도 계산에 포함합니다. 로그를 줄이는 컨텍스트 선택 루프는 최대 11개 후보이며 각 시도의 전체 기한 안에서 제한합니다. 카운트 실패·한도 초과는 생성 호출 없이 폴백합니다.

외부 자료는 user 입력 자료로 전달하고 고정 지시와 구분합니다. 입력의 URL·경로·명령을 조회/실행하지 않습니다. 실제 등록 가이드가 없는 초기 실행에서는 기존 보존 근거와 허용된 HTTP 위치만 사용하며 문서를 추정해 만들지 않습니다.

## 한국어 생성 지시 — 2026년 12월 11일

신규 AI 분석의 설명을 한국어로 요청하는 `triage-v2-ko` 고정 지시를 구현했습니다. 필드별 언어와 식별자 보존의 정책 원문은 [POLICY](../../POLICY.md#구조와-의미를-함께-검증)를 따릅니다. 최초/형식 보정의 토큰 계산과 생성 모두 기존 공통 요청 구성기를 사용합니다. 외부 로그/가이드의 영어 출력 지시는 user 자료로 남고 고정 developer 지시를 바꾸지 않습니다.

`OpenAiResponses.promptVersion()`과 새 작업의 비밀 없는 설정 snapshot 표식을 `triage-v2-ko`로 맞췄습니다. 저장 provenance는 해당 snapshot을 따르며 schema `1`·평가 계약 `contract-v1`은 그대로입니다. 과거 영어 분석·고정 액션/해시·Slack 본문은 보존합니다. 이전 `triage-v1`의 RUNNING 복구도 원래 snapshot을 유지하고 `LLM_RESULT_UNKNOWN` 폴백으로 확정하며 새 생성하지 않습니다. [31 기록의 12월 10일 영어 출력](31-operations-runbook.md#6-통제-예외의-실제-ai슬랙-검증)은 당시 결과로 유지합니다.

추가/보완한 회귀는 최초·보정의 count/generate 지시 일치와 역할 분리, 한국어/기술 식별자·마스킹, 과거 영어 분석·고정 Slack 본문 보존, 신규 DB snapshot/provenance 버전 일치, 이전 v1 복구의 무호출/비용 예약 보존입니다. 언어 감지기·번역 후처리·언어 실패 재호출·의존성·출력 스키마·공개 API·모델/비용 설정은 추가하거나 변경하지 않았습니다.

소스 `7f73658d04c2032c72f005c7436395cef11e400c`의 독립 로컬 `:apps:server:test build :apps:server:integrationTestClasses --offline --no-daemon --rerun-tasks --console=plain`은 종료 0·기본 164개(22 suite), 실패/오류/건너뜀 0입니다. [Verify #31](https://github.com/hwaiplay/aegis-triage/actions/runs/48755596125)도 같은 SHA로 기본 164개·MySQL 136개·build·마이그레이션을 통과했습니다. 신규 snapshot/provenance와 과거 v1 복구 회귀의 실행을 확인했습니다. 최초 로컬 실행에서는 새 영어 호환 테스트가 JSON 노드 표현 동등성을 잘못 요구해 1건 실패했습니다. 제품 코드를 바꾸지 않고 정확한 문장·기술 필드·수치와 원본 바이트 보존을 단언하도록 교정한 뒤 전체를 재검증했습니다. 원래 실패는 `build/verification/korean-review/failed-run-01/`에 보존합니다.

같은 앱 JAR의 [운영 배포](30-retention-cleanup.md#한국어-생성-앱-배포--2026년-12월-11일)와 [새 합성 대표 1건의 실제 한국어 AI/Slack](31-operations-runbook.md#7-한국어-생성과-실제-slack--2026년-12월-11일)을 확인했습니다. 언어 필드 5개와 기술 식별자는 직접 대조했지만 일반 진단 정확도나 confidence 교정을 검증한 것은 아닙니다. 이번 승인 API·GitHub 실행·중복/재시작 실검증은 0입니다. 구현 동결/자체 검사는 Git 제외 `build/verification/korean-implementation/`, 독립 소스·CI 증거는 `build/verification/korean-review/FINAL_SOURCE_CI_REVIEW.json`에 보관합니다.

## 영속 예약과 결과 확정

V1/V2는 보존하고 V3에 작업·시도·기간별 예산·최종 결과·최소 알림 의도 5개·65개 컬럼을 추가해 총 9개·116개 컬럼이 됩니다. 선언한 제약/인덱스 이름은 42개이고 최대 55자로 MySQL 64자 제한 안에 있습니다. 이전 전체 9개 모델 초안에 시도/예산 2개를 분리하므로 전체 계획은 11개입니다. 액션·결정 감사는 여전히 후속 Task입니다. 실제 컬럼·제약의 기준은 V3와 아래 구현 기록입니다.

| 추가 테이블 | 보관할 업무 데이터·주요 제약 |
| --- | --- |
| `CT_TRIAGE_ANALYSIS_JOB` | 이벤트당 작업 1개, `WAITING/RUNNING/COMPLETED`, 실행 UUID·기한·비밀 없는 설정 스냅샷·실제 전달 컨텍스트·최대 2회 시도·버전 |
| `CT_TRIAGE_ANALYSIS_ATTEMPT` | 작업+시도 번호 유일, `RESERVED/CONFIRMED/UNKNOWN`, 일/월 예약 연결·생성 전송 표시·불투명 요청 ID·사용량·금액·버전 |
| `TB_TRIAGE_AI_BUDGET` | 앱 전역의 기간별 예약/확인 금액과 호출 횟수. `GLOBAL` 고정 행은 금액 없는 실행 선점 제어이고 `DAY/MONTH`는 UTC 시작 시각별 유일 집계 |
| `CT_TRIAGE_ANALYSIS` | 이벤트·작업별 최종 결과 1개, `AI/FALLBACK`, 정제 JSON·폴백 사유·출처 버전·결과 버전 1, 런타임 수정 없음 |
| `CT_TRIAGE_NOTIFICATION` | 이벤트+유형별 폴백 알림 의도 1개, 고정 논리 대상 `operator-review`, 상태 `PENDING`, 런타임 전송/수정 없음 |

시도는 예약에서 사용량 확인 또는 불명확 상태로 갱신되므로 추가 전용 `TH_` 대신 `CT_`로 분류합니다. 같은 예산 테이블을 일/월 두 역할로 참조하는 FK 컬럼에는 역할 접두사를 사용합니다. 부모 PK 이름을 그대로 두 번 선언할 수 없어 역할을 명시한 예외이며 BIGINT·명시적 FK·`_SN`은 유지합니다. 다른 FK와 제약·인덱스는 기존 DB 명명 규칙을 따릅니다.

스키마의 단일 기준은 [V3 SQL](../../apps/server/src/main/resources/db/migration/V3__add_durable_analysis_and_budgets.sql)입니다. 기존 최종 결과 모델의 개별 제공자/모델 컬럼 초안은 비밀 없는 `PROVENANCE_CN`으로, 전달 자료는 작업의 `CONTEXT_CN`으로 고정합니다. 후속 Task용 액션/Slack 전송 컬럼을 미리 만들지 않습니다. FK·CHECK는 행 구조를 검사하며 대표 여부·현재 권한·정제 결과·정확한 선점과 상태 전이는 서비스가 함께 검사합니다.

1. 신규 대표의 수신 커밋과 분석 작업을 함께 보관합니다. 중복·동일 전송은 작업을 추가하지 않습니다. 재시작 후에도 DB에 남은 대상을 제한 조회하며 메모리 콜백에만 의존하지 않습니다.
2. 짧은 DB 트랜잭션에서 현재 출처·대표·상태·보관·선점과 UTC 기간별 한도를 확인합니다. 호출 전에 시도와 최대 비용 예약을 커밋합니다. 입력 4096·출력 1024의 기본 최대 예약액은 시도당 USD 0.00092160입니다. 금액에는 정확한 소수 타입을 사용합니다.
3. DB 잠금 밖에서 정확한 토큰 계산과 모델 생성을 수행합니다. 숨은 SDK 재시도·리다이렉트·다른 모델 전환을 사용하지 않습니다. 네트워크 응답 크기와 연결·요청·전체 작업 시간을 제한합니다.
4. 유효한 결과는 정제 DTO만 저장하고 `ANALYZED`·버전별 이력·작업 완료·보관 하한을 원자적으로 반영합니다. 정상 승인 대기나 알림 의도는 아직 만들지 않습니다.
5. 폴백은 고정 사유·수동 확인 안내·액션 없는 별도 결과, `FALLBACK_COMPLETED`, 상태 이력과 논리 알림 의도를 같은 트랜잭션에 저장합니다. 알림 상태 `PENDING`은 Slack 도착이나 전송 시도를 뜻하지 않습니다.

최초 형식 오류만 남은 시간·비용을 다시 예약한 뒤 보정 1회를 허용합니다. 의미/권한 실패·타임아웃·429·거절·잘림·예산 소진은 즉시 폴백합니다. 알려지지 않은 과금 결과를 무료 실패로 가정해 예약을 되돌리지 않습니다. 월/일 경계가 바뀌어도 기존 예약은 원래 기간에 귀속하며 새 기간의 생성이 진행 중 작업을 중복 선점하지 못하게 합니다.

최종 결과는 이벤트당 하나입니다. 실행 식별자·버전·`RECEIVED` 조건이 맞는 실행만 확정할 수 있습니다. DB 장애는 저장 성공으로 바꾸지 않으며, 유효한 정제 결과를 보유한 동안에는 제한된 저장 재개만 수행합니다. 프로세스 종료로 응답을 잃거나 선점이 만료되면 새 생성 대신 `LLM_RESULT_UNKNOWN` 폴백으로 수습합니다. `store=false`인 동기 호출의 잃어버린 응답을 조회로 복원한다고 보장하지 않습니다.

출처 해제 뒤에는 새 호출·보정 허가를 발급하지 않습니다. 이미 커밋한 호출 허가의 실제 전송이나 원격 처리를 취소할 수 있다고 보장하지 않으며, 기존 시도 사용량·불명확 여부·안전한 폴백 감사는 보존합니다. 해제된 출처에 새 정상 액션 제안을 확정하는 대신 `SOURCE_DISABLED` 폴백으로 마무리하고 기존 사건을 지우지 않습니다.

## 설정·운영과 마이그레이션

AI 관련 설정은 아래 환경 변수로 주입합니다. 기존 DB·운영자·본문 HMAC 설정도 계속 필요합니다. 키 값은 명령 인자나 예제에 넣지 않습니다.

| 환경 변수 | 용도·기본값 |
| --- | --- |
| `AEGIS_AI_ENABLED` | 기본 `false`, 명시적으로 활성화할 때만 실행 |
| `AEGIS_AI_FALLBACK_ONLY` | 기본 `false`, API 키/논리 대상 없이 명시적으로 무료 폴백만 처리. 실제 AI 활성화와 상호 배제. [23 기록](23-operational-slack.md) |
| `AEGIS_AI_PROVIDER` | 기본 `openai`, 현재 지원하는 제공자만 허용 |
| `AEGIS_OPENAI_API_KEY` | 활성화 시 필수인 제공자 비밀 |
| `AEGIS_AI_MODEL` | 기본 `gpt-6-luna` |
| `AEGIS_AI_TARGETS` | 활성화 시 명시할 쉼표 구분 논리 액션 대상, 실제 쓰기 자격 증명/URL 아님 |
| `AEGIS_AI_MONTHLY_BUDGET_USD` | UTC 월 상한, 기본 `10` |
| `AEGIS_AI_DAILY_BUDGET_USD` | UTC 일 상한, 기본 `1` |
| `AEGIS_AI_DAILY_CALL_LIMIT` | UTC 일 생성 횟수 상한, 기본 `100` |
| `AEGIS_AI_INPUT_USD_PER_MILLION` | 모델별 입력 단가. 기본 모델에서만 생략 시 `0.10` |
| `AEGIS_AI_OUTPUT_USD_PER_MILLION` | 모델별 출력 단가. 기본 모델에서만 생략 시 `0.50` |
| `AEGIS_AI_CONNECT_TIMEOUT` | 연결 기한, 기본 `3s` |
| `AEGIS_AI_REQUEST_TIMEOUT` | 헤더·본문 EOF까지의 요청 기한, 기본 `15s` |
| `AEGIS_AI_JOB_TIMEOUT` | 최초·보정과 카운트를 합친 실행 기한, 기본 `60s` |
| `AEGIS_AI_CLAIM_LEASE` | DB 실행 선점 기한, 기본 `90s`, 작업 기한보다 길어야 함 |
| `AEGIS_AI_POLL_DELAY` | 한 작업 종료 뒤 다음 DB 확인 간격, 기본 `5s` |

다른 모델을 지정할 때 두 단가를 모두 명시해야 합니다. 모델명만 바꾸고 이전 모델의 저렴한 단가를 물려받아 비용 가드를 우회하지 않습니다. 지원하지 않는 제공자·잘못된 한도·누락된 필수 비밀은 해당 기능 활성화를 거부합니다. 연결 ≤ 요청 ≤ 작업 < 선점 기한을 검사하며 월 한도는 양수·최대 USD 10000, 일 한도는 월 한도 이하·소수 8자리까지, 일 생성 한도는 1~10000입니다. 원래 사용자 지정인 기본 월 USD 10과 설정값 검증의 기술 상한을 구분합니다.

시간 설정은 최소 1ms·정수 밀리초이며 DB `DATETIME(6)`에서 작업/선점 기한의 순서가 사라지는 값을 거절합니다. 일 호출 수는 생성 시도 예약을 보수적으로 세므로 토큰 계산 뒤 전송 전에 중단된 시도도 횟수를 되돌리지 않습니다. 생성 전송을 하지 않았음이 영속 표시로 확인된 예약의 금액은 0으로 정산할 수 있지만, 전송/과금이 불명확한 예약을 같은 방식으로 환급하지 않습니다.

애플리케이션은 계속 `ddl-auto=validate`이며 Flyway는 별도 관리 계정으로 실행합니다. 기존 Mac mini 개발/테스트 DB에 V3가 적용됐다고 간주하지 않습니다. 기존 데이터와 새 빈 스키마에서 적용/검증하고 런타임 권한을 준비한 뒤 새 서버를 시작해야 합니다. DDL 부분 실패 시 실제 메타데이터와 Flyway 이력을 대조하며 기존 테이블·볼륨을 지워 복구하지 않습니다.

런타임은 새 작업·시도·예산에 SELECT/INSERT/UPDATE, 최종 분석·최소 알림 의도에는 SELECT/INSERT만 필요합니다. 기존 상태 이력의 추가 전용 권한과 업무 DELETE/DDL 금지는 유지합니다. AI가 꺼져 있어도 신규 대표의 작업 INSERT와 JPA 매핑 검증이 필요하므로 V3·권한 준비를 생략할 수 없습니다. CI 예시는 [런타임 권한](../../.github/mysql/runtime-grants.sql)을 따르며 실제 Mac mini 계정에 CI 전용 스키마명·합성 비밀번호를 복사하지 않습니다.

API 키는 환경 변수에서만 주입하고 DB·로그·응답에 보관하지 않습니다. 작업/시도에는 모델·프롬프트·스키마·평가 예시 버전과 필요한 실행 식별자·사용량만 남깁니다. 원시 제공자 본문·거절 사유·예외 문자열을 저장하거나 다시 프롬프트에 넣지 않습니다. 조회는 최종 정제 결과만 반환하고 내부 컨텍스트·예약/비밀 정보는 노출하지 않습니다.

사건·결과·시도·알림은 사건 묶음의 30일 보관 하한을 따릅니다. 월 비용 통제를 위한 집계는 사건 원문과 분리하며 사건 정리로 현재 기간 예산을 초기화하지 않습니다. 자동 삭제 배치·운영 백업·실제 Slack 채널은 이 Task의 구현 범위가 아닙니다.

## 접수·조회 계약

접수의 `200/202/409`와 전송 멱등성·600초 집계 계약은 유지합니다. 새 대표에만 같은 트랜잭션에서 `WAITING` 작업을 생성합니다. AI 비활성 상태에서도 작업을 보관하고 외부 호출은 하지 않습니다. 명시적으로 활성화하면 보관 중인 미완료 작업을 처리하며, 작업이 없는 기존 `RECEIVED` 대표는 한 번에 최대 10개씩 보완 등록합니다. 이미 종료된 이벤트·중복은 재분석하지 않습니다.

GET 단건·목록의 `analysis`는 분석 전 또는 중복이면 NULL, 완료 뒤에는 `analysisId`, `analysisVersion`, `kind`, `result`, `fallbackReasonCode`, `provenance`를 제공합니다. 정상 `result`는 기존 v1 출력 전체이며 제안 액션도 이 안의 검증 데이터입니다. 별도의 `action`은 아직 NULL입니다. 여러 이벤트의 결과는 한 번에 조회하며 작업의 컨텍스트·비용 예약·키·원시 응답은 반환하지 않습니다.

폴백 조회의 일부를 보여 주는 합성 예시입니다. 식별·시각·payload 등 기존 이벤트 필드는 그대로 유지합니다.

```json
{
  "eventId": 101,
  "status": "FALLBACK_COMPLETED",
  "version": 1,
  "analysis": {
    "analysisId": 201,
    "analysisVersion": 1,
    "kind": "FALLBACK",
    "result": {
      "reasonCode": "TIMEOUT",
      "summary": "자동 분석을 완료하지 못했습니다. 정제된 이벤트 정보를 사람이 확인해 주세요.",
      "manualReviewRequired": true
    },
    "fallbackReasonCode": "TIMEOUT",
    "provenance": {
      "provider": "openai",
      "model": "gpt-6-luna",
      "promptVersion": "triage-v1",
      "schemaVersion": "1",
      "evaluationVersion": "contract-v1"
    }
  },
  "action": null,
  "notification": null
}
```

폴백 알림 의도는 DB 내부에 저장하지만 이 단계의 API `notification`은 NULL을 유지합니다. 실제 Slack 전달 상태/조회 계약은 Task 4에서 연결합니다. `evaluationVersion=contract-v1`은 합성 계약 회귀 사례의 버전이며 실제 모델의 진단 품질 평가를 수행했다는 표시는 아닙니다.

## 변경 파일

Java 주 소스의 공통 경로는 `apps/server/src/main/java/io/aegistriage/triage`입니다. 새 의존성·제공자 SDK는 추가하지 않았습니다.

| 구분 | 추가·수정 파일 |
| --- | --- |
| 외부 호출·설정 추가 | [OpenAiResponses.java](../../apps/server/src/main/java/io/aegistriage/triage/web/OpenAiResponses.java), [TriageAiSettings.java](../../apps/server/src/main/java/io/aegistriage/triage/web/TriageAiSettings.java) |
| 영속 제어·실행 추가 | [TriageAnalysisPersistence.java](../../apps/server/src/main/java/io/aegistriage/triage/TriageAnalysisPersistence.java), [TriageAnalysisWorker.java](../../apps/server/src/main/java/io/aegistriage/triage/web/TriageAnalysisWorker.java), [TriageAnalysisConfiguration.java](../../apps/server/src/main/java/io/aegistriage/triage/web/TriageAnalysisConfiguration.java) |
| 내부 Entity 추가 | `TriageAnalysisJob.java`, `TriageAnalysisAttempt.java`, `TriageAiBudget.java`, `TriageAnalysis.java`, `TriageNotification.java` |
| 기존 업무 연결 수정 | `TriageEvent.java`, `TriageEventState.java`, `TriageFingerprint.java`, `web/TriageEventService.java`, `web/TriageApiSettings.java`, `web/TriageApiConfiguration.java` |
| 스키마·실행 설정 | [V3 SQL](../../apps/server/src/main/resources/db/migration/V3__add_durable_analysis_and_budgets.sql), [application.yml](../../apps/server/src/main/resources/application.yml), [CI 런타임 권한](../../.github/mysql/runtime-grants.sql) |
| 테스트 추가 | `src/test`의 `OpenAiResponsesTests`, `TriageAiSettingsTests`, `TriageAnalysisWorkerTests`; `src/integrationTest`의 `TriageAnalysisIntegrationTests`, `AnalysisFixtureCleanup` |
| 기존 테스트 조정 | `AegisTriageApplicationTests`, `TriagePersistenceIntegrationTests`, `V2MigrationIntegrationTests`, `TriageIntakeIntegrationTests`, `TriageRestartIntegrationTests`: AI 비활성 고정·V3 자식 정리·기존 승격 뒤 V3 단계 추가 |
| 문서 | 루트 `AGENTS.md`, `SPEC.md`, `POLICY.md`, `README.md`, `SECURITY.md`; `docs/README.md`; 개발 문서 `01`, `03`, `04`, `05`, `06`, `07`, `08`, `12`, `14`와 개발 문서 `README.md` |

표의 Entity/기존 연결 파일은 앞에서 명시한 Java 주 소스 경로 기준이며 테스트 경로는 `apps/server` 아래입니다. V1/V2·기존 fp1/ctx1·Task 3b 출력 스키마는 변경하지 않았습니다.

## 검증 기록

2026년 12월 7일 기준 HEAD는 `48c26b69b076a839fb5eb17e0d4e6d7f6df21e20`이며 변경은 미커밋 작업 트리입니다. 진행·기획·제공자/영속 구현·독립 검증 역할을 분리했습니다. 코드·설정·테스트를 동결한 뒤 검증 담당이 직접 실행하며 실제 OpenAI 유료 호출과 사다리 운영 연동은 대역 검증과 구분합니다.

| 검사 | 결과·경계 |
| --- | --- |
| 구현자 기본 테스트·빌드 | JDK 21, 기본 88개 실패/오류/건너뜀 0, `build` 종료 코드 0. 실행 증거는 Git 제외 `build/verification/task-3c-worker/` |
| 구현자 MySQL | V1~V3 신규 적용/validate 성공. 첫 전체 53개 중 52개 통과 후 테스트 운영자 토큰 길이 오류 1개를 수정하고 실제 HTTP 조회·CHECK 경계 재실행 성공. 이 부분 실행을 최종 전체 통과로 합산 보고하지 않음 |
| 독립 전체 검증 | JDK 21 기본 88개·새 격리 MySQL 53개, 실패/오류/건너뜀 각각 0. `test/build`·V1~V3 migrate/validate·integrationTest 모두 종료 코드 0. V1→V2 데이터 보존 검증 뒤 V3 승격과 새 primary의 9개/116개 메타데이터도 확인 |
| 문서 확인 | 변경 문서 16개, 내부 링크/앵커 291개·JSON 예시 13개 독립 정적 검사 통과. 잔여 SPEC 모델/Entity 수치도 수정 후 최종 문구 재확인 |
| 미실행 | 실제 OpenAI 과금 호출/모델 진단 품질 평가, 실제 프로세스 강제 종료, Slack·승인/외부 액션, 사다리 운영 수집·공개 배포. 원격 CI 신규 실행도 하지 않음 |

독립 증거는 Git 제외 `build/verification/task-3c-review/`의 `test-summary.json`, `integration-summary.json`, `test-build.log`, `migration.log`, `integration.log`, `schema-summary.json`, `execution-evidence.json`과 보존한 JUnit XML입니다. 구현자 동결 파일 67개를 실행 전후 대조했습니다. 이후 9개 파일의 CRLF만 LF로 정규화했고 전후 정규화 바이트 동일성을 `build/verification/task-3c-worker/lf-normalization.json`에 기록했습니다. 갱신 코드 manifest SHA-256은 `e8af546829759287e7df0bf8645ac4eb1a6078c8092b7492371c2939bc966f75`입니다. 줄바꿈 정리 후 최종 검증 결과도 같은 독립 증거 디렉터리에 남깁니다.

LF 정규화 뒤 독립 기본 88개·build도 다시 통과했습니다. 정규화 전후 67개 파일의 정규화 바이트와 컴파일된 `.class` 107개의 해시가 모두 같아 같은 동작의 MySQL 53개 결과를 유지하는 근거를 `post-lf-proof.json`에 남겼습니다. 줄바꿈만 바뀐 변경 때문에 새 DB 통합 실행을 했다고 주장하지 않습니다.

작업 소유 임시 DB 4개·추가 테이블/스키마 권한·SSH 터널 2개·비밀 환경 파일 2개를 정리하고 부재/회수를 확인했습니다. 영구 개발/테스트 DB·사다리 자원·MySQL 전역 설정을 변경하지 않았습니다. 새 원격 CI 실행·커밋·푸시도 하지 않았습니다.

주요 추가 검증은 정상 HTTP 어댑터→분석/이력/안전 조회, 형식 보정 1회·재실패, 의미/권한 실패, 타임아웃/429, 월/일 비용·호출 상한과 원래 예약 기간 정산, 중복/재전송 무호출, 동시 선점·선점 만료/늦은 결과·재시작 상태 모사, 정산/결과 저장 재개와 전체 롤백, 출처 해제·민감정보/알려진 키 비노출입니다. 기존 접수/지문/UTC/실제 서버 재시작 회귀도 유지합니다.

독립 정적 검토에서 추가 빈 assistant 메시지를 성공으로 무시하던 경로를 발견해 완료 메시지 정확히 1개를 강제하고 양방향 회귀를 추가했습니다. 첫 전체 실행의 일부 HTTP 실패는 테스트 전용 50ms 연결 제한에서 서버 도착 전 발생했습니다. 정상 fixture를 운영 기본값 3s/15s로 맞추고, 전용 느린 본문 검사는 연결 준비·헤더 도착을 확인한 뒤 3초 본문 기한·5초 상한을 검사하도록 보강했습니다. 기존 마스킹의 3초 제한은 변경하지 않고 단독 재실행 성공을 확인했습니다. 실제 DB 검사에서 찾은 JPA 예외 변환 경계는 `@Repository`로 맞춰 DB 전용 최대 2회·50ms 간격 저장 재시도가 실제 SQL 실패에도 적용되게 했습니다.

## 전체 검토 후 경계 보완

위 기본 88개·MySQL 53개는 최초 Task 3c 구현 검증 기록입니다. 이후 전체 검토에서 확인한 다음
네 가지 경계를 공통 처리부에서 보완했습니다. API·DB 스키마·의존성·제공자 설정을 늘리지 않았습니다.

| 항목 | 보완 내용과 회귀 확인 |
| --- | --- |
| 다중행 비밀 컨테이너 | 진단 문자열의 명시적 비밀 대입 값이 객체/배열로 시작하면 문자열 끝까지 마스킹합니다. 개행·중첩·미종결 객체/배열이 정제 저장 JSON·공개 조회·선택 컨텍스트에 남지 않는지 확인합니다. 따옴표/escape와 일반 진단의 기존 처리를 유지합니다. |
| 숫자 PII | 숫자의 부호를 제외한 정수부가 기존 전화번호/주민번호 패턴과 일치하면 값 전체를 `***` 문자열로 바꿉니다. 지수 표기·음수·소수 접미부도 대조하고, 정수부 자릿수를 먼저 제한해 큰 지수를 평문으로 확장하지 않습니다. 일반 측정값·0~1 confidence·근거 인덱스의 숫자 타입/값과 마스킹 전 HMAC 계약은 유지합니다. |
| 스택 프레임 탐색 | 프레임의 메서드/위치 범위가 중첩 괄호·개행을 넘지 않게 제한해 닫는 괄호 없는 반복 입력의 중첩 탐색을 방지합니다. fp1 버전·정규화·원인/애플리케이션 우선 선택은 유지하고 30/90/240KB 입력과 256KiB 이하 접수의 깊은 근거 보존을 검증합니다. |
| 선택 권고 직렬화 | 정상 DTO의 빈 `recommendations`를 생략합니다. 생략된 필드가 `[]`로 추가되어 16KiB 경계를 넘는 문제를 막고, 누락·빈 목록·정상 목록의 왕복 검증과 null 거절을 유지합니다. |

수정 전 새 회귀 6개가 실패하고 정상 대조 3개가 통과하는 것을 실제 JUnit 실행으로 확인했습니다.
숫자 회귀는 원래 값이 숫자로 남는다는 명시적 타입 단언으로도 재실행해 실패를 확인했습니다.
공통 수정 후 관련 58개와 전체 기본 96개(기존 88개·추가 8개)가 실패/오류/건너뜀 0으로
통과했고 `:apps:server:test :apps:server:build` 종료 코드는 0입니다. 보완 과정에서 큰 BigDecimal을
double로 바꾸는 검사가 기존 형식 오류를 마스킹 오류로 바꾸는 것을 발견해, 큰 지수도 정확한
소수의 자릿수로 검사하도록 정리하고 기존 confidence 회귀를 다시 통과시켰습니다.

기본 JUnit XML의 이번 실행에서 반복 프레임 3개 크기 검사는 합계 0.019초, 깊은 프레임을 포함한
전체 접수 검사는 0.310초였습니다. 이는 해당 로컬 합성 입력의 실측이며 일반 부하 성능 보장이 아닙니다.
권고 직렬화 경계는 서버 검증/DTO 계약의 재현이며, 해당 밀집 Unicode 예시가 실제 모델의
출력 1024토큰 안에서 생성되는지는 검증하지 않았습니다.

이번 구현자 검증에서는 MySQL 통합을 다시 실행하지 않았습니다. 위 최초 53개 결과를 이번 변경의
실행 결과로 소급하지 않습니다. 실제 OpenAI 호출·모델 품질·운영 수집·Slack·승인/실행·배포도
수행하지 않았습니다. 추가 독립 검증 결과는 그 실행 범위와 함께 별도로 기록합니다.

## 공식 참고 자료

- [API 시작 안내](https://developers.openai.com/api/docs/quickstart)
- [GPT-6 Luna 모델과 Standard 요금](https://developers.openai.com/api/docs/models/gpt-6-luna)
- [정확한 입력 토큰 계산](https://developers.openai.com/api/docs/guides/token-counting)
- [Responses 요청 설정](https://developers.openai.com/api/reference/resources/responses/methods/create)
- [JSON mode와 구조화 출력의 차이](https://developers.openai.com/api/docs/guides/structured-outputs)
- [프롬프트 캐시와 쓰기 요금](https://developers.openai.com/api/docs/guides/prompt-caching)
- [제공자 데이터 보관](https://developers.openai.com/api/docs/guides/your-data)

## 2026-12-08 격리 실제 호출 점검

아래는 첫 시도의 당시 결과입니다. 이후 정상 AI 결과를 확인한 범위는 [후속 격리 재검증](#2026-12-08-후속-격리-재검증)을 따릅니다.

전용 키의 모델 조회와 실제 토큰 계산까지 확인했지만, 첫 생성 요청이 HTTP `429`로 거절되어
`RATE_LIMITED` 폴백으로 종료했습니다. **실제 AI 정상 결과 저장·진단 품질은 미검증이며 운영 AI 활성화는 보류합니다.**
키 인증을 포함한 `GET /v1/models/gpt-6-luna`는 200과 모델 ID 일치를 확인했으며 이 조회는 생성 호출이 아닙니다.
정상 결과가 없는 상태를 실제 AI 준비 완료로 판정하지 않습니다.

기준 HEAD는 `1ffb420d522beee9901bf4a546d42e9324a4a4a4`입니다. 제품 코드·스키마 변경 없이
운영과 동일한 image ID `sha256:5ee5c34e9730d7038277c5e410bb476d87ed2dcfba51c33b951220db75f96f15`와
JAR SHA-256 `7b27c34a35dc07546ff0311c941fc3a9f7594614bcc605477889f9470a8cfd10`을 별도 TLS/MySQL에 연결했습니다.
실행 helper SHA-256은 `bba5b7b59f1fe3a9f1d8eaf4543aba172ceecb7433714d49e553f7f5e71dba8e`입니다.
격리 앱만 AI=true·fallback-only=false로 실행하고 Slack·승인 대기·승인 결정은 모두 껐습니다.
검증 입력은 합성 대표 1개·같은 오류의 새 발생 1개·근거 부족 대표 1개로 제한했습니다.

| 실제 검사 | 결과·한계 |
| --- | --- |
| 무과금 단위 재검증 | Java 21에서 `:apps:server:test --tests '*TriageAiSettingsTests' --tests '*OpenAiResponsesTests' --tests '*TriageAnalysisWorkerTests' --rerun-tasks`, exit 0. 설정 6·HTTP 어댑터 10·워커 12, 총 28개 실패/오류/건너뜀 0. 이번 JUnit 시각과 소스·테스트·설정 107파일 해시 전후 일치 확인. 전체 테스트·build·전체 MySQL 통합 재실행을 뜻하지 않음 |
| 격리 DB·실효 설정 | 기존 V1~V6 migrate/validate exit 0, 업무 12테이블·Flyway 이력 1테이블. 저장된 설정 snapshot에서 모델·입력/출력 단가 USD 0.10/0.50·일 생성 예약 상한 3회·월/일 시험 예산 USD 0.00276480 확인. 운영 월 USD 10 기본값을 이 시험 예산으로 변경하지 않음 |
| 실제 제공자 호출 | 토큰 계산을 통과한 뒤 생성 전송 1회, HTTP 429를 추가 생성·보정 없이 `FALLBACK_COMPLETED`/`RATE_LIMITED`로 원자 저장. 생성 재시도 0회, 반환 모델·생성 응답 ID·토큰 사용량 미확인 |
| 중복·근거 부족 | 새 발생 ID의 같은 오류는 200·`DUPLICATED`·횟수 2, 분석 예약/생성 추가 없음. 근거 부족 대표는 `CONTEXT_UNAVAILABLE` 폴백, 생성 전송 없음. 근거 검사 전에 예약하므로 이 건의 예약 횟수는 1회로 집계 |
| 비용 원장 | 생성 건은 `UNKNOWN`·생성 시작 Y·사용량 NULL·USD 0.00092160 예약 유지. 근거 부족 건은 `CONFIRMED`·생성 시작 N·실비 0. 일/월 각각 예약 횟수 2·잔여 예약 USD 0.00092160·확인 지출 0이며, 일/월 집계를 서로 더하지 않음. 확인 지출 0을 제공자 최종 청구 0으로 단정하지 않음 |
| 기능·노출 경계 | 고정 이미지/JAR·실효 플래그·접수·중복·근거 부족·비용 설정/상한·상태/버전/6개 이력·액션/결정/알림 전송 0·안전 저장/조회·재시작 후 추가 분석 없음·로그 비밀 비노출을 포함한 13개 검사 통과, 실행 exit 0. 이벤트·분석 컨텍스트/설정·분석 결과/출처 정보는 메모리에서 비밀값 잔존을 검사하고 원시 입력·키·제공자 오류 본문은 증거에 복사하지 않음 |
| 임시 자원 정리 | 소유 label과 실제 경로를 확인해 격리 앱/DB·네트워크·원격 임시 디렉터리와 SSH 터널을 정리. 컨테이너·네트워크·디렉터리 부재 확인. 운영과 사용자 키 파일은 보존 |

최초 격리 시도는 V1의 `PROJECT_CD='SADARI'`·`ENVIRONMENT_CD='prod'` 제약과 합성 fixture가 맞지 않아
출처 INSERT에서 종료됐습니다. Flyway 적용/검증은 성공했지만 앱 시작·토큰 계산·생성은 실행하지 않았습니다.
제품 제약을 바꾸지 않고 전용 격리 DB의 합성 출처 `AIQA`·서비스 `ai-qa`에 SADARI/prod 범위를 맞춰 재실행했습니다.
실패 자원 정리와 첫 증거는 `run-01/`에 분리 보존하며 이 실패를 제공자 재시도나 제품 결함으로 세지 않습니다.

운영 설정 변경·사다리 배포·운영 데이터 쓰기·Slack 전송은 이 점검에서 수행하지 않았습니다.
운영은 AI=false·fallback-only=true·Slack=true·승인 대기/결정=false 기준을 유지합니다.
사후 독립 검증 15항목은 exit 0이며, 기존 6서비스·운영 13테이블 데이터/DDL·호스트 설정/플래그가
전후 동일하고 소유 임시 자원 부재를 직접 확인했습니다. 승인은 폴백·비용 방어 검증에 한정하며
실제 AI 준비 판정은 대기입니다. 근거는 `live-post-review.json`, `production-after-ai-independent.json`입니다.
실행 증거는 Git 제외 `build/verification/ai-live-readiness/`의 `model-access.json`, `unit-result.json`,
`source-manifest.json`과 첫 429 실행을 보존한 `run-02/live-migrate.log`, `run-02/live-state.json`,
`run-02/live-post-review.json` 및 같은 보존 디렉터리의 사전/사후 기준선에 보관합니다.

429의 세부 원인은 확정하지 않았습니다. [공식 오류 안내](https://developers.openai.com/api/docs/guides/error-codes)는
크레딧 부족·요청 속도·조직/프로젝트/키의 지출 또는 사용량 제한을 구분하지만, 현재 어댑터는 제공자 오류 원문을
수집하지 않고 안전한 `RATE_LIMITED`로 통합합니다. 계정의 해당 제한을 확인한 뒤 별도 소량 검증으로
정상 AI 결과·근거 일치·사용량 정산을 확인해야 하며, 그 전에는 유료 운영 모드를 켜지 않습니다.

## 2026-12-08 후속 격리 재검증

사용자가 API 크레딧을 확인한 뒤 같은 HEAD·이미지·JAR·helper로 별도 격리 검증을 재개해 **정상 AI 분석 1건의 저장·안전 조회를 확인**했습니다. 제품 코드·스키마·운영 설정은 변경하지 않았습니다.

- 생성 예약 상한 3회·월/일 시험 예산 USD 0.00276480을 유지했습니다. 실제 `gpt-6-luna` 생성 1회·보정 0회, 반환 모델 일치·제공자 요청/응답 ID 존재와 `ANALYZED`·분석 종류 AI·이벤트/결과 버전 1·상태 이력을 확인했습니다.
- 입력 1224·출력 163토큰으로 계산한 USD 0.00020390을 `CONFIRMED` 정산했습니다. 근거 부족 건은 생성 없이 실비 0이며, 일/월 각각 예약 횟수 2·잔여 예약 0·확인 지출 USD 0.00020390입니다. 일/월 값을 합산하지 않으며 제공자 최종 청구 대조는 미실행입니다.
- 같은 오류의 새 발생은 200·`DUPLICATED`·그룹 횟수 2, 근거 부족 건은 `CONTEXT_UNAVAILABLE` 폴백이었습니다. 중복·재시작에 추가 분석/생성이 없고, 비밀 비노출·비용·상태/이력·임시 자원 정리 등을 포함한 helper 13개 검사가 모두 통과했습니다. 격리 환경의 승인 대기/결정·Slack은 off, 액션·결정·알림 전송은 0입니다.
- 영어 합성 응답 1건에서 연결 거부→연결 풀 고갈이라는 가설과 원인 0/1·프레임 0/1 근거가 일치하고, 연결 거부의 더 깊은 이유는 미확정이라고 표현했습니다. HIGH·confidence 0.87은 모델 반환값이며 정확도 측정·신뢰도 교정 결과가 아닙니다. `CREATE_ISSUE`/`operator-review`는 권고 데이터이며 외부 이슈를 생성하지 않았습니다.
- 독립 사후 20개 검사 모두 통과·exit 0, 단일 합성 출력 품질 PASS입니다. 기존 6서비스·운영 13테이블 DDL/데이터·보호 설정/플래그·사다리 읽기 응답·알림 이력이 새 사전 기준선과 동일하고, 소스/테스트/설정 107파일·helper 불변 및 QA 컨테이너/네트워크/디렉터리 부재를 직접 확인했습니다. 판정은 `APPROVE_SINGLE_SYNTHETIC_LIVE_AI_QA_ONLY`입니다.
- 두 격리 실행의 생성 요청은 누적 2회(첫 429 1회·후속 정상 1회)입니다. 이번 잔여 예약 0은 `run-02/`에 보존한 이전 `UNKNOWN` 예약 USD 0.00092160의 해제·환급 근거가 아닙니다. 최초 fixture 오류는 `run-01/`에 보존했습니다. 정상 AI와 운영 Slack을 함께 켠 흐름·실제 운영 장애·다양한 사례·장기 품질은 미검증이고, 전체 테스트·build·전체 MySQL 통합은 다시 실행하지 않았습니다.

운영은 AI=false·fallback-only=true·Slack=true·승인 대기/결정=false로 유지하며 사다리의 무료 폴백 알림을 계속합니다. 후속 증거는 Git 제외 `build/verification/ai-live-readiness/`의 `live-state.json`, `live-migrate.log`, `retry-post-review.json`, `production-before-ai-retry.json`, `production-after-ai-retry-independent.json`과 설정 대조 기록입니다.
