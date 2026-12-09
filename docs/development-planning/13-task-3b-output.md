# Task 3b 분석 출력 검증과 폴백 판정

Task 3a의 실제 전달 컨텍스트와 모델 응답을 대조하는 순수 계약입니다. 이번 단계는 모델 호출·DB 저장·상태 전이·Slack·승인/외부 액션 실행을 연결하지 않습니다. 구현·검증 결과는 아래 실행 기록에 구분해서 남깁니다.

## 역할과 범위

- 기획은 기존 SPEC/POLICY와 3a의 실제 컨텍스트 구조에서 정상·실패 조건을 도출합니다. 구현 담당은 코드·스키마·단위 테스트, 문서 담당은 이 기록과 명세의 정합성을 맡고 독립 검증 담당은 수정 없이 직접 검사합니다.
- 입력은 3a의 `Selection`과 호출자가 서버에서 구성한 논리 대상 허용 목록입니다. `ready()`만 믿지 않고 컨텍스트의 유효성·실제 전달 근거를 확인합니다. 실패한 선택 결과나 잘못된 컨텍스트를 분석 성공으로 바꾸지 않습니다.
- 출력은 검증된 정상 결과, 보정 가능 판정 또는 별도 폴백입니다. 정상 결과에도 실행 권한은 없으며 `FALLBACK_COMPLETED`의 영속 전이는 Task 3c에 남깁니다.

## 구현 진입점

| 파일 | 책임 |
| --- | --- |
| [TriageAnalysisOutput](../../apps/server/src/main/java/io/aegistriage/triage/web/TriageAnalysisOutput.java) | 고정 로컬 스키마와 실제 Selection을 사용하는 결과 검증·정제 DTO |
| [TriageAnalysisDecision](../../apps/server/src/main/java/io/aegistriage/triage/web/TriageAnalysisDecision.java) | 최초/보정 시도와 제공자 실패를 분류하는 순수 판정·별도 폴백 |
| [v1 스키마](../../apps/server/src/main/resources/triage/analysis-output-v1.schema.json) | 구조·필수값·타입·길이·배열·추가 필드 금지의 실행 기준 |

검증기의 `validate(byte[], Selection)`은 불변 정상 Analysis 또는 정적 실패 Reason만 반환합니다. `decide(validation, attempt, correctionBudgetAvailable)`은 Accepted·Correction·Fallback 중 하나를, `providerFailure(failure, attempt)`는 제공자 실패의 폴백을 판정합니다. Fallback은 reasonCode·고정 summary·manualReviewRequired만 가지며 정상 Analysis의 원인·신뢰도·액션을 복제하지 않습니다. 이 클래스들은 Spring 빈·Controller·스케줄러가 아니며 현재 접수/조회 API에 연결하지 않습니다.

정상 DTO의 선택 근거 필드는 직렬화 시 없는 값·빈 인덱스 배열을 생략해 v1 구조를 유지합니다. frame/cause/guide/http 단독 및 혼합 결과를 JSON으로 다시 직렬화하고 동일 검증기로 재검증하는 계약을 확인합니다. 향후 저장/재시작을 위해 미허용 null 필드를 임의로 추가하지 않습니다.

범용 스키마 엔진을 새로 작성하지 않고 networknt JSON Schema Validator 3.0.9를 사용합니다. 공식 3.x는 Java 17 이상·Jackson 3 계열이며 이 프로젝트의 Java 21과 Spring Boot BOM을 유지합니다. 실제 해결된 Jackson databind는 3.1.5로 라이브러리 POM의 3.1.8과 다르므로, 공식 동일 조합으로 인증됐다고 표현하지 않고 사용 경로의 실제 테스트/빌드 결과를 기록합니다. YAML 모듈은 공식 제외 가능한 의존성이며 JSON 전용 경로에서 제외합니다. 서버 SDK나 모델 클라이언트를 추가한 것은 아닙니다.

