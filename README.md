# aegis-triage

[![Verify](https://github.com/hwaiplay/aegis-triage/actions/workflows/verify.yml/badge.svg)](https://github.com/hwaiplay/aegis-triage/actions/workflows/verify.yml)
![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.1-6DB33F?logo=springboot&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.4.11-4479A1?logo=mysql&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-9.8.1-02303A?logo=gradle&logoColor=white)

**사다리 서비스에서 생긴 오류를 모아 정리하고, 원인 확인과 대응 판단을 돕는 서버를 만들고 있습니다.**

오류가 발생했을 때 운영자가 매번 긴 로그를 읽는 일을 줄이는 것이 목표입니다. 이름의 **triage(트리아지)**는 여러 문제를 살펴보고 무엇부터 확인할지 정리하는 과정을 뜻합니다.

> **지금 되는 일:** 오류 보고를 안전하게 받고, 같은 오류를 묶고, 발생 횟수를 저장·조회합니다.
>
> **앞으로 만들 일:** AI가 원인을 분석하고 Slack으로 알려 주며, 사람이 승인한 후속 작업을 실행합니다.
>
> 실제 사다리 운영 서비스 연결과 앱 배포는 아직 하지 않았습니다.

## 프로젝트 정보

| 항목 | 내용 |
| --- | --- |
| 서비스 형태 | 오류 웹훅을 받는 백엔드 API 서버. 첫 버전에는 웹 화면이 없음 |
| 첫 연동 대상 | 사다리 운영 환경의 처리되지 않은 예외와 HTTP 5xx. 실제 전송 연결은 예정 |
| 현재 구현 | 인증·입력 제한·마스킹·접수/조회, 전송 멱등성, 600초 중복 집계, AI 분석용 핵심 근거 보존 |
| 개발 방식 | 사람이 목표·범위를 정하고 AI의 진행·기획·구현·독립 검증 역할을 분리 |
| 실행 상태 | 로컬 서버와 전용 MySQL 검증. 실제 AI 호출·Slack·승인/실행·앱 운영 배포는 미구현 |
| 저장소 구성 | `apps/server`, 기본 패키지 `io.aegistriage` |

## 기술 스택

| 구분 | 적용 기술과 범위 |
| --- | --- |
| Backend | Java 21, Spring Boot 4.1.1, Spring MVC, Jakarta Bean Validation |
| Data | Spring Data JPA, MySQL 8.4.11, MySQL Connector/J, HikariCP |
| Schema | Flyway 12.4.0, V1·V2 변경 이력. 서버 실행과 분리한 관리 명령 |
| Build | Gradle Wrapper 9.8.1, Java toolchain 21 |
| Test | JUnit Jupiter, Spring Boot 테스트, 실제 HTTP·MySQL 통합 테스트 |
| Verification | GitHub Actions, 일회용 MySQL 서비스와 실행 증거 보관. main push 최초 검증 성공. [실행 기록](docs/development-planning/12-ai-verification.md#원격-ci-최초-검증-기록) |

AI 제공자·모델은 아직 정하지 않았으며 Redis도 도입하지 않았습니다. 버전·프로필과 구현 상태의 기준은 [기술 스택 문서](docs/development-planning/01-tech-stack.md)입니다.

## 어떤 문제를 해결하나요?

예를 들어 사다리에서 10분 안에 같은 DB 연결 오류가 100번 발생했다고 해 봅시다. 운영자는 같은 오류 로그를 반복해서 읽어야 하고, 이를 매번 AI에 보내면 비용도 반복해서 듭니다.

이지스는 이 오류들을 보고 **“같은 문제로 보입니다. 지금까지 100번 발생했습니다.”**라고 묶어 주는 역할을 합니다. 이후에는 AI가 정제된 로그와 등록된 대응 가이드를 참고해 원인 후보와 확인할 일을 제안하도록 만들 예정입니다.

첫 실제 연동 대상은 **사다리 운영 환경**입니다. 처리되지 않은 예외와 서버 오류인 HTTP 5xx를 수집 대상으로 정했습니다. 단순 경고(WARN), 정상적인 업무 분기, HTTP 4xx는 첫 버전의 수집 대상에서 제외합니다.

## 완성되면 이렇게 사용합니다

아래는 **완성 목표**입니다. 현재 구현된 구간과 개발 예정 구간을 함께 표시했습니다.

```mermaid
flowchart LR
    S["사다리에서 오류 발생<br/>실제 연결 예정"] --> R["출처 확인·민감정보 가리기<br/>현재 구현"]
    R --> D["같은 오류 묶기·횟수 저장<br/>현재 구현"]
    D -. "새 오류만" .-> A["AI 원인 분석·Slack 알림<br/>개발 예정"]
    A -.-> H["사람이 확인·승인<br/>허용된 후속 작업 실행 예정"]
```

1. **사다리가 오류 보고를 보냅니다.** 어느 서비스에서 언제, 어떤 오류가 났는지 이지스에 전달합니다. 이 자동 전달을 웹훅이라고 합니다. 사다리 쪽의 실제 전송 연결은 앞으로 추가합니다.
2. **이지스가 보고를 정리합니다.** 등록된 출처인지 확인하고, 비밀번호·인증 키·개인정보는 `***`로 가립니다. 같은 오류가 반복되면 같은 문제로 묶습니다.
3. **AI가 확인할 내용을 제안합니다.** 필요한 오류 위치와 원인 정보, 등록된 가이드만 전달합니다. “원인은 이것으로 추정되며, 이 항목을 확인하세요”라는 결과를 만드는 단계입니다. 아직 실제 AI를 연결하지 않았습니다.
4. **운영자가 알림을 보고 결정합니다.** Slack 알림을 받은 사람이 내용을 확인하고 승인해야 외부 이슈 생성 같은 허용된 작업을 실행하도록 만들 예정입니다. 구체적인 첫 후속 작업과 연동 서비스는 아직 정하지 않았습니다.

AI의 추정만으로 운영 환경을 바꾸지 않습니다. 첫 버전에는 자동 코드 수정·Git PR 생성·자율 배포·웹 대시보드를 포함하지 않습니다. 초기 승인 방식은 별도 승인 API이며 Slack 직접 승인 버튼도 현재 범위에 없습니다.

## 같은 오류가 여러 번 오면 어떻게 하나요?

**같은 오류가 다시 발생한 것**과 **같은 보고서를 다시 보낸 것**을 구분합니다.

| 상황 예시 | 이지스의 처리 |
| --- | --- |
| 12:00에 처음 보는 오류가 보고됨 | 새 사건을 만들고 발생 횟수 1회로 시작 |
| 12:01에 같은 종류의 오류가 다시 발생함 | 같은 사건에 연결하고 발생 횟수를 2회로 올림 |
| 전송 확인이 안 돼 12:01의 보고서를 그대로 다시 보냄 | 이미 받은 결과만 반환. 발생 횟수는 2회 유지 |
| 같은 보고서 번호인데 내용을 바꿔 보냄 | 충돌로 거절. 기존 내용과 횟수 유지 |
| 처음 접수한 시각에서 정확히 10분이 지난 뒤 새 오류 발생이 보고됨 | 새 사건을 만들고 새 집계를 1회부터 시작 |

같은 오류인지 판단할 때는 오류 종류와 발생 위치 등을 비교합니다. 매번 달라지는 요청 번호·시각·줄 번호 때문에 다른 오류로 오해하지 않도록 정리한 비교값을 **Fingerprint(지문)**라고 부릅니다.

10분은 첫 접수부터 고정입니다. 중간에 오류가 계속 들어와도 종료 시각을 뒤로 미루지 않습니다. AI 연결 이후에도 이 구간의 같은 오류를 매번 새로 분석하지 않도록 하는 기준입니다.

## 지금 어디까지 만들었나요?

현재는 **“오류를 안전하게 접수하고 같은 문제를 묶는 부분”을 완료했고, AI에게 전달할 자료를 준비하는 단계**입니다.

| 단계 | 쉬운 설명 | 현재 상태 |
| --- | --- | --- |
| Task 1 | 서버가 시작되는 기본 틀 만들기 | 완료 |
| Task 2a | 오류와 처리 기록을 저장할 DB 준비 | 완료 |
| Task 2b | 출처 확인, 민감정보 가리기, 오류 접수·조회 | 완료 |
| Task 2c | 같은 오류를 10분 동안 묶고 횟수 세기 | 완료 |
| Task 3a | AI에게 줄 핵심 오류 위치·원인 보존과 자료 선택 준비 | 핵심 근거의 접수·DB 저장·재시작 검증 완료. 실제 AI 분석은 다음 단계 |
| Task 3b·3c | AI 결과 검사, 실제 AI 호출, 실패 처리와 결과 저장 | 개발 예정 |
| Task 4 | 분석 결과를 승인 대기 상태로 만들고 Slack에 알리기 | 개발 예정 |
| Task 5 | 사람의 승인·반려를 받고 허용된 후속 작업 실행 | 개발 예정 |

이제 새 오류를 받을 때 긴 로그 뒤쪽의 핵심 원인과 오류 위치도 내부 자료로 보존합니다. 일반 조회 화면에 해당 내부 필드를 추가하지 않으며, 자료가 부족하면 그 사실을 표시합니다. 실제 AI가 분석하거나 폴백 완료 상태를 만드는 기능은 아직 없습니다.

다음 작업은 **Task 3b에서 AI 답변의 형식·근거를 검사하는 규칙과 분석 실패 시 안내 형식을 만드는 것**입니다. 실제 AI 모델 연결은 그다음 Task 3c에서 진행합니다.

## 핵심 구현과 검증 근거

아래는 현재 코드에서 동작하는 내용입니다. 실제 사다리 운영 트래픽의 성능·비용을 측정한 결과는 아닙니다.

| 해결 과제 | 적용 내용 | 확인한 결과 |
| --- | --- | --- |
| 인증되지 않은 보고와 민감정보 저장 | 출처별 API Key 검증, 중첩 JSON·문자열 마스킹, 요청·필드 크기 제한 | 인증 실패 시 DB 쓰기 없음, 정제 데이터만 저장·조회. [접수/조회 검증](docs/development-planning/09-task-2b-intake.md) |
| 재전송과 새 오류를 같은 중복으로 처리하는 문제 | 발생 ID·본문 HMAC과 오류 Fingerprint를 분리 | 같은 보고의 재전송은 횟수 유지, 새 발생만 600초 구간에서 집계. [지문/쿨다운 검증](docs/development-planning/10-task-2c-fingerprint.md) |
| 동시 유입과 부분 저장 | 출처 행 잠금, 이벤트·그룹·상태 이력의 단일 트랜잭션 | 동시 요청 횟수·버전 정합성과 이력 저장 실패 시 전체 롤백 확인. [서비스](apps/server/src/main/java/io/aegistriage/triage/web/TriageEventService.java) · [통합 테스트](apps/server/src/integrationTest/java/io/aegistriage/triage/web/TriageIntakeIntegrationTests.java) |
| 긴 스택에서 핵심 원인이 잘리는 문제 | 마스킹 후 절단 전에 핵심 원인·프레임을 별도 내부 자료로 보존 | DB 저장·재시작 후 보존, 일반 조회에서 내부 필드 비노출. [Task 3a 검증](docs/development-planning/11-task-3a-context.md) |

### 1. 저장 전에 출처와 입력을 확인

웹훅은 출처별 `X-Aegis-Webhook-Key`, 조회는 별도 운영자 인증을 사용합니다. 인증되지 않은 요청은 저장 처리로 넘어가지 않습니다. 접수할 때는 메시지뿐 아니라 중첩 객체·배열의 민감 키, 인증 문자열과 쿼리 파라미터도 마스킹합니다. 한글·이모지의 문자 경계와 UTF-8 바이트 상한을 함께 확인해 정제 데이터를 저장합니다.

[인증 필터](apps/server/src/main/java/io/aegistriage/triage/web/TriageAccessFilter.java) · [입력 처리](apps/server/src/main/java/io/aegistriage/triage/web/WebhookPayload.java) · [마스킹](apps/server/src/main/java/io/aegistriage/triage/web/SensitiveDataMasker.java) · [API 컨트롤러](apps/server/src/main/java/io/aegistriage/triage/web/TriageEventController.java)

### 2. 전송 멱등성과 오류 중복을 분리

먼저 **같은 출처·발생 ID의 재전송인지** 확인합니다. 본문 HMAC이 같으면 기존 결과를 `200`으로 반환하고, 다르면 `409`로 거절합니다. 이 경우 발생 횟수는 증가하지 않습니다.

새 발생일 때만 Fingerprint를 비교합니다. 마스킹 후·절단 전에 예외와 원인 체인, 우선 선택한 애플리케이션 프레임 최대 3개를 사용하며 요청 ID·시각·줄 번호 등 동적 값은 정규화합니다. 활성 구간의 같은 지문은 `200/DUPLICATED`, 처음 또는 만료 후의 새 대표는 `202/RECEIVED`가 됩니다. 서버 UTC 접수 시각에서 정확히 600초가 되면 새 구간을 시작하고, 중복으로 만료 시각을 연장하지 않습니다.

[Fingerprint v1](apps/server/src/main/java/io/aegistriage/triage/web/FingerprintV1.java) · [접수·집계 트랜잭션](apps/server/src/main/java/io/aegistriage/triage/web/TriageEventService.java) · [V2 스키마](apps/server/src/main/resources/db/migration/V2__add_fingerprint_cooldown_groups.sql)

### 3. 핵심 근거를 보존하고 부족한 자료는 표시

스택 상위 50줄 밖에 있는 `Caused by`와 애플리케이션 프레임도 접수 시점에 찾아 기존 저장 JSON의 내부 자료로 보존합니다. 일반 조회에서는 내부 필드를 숨기고, 제한 안에 핵심 자료를 담을 수 없으면 근거 부족을 표시합니다.

등록된 가이드와 토큰·바이트 예산 안에서 분석 자료를 고르는 순수 계약도 만들었습니다. 이 선택 로직은 아직 실제 분석 작업·모델에 연결하지 않았으며, 근거 부족 표시를 곧바로 `FALLBACK_COMPLETED` 상태로 바꾸지는 않습니다.

[핵심 근거 보존](apps/server/src/main/java/io/aegistriage/triage/web/TriageEvidence.java) · [컨텍스트 선택 계약](apps/server/src/main/java/io/aegistriage/triage/web/TriageAnalysisContext.java) · [재시작 검증](apps/server/src/integrationTest/java/io/aegistriage/triage/web/TriageRestartIntegrationTests.java)

## AI가 틀리거나 응답하지 않으면요?

AI 응답을 그대로 믿지 않고 필요한 항목과 근거가 있는지 검사하도록 설계했습니다. 근거가 부족하거나 AI가 응답하지 않으면, 내용을 지어내는 대신 **“자동 분석을 완료하지 못했으니 사람이 확인해 주세요”**라는 안내로 전환할 예정입니다. 이를 폴백이라고 합니다.

이때도 승인 가능한 작업을 임의로 만들지 않습니다. Slack 전달 실패 역시 이미 저장한 오류를 없애거나 같은 오류를 처음부터 다시 처리하는 이유로 삼지 않도록 설계했습니다. 이 분석·알림 실패 처리는 앞으로 구현할 범위입니다.

## 어디에서 실행하나요?

개발·테스트용 MySQL DB는 **Mac mini**에 준비했습니다. 사다리와 같은 장비를 쓰더라도 DB·계정·저장 공간은 이지스 전용으로 분리합니다.

현재 서버는 개발 환경에서 실행하고 테스트합니다. 앱을 Mac mini에 배포하거나 인터넷에서 오류를 받는 경로를 여는 작업은 아직 하지 않았습니다. 최종적으로는 같은 장비에서 앱과 DB를 운영하는 구성을 계획하고 있습니다.

프로젝트 요구사항은 [SPEC.md](SPEC.md), 안전·비용·승인 기준은 [POLICY.md](POLICY.md)에 정리했습니다. 첫 버전의 보관 기준은 사건의 마지막 주요 처리부터 30일이며, 실제 자동 삭제 기능은 아직 만들지 않았습니다.

## AI와 어떻게 개발하나요?

이 프로젝트는 사람이 목표와 범위를 정하고 **진행 → 기획 → 구현 → 독립 검증 → 수정 또는 승인** 순서로 개발합니다. 여기서 말하는 AI는 개발을 돕는 에이전트입니다. 앞으로 제품 안에서 장애를 분석할 AI와 사람의 승인 API는 별개입니다.

| 역할 | 하는 일 | 지켜야 할 경계 |
| --- | --- | --- |
| 진행 | 사람의 요청을 확인하고 작업·파일 담당자를 정해 결과 취합 | 실행 증거 없는 승인을 대신 내리지 않음 |
| 기획 | 기존 명세에서 변경 범위·실패 조건·완료 기준 도출 | 구현 파일을 수정하지 않음 |
| 구현 | 정해진 범위의 코드·테스트·설정·문서 작성과 자체 검사 | 자기 변경의 독립 검증 승인을 내리지 않음 |
| 독립 검증 | 다른 스레드에서 명세·코드·테스트를 읽고 필요한 검사 직접 실행 | 소스·테스트·설정을 고치지 않고 수정 요청과 실행 증거를 전달 |

기존 명세와 작은 Task 분할을 재사용하고, 실패·권한·중복·상태 전환을 테스트로 확인합니다. 검증 담당은 대상 SHA 또는 미커밋 파일 해시, 명령·종료 코드·로그·미실행 항목을 남깁니다. 수정 요청이 나오면 구현 담당이 고친 뒤 새 대상을 다시 검증합니다. 테스트를 삭제하거나 기대값을 약하게 바꿔 실패를 숨기지 않습니다.

단순 문서·오타 수정에는 네 역할을 모두 강제하지 않습니다. 여러 에이전트가 같은 파일을 동시에 수정하거나 같은 작업 트리에서 Gradle·DB 테스트를 동시에 실행하지 않으며 별도 에이전트 프레임워크는 설치하지 않았습니다. 상세 기준은 [AI 개발 지침](docs/development-planning/04-ai-development.md#역할-분리와-순차-인계)을 따릅니다.

### 테스트와 CI의 현재 상태

| 구분 | 확인한 범위 |
| --- | --- |
| 기존 제품 검증 기록 | 기본 테스트 39개·실제 MySQL 통합 테스트 36개·build 통과. [Task 3a 기록](docs/development-planning/11-task-3a-context.md) |
| 독립 검증 도입 시 로컬 재실행 | 기본 테스트 39개·build 직접 실행 통과. MySQL 통합 36개는 이 로컬 실행에서 재수행하지 않음 |
| CI 설정 검증 | Action 문법과 Bash 문법, 성공/실패 종료 코드 전달 검사 통과. CI MySQL 컨테이너 전체 실행을 대신하지 않음 |
| GitHub 원격 실행 | main push 최초 실행에서 기본 39개·MySQL 통합 36개·build 통과와 보고서 보관 확인. [검증 대상·증거·남은 확인](docs/development-planning/12-ai-verification.md#원격-ci-최초-검증-기록). 필수 상태 검사·PR 승인에 의한 병합 차단은 아직 미적용 |

[검증 CI](.github/workflows/verify.yml)는 PR·main push·수동 실행에서 기본 테스트/빌드와 별도 MySQL 통합 테스트를 수행합니다. DB는 GitHub 실행기 안의 일회용 서비스로 Mac mini와 연결하지 않으며, 실행 SHA·명령·종료 코드·로그·XML/HTML 보고서를 성공/실패 시 14일 보관합니다. 확인한 성공은 실행 기록에 명시한 SHA에 한정하며 이후 변경의 통과를 보장하지 않습니다. PR 이벤트와 실제 원격 실패 경로는 아직 검증하지 않았습니다.

[검증 실행 가이드](docs/development-planning/12-ai-verification.md)에서 인계 양식과 실행·보관·승인 기준을 확인할 수 있습니다. 실제 AI 모델을 도입할 때는 분석 정확도와 근거·안전성을 확인하는 별도 평가 사례도 준비합니다.

## 문서 찾기

| 알고 싶은 내용 | 문서 |
| --- | --- |
| 무엇을 만들고 어떤 순서로 구현하는가 | [SPEC.md](SPEC.md) |
| 인증·비용·민감정보·폴백·사람 승인 기준 | [POLICY.md](POLICY.md) |
| 환경·버전·프로필과 현재 구현 상태 | [기술 스택](docs/development-planning/01-tech-stack.md) |
| 소스 변경 전에 읽을 규칙 | [AGENTS.md](AGENTS.md) · [코딩 규칙 안내](docs/development-planning/02-coding-rules.md) |
| AI 역할 분리와 실행 증거 | [AI 개발 지침](docs/development-planning/04-ai-development.md) · [검증 실행 가이드](docs/development-planning/12-ai-verification.md) |
| 저장·접수·지문·분석 자료 구현 | [Task 2a](docs/development-planning/08-task-2a-persistence.md) · [Task 2b](docs/development-planning/09-task-2b-intake.md) · [Task 2c](docs/development-planning/10-task-2c-fingerprint.md) · [Task 3a](docs/development-planning/11-task-3a-context.md) |
| DB 운영 기록과 목표 배포 구조 | [DB 운영](docs/development-planning/07-mac-mini-database.md) · [배포 가이드](docs/development-planning/05-deployment-architecture.md) |
| 전체 문서와 보안 검토 범위 | [문서 안내](docs/README.md) · [보안 정책](SECURITY.md) |

## 개발자용 실행·구조·상세 문서

이 아래는 직접 코드를 실행하거나 구현 내용을 확인할 때 필요한 설명입니다.

<details>
<summary>기술 스택과 프로젝트 구조 펼치기</summary>

Java 21, Spring Boot 4.1.1, Gradle Wrapper 9.8.1, Spring MVC, Spring Data JPA, MySQL Connector/J를 사용합니다. 서버는 `apps/server`, 기본 패키지는 `io.aegistriage`입니다. 실제 버전과 프로필은 [기술 스택](docs/development-planning/01-tech-stack.md)을 따릅니다.

```text
aegis-triage/
├─ apps/server/
│  ├─ build.gradle
│  └─ src/
│     ├─ main/java/io/aegistriage/AegisTriageApplication.java
│     ├─ main/java/io/aegistriage/triage/
│     ├─ main/resources/application*.yml
│     ├─ main/resources/db/migration/ (V1·V2)
│     ├─ test/java/io/aegistriage/
│     ├─ integrationTest/java/io/aegistriage/triage/
│     └─ database/java/io/aegistriage/database/
├─ compose.infra.yml
├─ gradle/wrapper/
├─ gradlew
├─ gradlew.bat
└─ settings.gradle
```

</details>

<details>
<summary>실행·DB·개발 문서 펼치기</summary>

## 실행

JDK 21을 설치하고 `JAVA_HOME`을 해당 JDK 경로로 지정합니다. IntelliJ IDEA에서는 프로젝트 루트를 열고 Gradle JVM을 JDK 21로 선택합니다.

Windows PowerShell에서 프로젝트 루트를 기준으로 실행합니다.

```powershell
.\gradlew.bat build
.\gradlew.bat :apps:server:bootRun
```

macOS/Linux에서는 최초에 `chmod +x gradlew`를 실행한 뒤 `./gradlew build`, `./gradlew :apps:server:bootRun`을 사용합니다. 최초 실행 시 Gradle과 의존성을 내려받을 네트워크 연결이 필요합니다.

기본 `local` 프로필은 DB 연결 없이 `127.0.0.1:8080`에서 서버를 시작합니다. 포트는 `SERVER_PORT` 환경 변수로 변경할 수 있습니다. local에는 업무 API가 없으므로 `/`와 접수/조회 경로에 404를 반환합니다. Task 2b API는 인증 설정이 있는 db 프로필에서만 활성화됩니다.

## MySQL DB와 테이블 명세

Mac mini의 전용 MySQL 8.4.11에 개발 DB `aegis_triage_dev`와 테스트 DB `aegis_triage_test`를 생성했습니다. 각각 `TM_TRIAGE_SOURCE`, `CT_TRIAGE_EVENT`, `TH_TRIAGE_EVENT_STATE`, `TB_TRIAGE_FINGERPRINT` 4개 업무 테이블·51개 컬럼이 있으며 사다리의 DB·계정·볼륨과 분리했습니다.

- [DB 테이블 명세 Google 스프레드시트](https://docs.google.com/spreadsheets/d/1Er3NLF9nEoH5pnN64bS_woVgkbQTWoC7F4RCZgc3LGg/edit): Task 2a/V1 당시 3개 테이블·39개 컬럼·키/제약 기록. 추가된 V2는 아래 구현 문서 기준
- [Mac mini DB 접근·운영·검증 기록](docs/development-planning/07-mac-mini-database.md): SSH 터널, 비밀 파일 위치, 권한·변경 이력과 미검증 범위
- [V2 지문 그룹 SQL](apps/server/src/main/resources/db/migration/V2__add_fingerprint_cooldown_groups.sql)과 [Task 2c 구현/검증](docs/development-planning/10-task-2c-fingerprint.md)
- [적용 SQL](apps/server/src/main/resources/db/migration/V1__create_triage_intake_tables.sql): 양쪽 DB에 수동 적용 후 Flyway 버전 1 기준선으로 편입한 V1

`AEGIS_DB_URL`, `AEGIS_DB_USERNAME`, `AEGIS_DB_PASSWORD`와 [Task 2b 필수 인증/HMAC 설정](docs/development-planning/09-task-2b-intake.md#인증과-필수-설정)을 전용 실행 환경에 주입한 뒤 아래 명령을 사용할 수 있습니다. 비밀값을 CLI 인자로 전달하지 않습니다. Spring db 프로필의 실제 MySQL 연결·JPA 매핑·저장/조회·롤백·UTC 왕복 검증을 완료했습니다.

```powershell
.\gradlew.bat :apps:server:bootRun --args="--spring.profiles.active=db"
```

`AEGIS_DB_URL`은 전용 DB를 가리키는 JDBC URL입니다. 원격 DB는 해당 환경에 맞게 TLS와 인증서 검증을 구성합니다. 연결 정보에 기본 비밀번호는 없으며 JPA는 `ddl-auto: validate`로 스키마 변경을 수행하지 않습니다. `local`과 `db` 프로필을 함께 활성화하지 않습니다.

Entity·Repository는 각각 4개입니다. 기본 test 39개와 별도 MySQL integrationTest 36개·build가 통과했습니다. 지문/경계·동시성·롤백·V1→V2 승격·재시작을 포함하며 6개 필수 테스트 환경 변수와 빈 승격 전용 DB 준비는 [Task 2c 기록](docs/development-planning/10-task-2c-fingerprint.md)을 따릅니다. 실제 MySQL 테스트는 아래 명령으로 따로 실행하고 필수 테스트 환경 변수가 없으면 실패합니다.

```powershell
.\gradlew.bat :apps:server:integrationTest
```

Flyway 12.4.0은 서버 실행과 분리된 관리 도구입니다. 명시적 dbMigrate·dbValidate·dbBaseline 명령, 실행/테스트 설정과 기존 V1 편입 절차는 [Task 2a 저장 구현](docs/development-planning/08-task-2a-persistence.md)을 따릅니다. 업무 테이블 4개 외에 공식 flyway_schema_history 관리 테이블 1개가 각 DB에 있습니다. 수집 인증·마스킹·입력 제한·전송 멱등성·접수/조회는 구현했습니다. V2 지문 그룹·600초 중복/횟수 집계도 구현했습니다. 실제 사다리 수집기 연결·AI·Slack·승인·앱 배포는 아직 없습니다.

## 개발 규칙과 AI 작업

AI 개발을 시작할 때 [AGENTS.md](AGENTS.md)를 읽고 실제 변경 영역의 [코딩 규칙](docs/development-planning/02-coding-rules.md)을 적용합니다. 규칙은 로파이 아뜰리에의 백엔드 기준을 이 프로젝트에 맞게 이관했습니다.

역할 분리·실행 증거·CI의 현재 상태는 위의 [AI 개발 방식](#ai와-어떻게-개발하나요)을 참고합니다. 실행과 인계의 상세 절차는 [검증 실행 가이드](docs/development-planning/12-ai-verification.md)에 있습니다.

- [Task 3a 컨텍스트 계약](docs/development-planning/11-task-3a-context.md): 핵심 근거 접수/저장·조회 비노출·용량 부족 표시·순수 가이드/토큰 선택과 미연결 범위
- [Task 2c 지문/쿨다운 구현](docs/development-planning/10-task-2c-fingerprint.md): 정규화·V2·집계/보관·테스트 설정
- [Task 2b 접수/조회 구현](docs/development-planning/09-task-2b-intake.md): 인증 환경 변수·입력/마스킹 계약·실제 검증 범위
- [SPEC.md](SPEC.md): 트리아지 요구사항·상태 전이·모델/API 초안과 단계별 완료 기준
- [POLICY.md](POLICY.md): 기능 도입 시 적용할 인증·중복/비용·마스킹·폴백·승인 운영 기준
- [배포 아키텍처 가이드](docs/development-planning/05-deployment-architecture.md): 사다리와 같은 Mac mini·Docker·GHCR·자체 실행기 배포 목표와 준비·검증·복구 기준
- [기술 스택과 구현 상태](docs/development-planning/01-tech-stack.md)
- [AI 개발 지침](docs/development-planning/04-ai-development.md)
- [보안 정책](SECURITY.md)
- [전체 문서 안내](docs/README.md)

</details>