참고: [공식 3.0.9 POM](https://raw.githubusercontent.com/networknt/json-schema-validator/3.0.9/pom.xml), [호환 안내](https://github.com/networknt/json-schema-validator/blob/3.0.9/doc/upgrading.md), [3.0.9 릴리스](https://github.com/networknt/json-schema-validator/releases/tag/3.0.9). 제공자·모델·실제 등록 대상·가이드 선택은 이 의존성 선택과 별개입니다.

## v1 스키마 계약

필수 필드는 `schemaVersion`, `summary`, `severity`, `rootCause`, `evidence`, `suggestedAction`, `confidence`입니다. `recommendations`만 선택 필드입니다. 스키마 파일을 런타임에서 그대로 읽어 구조 검증의 단일 기준으로 사용하며 모델이 지정한 스키마·URL·외부 `$ref`를 조회하지 않습니다.

| 항목 | 확정한 상한·검증 |
| --- | --- |
| 전체 응답 | UTF-8 최대 16 KiB, 깊이 10·숫자 토큰 길이 128 이하, 객체 하나만 허용. JSON 코드 블록·후행 데이터·잘못된 Unicode·중복 키 거절 |
| 버전·심각도 | `schemaVersion="1"`, `severity=LOW/MEDIUM/HIGH/CRITICAL` |
| 요약·원인 가설 | 비어 있지 않은 문자열, summary 최대 256·rootCause 최대 2048 Unicode 코드 포인트 |
| 신뢰도 | 유한한 JSON 숫자 0~1. 실행 허용이나 검증된 확률로 해석하지 않음 |
| 근거 | 비어 있지 않은 배열, 최대 8개. 각 객체에 실제 전달된 참조 종류 하나 이상 필요 |
| 권고 | 제공하면 문자열 배열, 최대 5개·각 비공백 문자열 512 코드 포인트. 빈 배열 허용 |
| 액션 | `CREATE_ISSUE` 논리 타입만. 서버 허용 목록의 targetRef와 title 최대 256·description 최대 2048 코드 포인트 |
| 객체 구조 | 모든 단계의 허용 필드·타입을 제한. 임의 URL·명령·소유자·승인·권한 필드를 받지 않음 |

문자열 상한은 입력된 모델 응답에 적용하고, 성공 DTO로 내보내기 전에 기존 마스킹을 재사용해 자유 문자열을 정제합니다. 마스킹으로 길이가 줄었다는 이유로 원래의 필드 상한 위반을 수용하지 않습니다. 마스킹 후에도 타입·필수값·길이·전체 바이트 한도를 만족해야 합니다. 원시 모델 응답이나 파서 오류 원문은 DTO·폴백·보정 안내·로그에 넣지 않습니다. 패턴 마스킹이 임의의 무표식 비밀값까지 탐지한다고 보장하지 않습니다.

신규 응답의 액션 title/description은 위 마스킹·스키마 검증 후 `@` 또는 LF·TAB 이외 ISO 제어 문자가 남으면 `ACTION_NOT_ALLOWED`로 거절합니다. 의미/액션 실패이므로 보정 호출 없이 폴백합니다. `validateStored`는 과거 v1 응답의 당시 구조·근거·마스킹 검증을 유지하며 원래 제안을 변경하지 않습니다. 과거 정상 제안의 새 v2 텍스트 제한과 수동 검토 전용 인계는 [4a](15-task-4a-approval.md)·[5b/5c](26-task-5bc-execution.md)를 따릅니다.

부동소수점 파싱에서 원문 정밀도를 유지해 `1.0000000000000001`이 1로 반올림되어 통과하지 않게 합니다. 원시 UTF-8 외에 JSON escape로 표현한 잘못된 surrogate도 키·문자열 값 모두에서 거절합니다. 중복 키 거절은 현재 Jackson 예외의 고정 분류 접두사를 사용하는 제한을 코드에 표시했으며 Jackson 변경 시 회귀 검증해야 합니다.

## 실제 전달 근거 대조

가이드 전체 카탈로그나 원래의 긴 스택이 아니라, 해당 `Selection.contextJson`에 실제 포함된 자료만 인용할 수 있습니다.

| 출력 근거 필드 | 대조 대상·조건 |
| --- | --- |
| `stackFrameIndexes` | `/evidence/frames`의 실제 전달 배열 인덱스. 최대 3개, 범위 안의 중복 없는 정수 |
| `causeIndexes` | `/evidence/causes`의 실제 전달 배열 인덱스. 최대 8개, 범위 안의 중복 없는 정수 |
| `guideId`, `guideRevision`, `sectionId` | 세 필드를 함께 제공. `/guides`의 guideId·revision·sectionId 조합과 정확히 일치 |
| `httpLocation` | 실제 전달된 `/httpLocation`의 method·route와 정확히 일치. 임의 URL/라우트를 새 근거로 만들지 않음 |

원본 스택 51번째 위치를 선택해 전달 배열의 0번에 넣었다면 인용 가능한 프레임 인덱스는 0입니다. `sourceIndex`를 그대로 인용하면 거절합니다. cause/HTTP 참조는 프레임이 없는 원인 메시지·예외 없는 5xx도 기존 3a 성공 계약 안에서 검증하기 위한 v1 구체화입니다. 가이드의 등록 여부만으로 미전달 가이드 인용을 허용하지 않습니다.

## 논리 액션과 운영 대상의 경계

`CREATE_ISSUE`는 제공자와 무관한 제안 데이터이며 특정 이슈 서비스나 실제 프로젝트를 채택한 것이 아닙니다. parameters는 `title`, `description`만 허용하고 targetRef는 서버가 구성한 허용 목록과 대조합니다. 빈 허용 목록은 전체 거부이며 기본 대상·임의 URL·와일드카드 허용으로 우회하지 않습니다.

운영 대상·인증 문맥에 맞는 목록 구성은 이후 호출/승인 단계에서 연결해야 합니다. 실제 제공자·자격 증명·외부 어댑터는 Task 5b에서 결정합니다. 이 순수 검증기를 통과해도 사람의 명시적 승인 없이 외부 이슈를 만들지 않습니다.

## 형식 보정과 즉시 폴백

시도 번호는 최초 1, 보정 2로 해석합니다. 순수 판정은 실제 재호출·SDK 설정·예산 예약을 수행하지 않습니다. `correctionBudgetAvailable`은 추가 보정을 위한 여유이며 이미 검증된 정상 응답을 false만으로 뒤집지 않습니다. 남은 시간·비용과 작업 기한·현재 선점의 유효성은 Task 3c의 호출자가 검증하고 영속 시도/예산을 호출 전에 예약해야 합니다.

| 조건 | 판정 |
| --- | --- |
| 최초 시도의 파싱/스키마 형식 오류이며 시간·비용 여유가 확인됨 | 보정 가능. 실제 보정 생성 요청은 최대 1회이며 3c가 실행 |
| 두 번째 실패, 잘못된 시도 번호 또는 예산 부족 | 추가 호출 없이 폴백 |
| 없는 근거·미허용 액션/대상·권한 필드 | 의미/권한 실패. 형식 오류가 함께 있어도 즉시 폴백을 우선 |
| 중복 키 등 모호한 입력 | 보수적으로 보정 대상에서 제외하고 폴백 |
| 제공자 거절·출력 잘림·타임아웃·429·결과 불명확 | 새 생성/보정 호출 없이 폴백 |
| 컨텍스트 실패·유효 근거 부재 | 호출할 자료를 만들거나 추정하지 않고 폴백 |

폴백은 정상 분석 DTO와 분리하고 고정 원인 코드·수동 확인 안내를 사용합니다. 근본 원인·신뢰도·승인 가능한 액션을 꾸며내지 않습니다. 이 단계에서의 보정 가능 판정은 실제 유료 호출을 이벤트당 두 번 이하로 영속 보장했다는 뜻이 아닙니다. 재시작·선점 경쟁·SDK 숨은 재시도·결과 확인과 DB 최종 저장은 Task 3c의 별도 검증 범위입니다.

권한 필드는 ownerId·isApproved 등 명시한 별칭과 대소문자/밑줄/하이픈 변형을 입력 전체에서 검사하며, 액션과 parameters는 허용 필드 외의 키도 즉시 거절합니다. 정상 응답의 필수 표시 필드가 누락됐어도 이 판정을 형식 보정으로 낮추지 않습니다.

## 검증 기준과 실행 기록

이번 단계의 필수 검증은 다음과 같습니다.

- 실제 3a 선택 결과에서 프레임/가이드·원인 단독·HTTP 위치 단독의 정상 결과 수용.
- 원본/전달 인덱스 혼동·미전달 가이드·잘못된 revision/section·없는 원인·HTTP 위치 불일치 차단.
- 구조·필수값·추가/중복 키·타입·Unicode·크기·숫자/신뢰도 경계와 반환 전 마스킹.
- 형식 실패와 의미/권한 실패 혼재 시 즉시 폴백, 빈 대상 목록·임의 액션/대상 차단.
- 최초 보정 가능/보정 성공/재실패 및 거절·잘림·타임아웃·429·결과 불명확·예산 부족 판정.
- 기존 접수·전송 멱등성·fp1/ctx1 테스트 회귀, 기본 test/build와 문서 정합성 확인.

2026년 12월 6일, 최종 코드·스키마·테스트를 동결한 뒤 독립 검증 담당이 다음을 확인했습니다.

| 검사 | 실제 결과 |
| --- | --- |
| 신규 Task 3b 테스트 | 출력 검증 18개·보정/폴백 판정 7개. 실제 3a 선택 결과·위 경계·혼합 위반·정상 DTO 왕복 포함 |
| 전체 기본 테스트·빌드 | JDK 21·Wrapper 9.8.1, `:apps:server:test build --rerun-tasks --console=plain` 직접 실행. 64개·실패/오류/건너뜀 0, 종료 코드 0 |
| 패키징·의존성 | bootJar에 고정 v1 스키마·networknt 3.0.9·기존 Jackson core/databind 3.1.5 포함, YAML 모듈 없음 |
| 독립 검토 보완 | ownerId/isApproved 권한 별칭+동시 형식 오류의 즉시 폴백, 선택 근거 NON_EMPTY 직렬화·동일 v1 왕복을 보완 후 재검증 |
| 로컬 실행 증거 | `build/verification/task-3b-review/`의 명령 로그·종료 코드·JUnit 요약, 구현/독립 검증의 파일 해시. Git 제외 생성물 |
| MySQL·외부 연결 | 이번 로컬 검사에서 별도 MySQL 36개는 재실행하지 않음. 실제 모델·영속 결과/상태 전이·Slack·외부 액션 실행도 미연결 |

기존 MySQL 검증은 [Task 3a 기록](11-task-3a-context.md), 해당 변경 커밋의 원격 회귀 결과는 [검증 CI](../../.github/workflows/verify.yml)와 [Actions 실행 목록](https://github.com/hwaiplay/aegis-triage/actions/workflows/verify.yml)을 기준으로 확인합니다. 과거 36개 통과를 이번 로컬 실행으로 보고하지 않습니다. 실제 모델의 분석 정확도·재시작 후 유료 호출 상한·DB 최종 확정은 위 결과로 완료 처리하지 않습니다.

초기 구현자 테스트의 한 실패는 3a가 실제 전달한 프레임 수를 잘못 가정한 사례였습니다. 기대값을 완화하는 대신 전달 배열 범위 밖 인덱스와 원본 sourceIndex의 혼동을 검증하도록 재현 입력을 고쳤고, 최종 독립 실행에서 해당 계약을 다시 확인했습니다.
