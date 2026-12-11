# Aegis Triage

[![Verify](https://github.com/hwaiplay/aegis-triage/actions/workflows/verify.yml/badge.svg)](https://github.com/hwaiplay/aegis-triage/actions/workflows/verify.yml)
![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.1-6DB33F?logo=springboot&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.4.11-4479A1?logo=mysql&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-9.8.1-02303A?logo=gradle&logoColor=white)

**백엔드 장애 이벤트를 수집·집계하고, 제한된 비용 안에서 AI 분석 또는 안전한 폴백을 저장하는 트리아지 서버입니다.**

운영 오류는 한 번의 장애에서도 여러 요청에 걸쳐 반복됩니다. Aegis Triage는 전송 재시도와 실제 재발생을 구분하고, 민감정보를 제거한 이벤트를 사건 단위로 묶습니다. 이후 이 자료를 바탕으로 원인 후보와 대응 방안을 제안하고, 사람이 승인한 변경만 실행하는 것이 목표입니다.

첫 연동 대상은 **사다리 운영 환경의 처리되지 않은 예외와 HTTP 5xx**입니다. 접수·중복 집계·AI 분석·Slack 알림과 사람의 승인 후 GitHub 이슈 생성까지 구현했습니다. 제품 기본값과 실제 운영 활성화, 대역 테스트와 실제 연동 증거는 아래에서 구분합니다.

[현재 상태](#현재-구현과-운영) · [운영·장애 대응](docs/development-planning/31-operations-runbook.md) · [아키텍처](#시스템-아키텍처) · [핵심 설계](#핵심-설계) · [데이터 모델](#데이터-모델) · [API](#api-계약) · [검증](#검증과-ci) · [실행](#실행-방법) · [AI 개발 방식](#ai-개발-방법)

## 현재 구현과 운영

기준일: 2026년 12월 11일 KST. 이 절은 현재 상태의 요약이며, 운영 적용·백업·복원과 후속 관찰의 실행 증거는 [30 운영 기록](docs/development-planning/30-retention-cleanup.md)을 기준으로 합니다. 개별 Task 문서의 당시 off·테스트 수·스키마 버전은 역사 기록입니다.

| 구분 | 확인한 상태와 범위 |
| --- | --- |
| 저장소 구현 | Task 2 접수/조회·전송 멱등성·600초 지문 집계, Task 3 근거/출력 검증·AI 호출/비용 예약, Task 4 제안 구성/Slack, Task 5 사람의 결정/승인 후 GitHub 실행, Task 6 보관 점검/제한 정리 |
| 현재 운영 | V8·`issues`·검증 소스 `7f73658`의 한국어 생성 앱. 제한 AI·제안 구성·Slack·승인 결정·승인 후 실행 활성화, 무료 폴백 전용 모드 비활성. Mac mini loopback 18080·전용 MySQL/TLS·비공개 Tailnet 수집이며 공개 수신 경로는 비활성 |
| 실제 연동 검증 | 사다리 수집기의 합성 오류로 AI/Slack 도착과 중복·재시작 무추가를 확인한 범위는 [25 기록](docs/development-planning/25-operational-ai.md), 새 고정 제안에 사람의 명시적 승인 후 합성 이슈 1건 생성·재전송 무추가는 [27 기록](docs/development-planning/27-operational-github.md). 배포 WAR의 처리기·필터·수집기를 거친 [통제 예외 1사례](docs/development-planning/31-operations-runbook.md#6-통제-예외의-실제-ai슬랙-검증)는 진단 근거·Slack 도착·중복 억제를 확인했으며 자연 장애 품질 평가와 구분 |
| 한국어 생성 실검증 | 12월 11일 새 합성 대표 1건에서 설명 5필드의 한국어와 기술 식별자 보존·실제 Slack 1개를 확인. 생성 1회·형식 보정 0회·앱 정산액 USD 0.00027880. 이번에는 중복/재시작 검증·승인 API·GitHub 실행을 하지 않음. [실제 결과와 한계](docs/development-planning/31-operations-runbook.md#7-한국어-생성과-실제-slack--2026년-12월-11일) |
| 12월 10일 보관·백업 관찰 | 교정본 재등록 후 정기 정리 runs=16·최근 종료 0/SUCCESS·후보 0건. 12월 10일 17:31 KST 새 정기 백업 생성, 18:13 KST PC 실제 자동 수신 SUCCESS/copied=1 확인. 당시 Mac/PC 암호문·manifest 4쌍을 보존하고 새 파일을 두 격리 MySQL에 복원해 V8 전체 구조·데이터 일치 확인 |
| 남은 운영 검증 | 실제 만료 내용 삭제·지속 부하·공개 배포/CD·전체 재해복구는 미검증이며 [자연 장애 진단 품질](docs/development-planning/31-operations-runbook.md#5-분석알림-품질-기준선과-다음-평가)은 미평가. PC 로그인/가동에 따른 수신 지연과 개인키 단일 PC 보관 한계 유지. [개인키 추가 보관·유실 복구 준비](docs/development-planning/28-automatic-backups.md#개인키-추가-보관과-유실-복구-준비--미실행)는 문서만 작성했으며 실제 추가 보관은 미실행 |

제품의 AI·Slack·승인/실행은 기본 off이며 위 운영 활성화와 다릅니다. `local`은 DB 없이 실행하고 `prod`는 DB TLS를 요구합니다. 한국어 생성 소스의 [Verify #31](https://github.com/hwaiplay/aegis-triage/actions/runs/48755596125)은 기본 164개·MySQL 136개와 build를 통과했습니다. 실제 앱 교체·V8/기존 데이터·정리 핀/복구 하한·예약 보존은 [30 운영 기록](docs/development-planning/30-retention-cleanup.md#한국어-생성-앱-배포--2026년-12월-11일)을 따릅니다. 과거 무료 폴백 운영은 [23 기록](docs/development-planning/23-operational-slack.md), 배포 설정/복구 계약은 [24 기록](docs/development-planning/24-deployment-sync.md)을 따릅니다. 새 후속 액션에도 각각 사람의 승인이 필요합니다.

12월 10일 교정본 배포 후 독립 읽기 전용 점검에서 무인증 조회 `401`·운영자 조회 `200`·업무 포트의 관리 경로 `404`, 미처리/진행/UNKNOWN 등 12개 작업 점검 수 모두 0을 확인했습니다. 당시 배포 검증을 위한 새 유료 AI·Slack·GitHub 호출은 하지 않았습니다.

핵심 기능·허용한 운영 연동·정기 백업과 PC 수신·두 격리 복원까지의 **1차 MVP 검증을 마쳤습니다.** 새 백업 생성·자동 수신을 관찰한 뒤, 그 파일의 복원만 별도 수동 검증했습니다. 위 미검증 운영 범위를 포함한 전체 완료를 뜻하지 않습니다.

## 프로젝트가 해결하는 문제

| 운영 문제 | 설계 방향 | 현재 구현 |
| --- | --- | --- |
| 재전송과 실제 재발생을 같은 중복으로 취급 | 전송 멱등성과 오류 지문을 별도로 관리 | 발생 ID·본문 HMAC, 버전 있는 Fingerprint |
| 같은 오류가 짧은 시간에 대량 발생 | 최초 접수부터 고정된 구간으로 집계 | UTC 기준 600초 쿨다운, 대표 이벤트와 발생 횟수 |
| 오류 본문에 자격 증명·개인정보 혼입 | 저장 이전 인증·검증·마스킹 | 출처별 API Key, 재귀 마스킹, 입력·저장 용량 제한 |
| 긴 스택 절단으로 실제 원인 누락 | 진단 표시와 분석용 근거를 분리 | 절단 전 원인 체인·핵심 프레임의 `ctx1` 보존 |
| 동시 요청이나 부분 저장으로 집계·이력 불일치 | 판정과 업무 기록을 하나의 트랜잭션으로 처리 | 출처 행 잠금, 그룹·이벤트·상태 이력 원자 저장 |

MVP는 장애 이벤트 접수와 후속 대응의 통제에 집중하며, WARN·정상 비즈니스 분기·HTTP 4xx는 수집하지 않습니다. 자동 코드 수정, Git PR 생성, 자율 배포, 웹 대시보드는 첫 버전에서 제외합니다.

## 시스템 아키텍처

아래는 **현재 구현된 처리 경로**입니다. 업무 API는 `db` 프로필에서만 활성화됩니다.

```mermaid
flowchart LR
    Producer["오류 웹훅 클라이언트<br/>사다리 익명 HTTP 수집기"] --> Auth["출처 키 인증·활성 확인<br/>TriageAccessFilter"]
    Auth --> Prepare["입력·출처 범위 검증·본문 HMAC<br/>마스킹·fp1·ctx1 준비"]
    Prepare --> Intake["접수 트랜잭션<br/>출처 잠금·멱등성·쿨다운 판정"]
    Intake --> DB[("MySQL<br/>접수·집계·분석 작업·비용·결과·이력")]
    DB --> Job["대표 작업 선점<br/>AI 또는 무료 폴백 명시적 활성화 시"]
    Job --> Free["무료 폴백 모드<br/>AI_DISABLED·수동 점검 안내"]
    Job --> Budget["실제 AI 모드<br/>영속 비용 예약"]
    Budget --> AI["OpenAI Responses<br/>정확한 입력 계산·제한된 생성"]
    AI --> Validate["스키마·근거·권한 검증<br/>또는 규칙 폴백"]
    Validate --> Finalize["결과·상태 이력·작업 완료<br/>폴백 알림 의도 원자 저장"]
    Free --> Finalize
    Finalize --> DB
    DB --> Pending["저장 ANALYZED → 고정 제안·승인 대기<br/>4a 명시적 활성화 시, 외부 호출 없음"]
    Pending --> DB
    DB --> Notification["고정 알림 본문·제한된 전송<br/>Slack 명시적 활성화 시"]
    Notification --> Slack["Slack 채널<br/>실패·불명확 전달 격리"]
    Operator["운영자 조회"] --> OperatorAuth["별도 Bearer 인증"]
    OperatorAuth --> Query["보관 범위·커서 조회<br/>내부 근거 필드 제거"]
    Query --> DB
    OperatorAuth --> Decision["별도 승인 역할·출처 범위<br/>사람의 명시적 승인 또는 반려"]
    Decision --> DB
    DB --> Execution["새 v2 승인 실행 의도·단일 허가<br/>기본 off·운영 issues 명시 활성화"]
    Execution --> GitHub["불변 저장소 ID의 GitHub 이슈 생성<br/>본문 한 번·불명확 결과 UNKNOWN"]
    Execution --> DB
```

접수는 다음 두 단계로 나뉩니다.

1. **제한된 메모리에서 입력 준비:** 본문 형식·출처를 검증하고 의미 본문의 HMAC을 계산합니다. 이후 민감정보를 마스킹한 데이터에서 `fp1` 지문과 `ctx1` 근거를 만들고 저장 한도에 맞춥니다. 원문은 DB·파일·로그에 저장하지 않습니다.
2. **트랜잭션 안에서 수락 여부 결정:** 출처 행을 잠근 뒤 키·활성 상태·범위를 재확인하고 서버 UTC 시각을 읽습니다. 같은 발생 ID의 전송 멱등성을 먼저 판정하며, 새로운 발생에 대해서만 지문 그룹 조회·집계·이벤트·상태 이력과 대표의 분석 대기 작업을 함께 커밋합니다.

자료 준비와 중복 판정은 서로 다른 단계입니다. 재전송도 입력 준비는 거치지만 새 이벤트·횟수·분석 의도를 만들지 않습니다. 분석은 명시적으로 활성화한 별도 작업기가 수신 커밋 뒤 실행하며 웹훅 응답에서 모델 완료를 기다리지 않습니다.

구현 진입점: [인증 필터](apps/server/src/main/java/io/aegistriage/triage/web/TriageAccessFilter.java) · [입력 준비](apps/server/src/main/java/io/aegistriage/triage/web/WebhookPayload.java) · [접수·조회 서비스](apps/server/src/main/java/io/aegistriage/triage/web/TriageEventService.java)

## 핵심 설계

### 1. 전송 멱등성과 오류 중복 억제를 분리

두 종류의 식별값은 해결하는 문제가 다릅니다.

| 식별값 | 판정 대상 | 생성 기준 |
| --- | --- | --- |
| 발생 ID + 본문 HMAC | 이미 받은 발생을 다시 전송했는가 | 인증된 출처·발생 ID와 정규화한 의미 본문의 HMAC-SHA-256 |
| Fingerprint `fp1` | 서로 다른 발생이 같은 오류인가 | 마스킹한 예외·메시지·원인 체인·핵심 스택 프레임의 SHA-256 |

본문 HMAC은 마스킹 전에 계산합니다. 마스킹이나 절단으로 가려지는 차이도 감지해야 같은 발생 ID로 다른 내용을 덮어쓰는 것을 막을 수 있기 때문입니다. 객체 키 순서와 발생 시각을 정규화하고 `sourceEventId`를 제외한 의미 본문을 비교합니다. 이 HMAC은 **서버의 본문 동일성 검사**이며 웹훅 발신자 서명 인증이 아닙니다.

| 수신 조건 | HTTP | 저장 상태 | 집계 영향 |
| --- | --- | --- | --- |
| 같은 출처·발생 ID, 같은 HMAC | `200` | 기존 상태 유지, `replayed=true` | 증가 없음 |
| 같은 출처·발생 ID, 다른 HMAC | `409` | 저장하지 않음 | 증가 없음 |
| 새 발생 ID, 활성 구간의 같은 지문 | `200` | 새 이벤트 `DUPLICATED`, `replayed=false` | 기존 그룹 `+1` |
| 새 발생 ID, 활성 그룹 없음 | `202` | 새 대표 `RECEIVED`, `replayed=false` | 새 그룹 `1`부터 시작 |

발생 ID 우선순위는 `sourceEventId → requestContext.requestId → Idempotency-Key → 서버 UUID`입니다. 응답을 잃었고 안정적인 ID도 없으면 동일 전송을 완전히 식별할 수 없습니다. 수집기는 첫 전송 전에 발생 ID를 만들고 재시도에 그대로 사용해야 합니다.

### 2. 고정 쿨다운과 트랜잭션으로 집계 정합성 유지

대표 이벤트의 **서버 UTC 접수 시각**을 `T0`로 두고 `[T0, T0 + 600초)`만 활성 구간으로 봅니다. `599.999999초`의 새 발생은 기존 그룹에 속하고 `600.000000초`부터는 새 대표와 새 집계를 만듭니다. 클라이언트의 `occurredAt`은 구간 시작 시각으로 사용하지 않으며, 중복 유입으로 만료 시각을 연장하지 않습니다.

`fp1`은 애플리케이션 프레임을 우선해 최대 3개를 선택하고 `Caused by` 체인을 반영합니다. 줄 번호·UUID·요청/추적 ID·시각·동적 주소·숫자 식별자·쿼리 값 등을 정규화하며, 프레임이 없으면 예외·메시지·HTTP 위치를 대체 기준으로 사용합니다. 알고리즘 버전을 저장해 본문 HMAC 버전과 분리합니다.

동시성 제어는 출처 행의 비관적 잠금을 기준으로 합니다. 잠금 안에서 그룹 판정과 카운트 변경, 이벤트 전이, 버전별 상태 이력을 처리하므로 이력 저장 실패도 전체 롤백됩니다. 이벤트·그룹의 `@Version`, 고유 제약과 FK가 추가 무결성 경계를 구성합니다.

**선택의 한계:** 같은 출처의 서로 다른 지문도 직렬화됩니다. 현재는 판정·연동 해제·키 교체의 정합성을 단순하게 유지하는 선택이며 고처리량을 보장하는 구조는 아닙니다. 정규화가 서로 다른 장애를 하나로 묶을 가능성도 있으므로 실제 연동 후 지문 품질과 잠금 경합을 측정해야 합니다. Redis는 아직 도입하지 않았습니다.

근거: [Fingerprint 구현](apps/server/src/main/java/io/aegistriage/triage/web/FingerprintV1.java) · [쿨다운·동시성 설계](docs/development-planning/10-task-2c-fingerprint.md) · [접수 통합 테스트](apps/server/src/integrationTest/java/io/aegistriage/triage/web/TriageIntakeIntegrationTests.java)

### 3. 신뢰 경계에서 인증·마스킹·용량을 통제

웹훅은 출처별 `X-Aegis-Webhook-Key`, 조회는 별도 운영자 Bearer 토큰을 사용합니다. 키 누락·형식 오류·미등록·비활성/해제·출처/서비스/환경 불일치는 `401`로 통일하며, 실패 요청은 DB 쓰기나 후속 처리로 넘기지 않습니다. 수집 키·운영자 토큰·본문 HMAC 키는 분리합니다.

마스킹은 중첩 객체·배열의 민감 키와 메시지·스택·로그의 인증 문자열, 쿼리 토큰, JWT, 개인정보 패턴 등에 적용합니다. 진단 문자열은 Unicode 코드 포인트로 절단하고, 전체 저장은 UTF-8 바이트 예산으로 제한해 한글·이모지 경계를 보존합니다.

| 경계 | 기본 상한과 초과 처리 |
| --- | --- |
| 수신 본문 | `256 KiB`, 초과 시 `413`. Content-Length와 실제 스트림 모두 확인 |
| 정제 저장 JSON | `64 KiB`, MySQL JSON 구분 공백까지 고려해 진단 내용을 축소 |
| 예외 메시지 | `4,096` 코드 포인트, 마스킹 후 절단 |
| 표시용 스택 | 상위 `50`줄, 줄당 `512` 코드 포인트 |
| 직전 로그 | 직전 `60초`의 상위 `20`개, 메시지당 `1,024` 코드 포인트 |
| 메타데이터 | 깊이·노드·항목 제한 적용, 정제 결과 `8 KiB` 초과 시 제외 |

알려진 키·문자열 패턴을 검사하는 마스킹이므로, 의미를 알 수 없는 임의의 비밀값까지 판별하는 DLP를 보장하지 않습니다. 생산자도 전체 헤더·쿠키·환경 변수·요청 본문 덤프를 보내지 않아야 합니다. 애플리케이션 로그는 원문 대신 서버 요청 ID·이벤트 ID·정적 오류 코드를 기록합니다.

근거: [마스킹 구현](apps/server/src/main/java/io/aegistriage/triage/web/SensitiveDataMasker.java) · [입력 제한](apps/server/src/main/java/io/aegistriage/triage/web/TriageInputLimits.java) · [인증·입력 계약](docs/development-planning/09-task-2b-intake.md)

### 4. 표시용 스택과 분석용 근거를 분리

스택을 상위 50줄로 저장하면 아래쪽의 실제 원인과 애플리케이션 프레임이 사라질 수 있습니다. 접수 단계에서 마스킹 후·절단 전에 원인 체인과 핵심 프레임을 추출해 버전 있는 내부 묶음 `ctx1`으로 보존합니다.

- 최대 8개 원인, 원인별 메시지 512 코드 포인트, 전체 최대 3프레임을 보존합니다.
- 근거 묶음은 최대 `8 KiB`이며 **전체 저장 JSON `64 KiB` 안에 포함**됩니다.
- 새 대표에만 저장하고 중복 이벤트에는 복제하지 않습니다. GET 단건·목록에서는 내부 필드를 제거합니다.
- 원인 관계가 모순되거나 근거를 담을 수 없으면 `CONTEXT_UNAVAILABLE` 표시를 보존합니다. 이때 접수 상태는 `RECEIVED`이며 분석 성공이나 폴백 완료로 바꾸지 않습니다.

등록 가이드·바이트 예산·정확한 토큰 계산기를 사용하는 컨텍스트 선택 로직도 순수 계약으로 분리했습니다. Task 3c는 이 선택기에 실제 입력 토큰 계산을 연결하고 부족한 근거를 호출 없는 폴백으로 확정합니다. 현재 근거 보존은 원문 전체의 복원이나 AI 분석 정확도를 보장하지 않습니다.

근거: [근거 보존](apps/server/src/main/java/io/aegistriage/triage/web/TriageEvidence.java) · [컨텍스트 선택](apps/server/src/main/java/io/aegistriage/triage/web/TriageAnalysisContext.java) · [Task 3a 설계·검증](docs/development-planning/11-task-3a-context.md)

### 5. 모델 출력의 구조·근거·권한을 분리해 검증

Task 3b는 3a의 실제 전달 컨텍스트와 JSON 응답을 받아 검증한 정상 결과, 보정 가능 또는 별도 폴백을 반환합니다. 모델 응답은 고정된 로컬 v1 스키마로 검사하며 프레임·원인 인덱스, 가이드 ID/버전/절, HTTP 위치가 실제 전달 자료에 있는지 대조합니다. 제안 액션은 서버 허용 목록의 논리 `CREATE_ISSUE`만 수용합니다.

권한·근거 위반이 형식 오류와 함께 있으면 즉시 폴백을 우선합니다. 최초 파싱/형식 실패에만 남은 시간·비용 여유를 조건으로 한 번의 보정을 허용하고, 재실패·거절·잘림·타임아웃·429·결과 불명확은 추가 생성 없이 폴백으로 분류합니다. 원문은 반환하지 않으며 자유 문자열을 다시 마스킹하고 결과를 불변 DTO로 반환합니다.

Task 3b 자체는 **순수 판정 로직**이고, Task 3c가 실제 호출·영속 시도/예산 예약·`ANALYZED` 또는 `FALLBACK_COMPLETED` 저장에 연결합니다. 구조와 참조 검증이 실제 모델의 원인 추정 정확도를 증명하지도 않습니다.

신규 AI 설명은 `triage-v2-ko` 고정 지시로 한국어 생성을 요청하며 기술 식별자와 출력 계약은 유지합니다. 과거 영어 분석·고정 Slack 본문은 보존합니다. 기본/MySQL 회귀·운영 배포와 합성 1건의 실제 한국어 AI/Slack을 확인했으며, [한국어 생성 기록](docs/development-planning/14-task-3c-analysis.md#한국어-생성-지시--2026년-12월-11일)에서 일반 진단 품질과 구분합니다.

근거: [출력 검증](apps/server/src/main/java/io/aegistriage/triage/web/TriageAnalysisOutput.java) · [보정·폴백 판정](apps/server/src/main/java/io/aegistriage/triage/web/TriageAnalysisDecision.java) · [v1 스키마](apps/server/src/main/resources/triage/analysis-output-v1.schema.json) · [Task 3b 기록](docs/development-planning/13-task-3b-output.md)

### 6. AI 호출 전에 비용과 실행 권한을 DB에 예약

Task 3c는 위 순수 계약을 실제 OpenAI 호출과 연결하는 단계입니다. 호출을 시작하기 전에 작업 선점·시도 번호·월/일 비용을 DB에 커밋하고, 네트워크 대기는 트랜잭션 밖에서 수행합니다. 같은 이벤트의 재전송이나 `DUPLICATED`에는 새 분석 작업과 호출을 만들지 않습니다.

기본 모델은 `gpt-6-luna`, 비용 상한은 **월 USD 10·일 USD 1·일 생성 100회**입니다. 최초 생성과 허용된 형식 보정 모두 한도에 포함합니다. 정확한 토큰 계산에는 제공자의 입력 계산 API를 사용하며 프롬프트·스키마·컨텍스트 전체를 검사합니다. 모델을 바꿀 때는 검증한 단가도 함께 명시해야 합니다.

요청을 보냈는지 불분명하거나 결과를 잃으면 새 생성을 시도하지 않습니다. 안전한 폴백으로 종료하고 과금 여부가 불명확한 예약은 보수적으로 유지합니다. 정제 결과의 DB 저장만 실패한 경우에는 결과 저장만 제한적으로 재개합니다. 결과·이벤트 버전·상태 이력·작업 완료가 함께 저장되며, 폴백에는 향후 알림을 위한 DB 의도만 추가합니다.

AI 기능은 기본 비활성이고 키·논리 대상·한도를 명시한 `db` 환경에서 활성화합니다. 정상 결과의 `ANALYZED`와 폴백의 `FALLBACK_COMPLETED`는 Slack 도착이나 외부 이슈 생성을 뜻하지 않습니다. 실제 설정·V3·검증 결과와 미검증 범위는 [Task 3c 기록](docs/development-planning/14-task-3c-analysis.md)을 따릅니다.

## 데이터 모델

현재 운영 DB는 V8 replay guard를 포함한 **업무/제어 테이블 16개·201개 컬럼**과 별도 Flyway 관리 테이블입니다. [30 보관 정리](docs/development-planning/30-retention-cleanup.md)에서 V8 적용·guard-aware 앱·기존 DDL/데이터 보존과 후속 검증을 확인합니다. V7 적용·최종 백업·기존 데이터 보존은 [27 운영 GitHub](docs/development-planning/27-operational-github.md)를 따릅니다. 기존 Mac mini 개발/테스트 DB의 적용 버전은 V2·4개/51개 컬럼이며, 격리 검증과 영구 DB 적용은 구분합니다.

| 테이블 | 책임 | 관계·제약 |
| --- | --- | --- |
| `TM_TRIAGE_SOURCE` | 프로젝트·서비스·환경, 수집 키 해시, 활성/해제 상태 | 이벤트·지문 그룹의 출처. MVP는 SADARI/prod로 제한 |
| `TB_TRIAGE_REPLAY_GUARD` | V8 최소 해시/출처/원래 사건 숫자 ID | 내용 삭제 후 발생/결정 키 재사용 차단. 원본문 없이 보존하며 운영 V8 적용·매핑 확인 |
| `CT_TRIAGE_EVENT` | 발생 ID, 본문 HMAC/버전, 정제 JSON, 상태·보관 기한 | 출처+발생 ID 고유. 지문 그룹 참조와 이벤트 버전 유지 |
| `TB_TRIAGE_FINGERPRINT` | 지문/버전, 대표 이벤트, 고정 구간, 발생 횟수 | 출처+버전+지문+시작 시각 고유. 만료는 시작+600초 |
| `TH_TRIAGE_EVENT_STATE` | 상태 전이·이벤트 버전·사유·처리 주체 | 이벤트+버전 고유. 전이 CHECK와 추가 전용 런타임 권한 |
| `CT_TRIAGE_ANALYSIS_JOB` | 대표별 대기·선점·완료와 고정 컨텍스트 | 이벤트당 1개, 실행/버전/기한 대조 |
| `CT_TRIAGE_ANALYSIS_ATTEMPT` | 최초/보정 예약·전송 표시·사용량 | 작업+시도 번호 유일, 최대 2회 |
| `TB_TRIAGE_AI_BUDGET` | 앱 전체 일/월 금액과 횟수·전역 선점 | 기간별 유일 집계, USD DECIMAL, 고정 GLOBAL 제어 |
| `CT_TRIAGE_ANALYSIS` | 검증한 정상/폴백 결과·출처 버전 | 이벤트·작업당 최종 1개, 런타임 수정 금지 |
| `CT_TRIAGE_ACTION` | 저장 분석의 고정 제안·해시·분석 버전 | 이벤트당 1개, 고정본 불변·승인/실행 상태와 버전만 갱신 |
| `CT_TRIAGE_NOTIFICATION` | 정상 승인 대기·폴백 수동 검토 알림 의도 | 사건/분석 복합 FK, 고정 발송 본문·해시, 제한된 전송 상태/횟수 |
| `TB_TRIAGE_NOTIFICATION_GATE` | 전체 알림 동시 1건·발송 간격 | 고정 operator-review 행, lease/버전·429 대기 하한 |
| `TH_TRIAGE_ACTION_DECISION` | 사람의 승인·반려 불변 감사 | actor+키해시/사건 유일, 원본문 HMAC·고정 제안/버전 FK |
| `TM_TRIAGE_ACTION_TARGET` | 영구 불변 논리 대상과 실제 저장소 결속 | targetRef 유일, 런타임 SELECT/INSERT만 허용 |
| `CT_TRIAGE_ACTION_EXECUTION` | 새 v2 승인의 단일 실행 의도·허가·결과 | 액션당 1개, 승인/액션/분석/해시 복합 FK·실행 UUID/버전 fencing |
| `TB_TRIAGE_EXECUTION_GATE` | 전체 외부 쓰기 동시 1건·간격·UTC 일별 상한 | 허가 횟수 영속 집계, 과거 날짜로 상한 재설정 금지 |

출처 하나에 여러 그룹·이벤트가 속하고, 그룹은 대표 및 개별 발생을 연결하며 이벤트마다 상태 이력을 남깁니다. 이벤트↔그룹의 복합 FK에 출처를 포함해 다른 출처의 대표·그룹 연결을 막습니다. 새 그룹은 같은 트랜잭션에서 `그룹 생성 → 이벤트 저장 → 대표 연결`을 완료하고 커밋 전에 연결을 검증합니다. 기존 V1 이벤트의 그룹 NULL은 호환을 위해 허용하며 소급 생성하지 않습니다.

쿨다운 만료는 삭제가 아닙니다. 보관은 사건 단위 30일 정책으로 관리하고, 신규 발생 집계·분석 확정·승인 대기 구성·결정·확인된 실행 결과 시 그룹 보관 하한을 갱신합니다. 조회·재전송·연동 해제는 보관 기한을 늘리지 않습니다. 제한된 단건 정리와 매시간 예약은 [Task 6b](docs/development-planning/30-retention-cleanup.md)에 적용했고 수동/launchd 최초 0건·미만료 SKIPPED를 확인했습니다. 실제 만료 내용 삭제/재사용 차단의 양성 검증은 격리 MySQL/CI이며 운영 삭제로 보고하지 않습니다. 수동 백업의 당시 검증은 [20 기록](docs/development-planning/20-production-database.md), 암호화 자동 백업·호스트 밖 수신·격리 복원과 예약의 실제 검증은 [28 기록](docs/development-planning/28-automatic-backups.md)을 따르며 백업 자동 삭제는 도입하지 않았습니다.

스키마는 JPA 자동 생성 대신 Flyway `V1 → V2 → V3 → V4 → V5 → V6 → V7 → V8`로 관리하며 운영 적용은 V8입니다. 앱은 `ddl-auto: validate`와 DML 계정만 사용하고, DDL/정리는 별도 계정으로 수행합니다. OSIV를 끄고 시각은 UTC `DATETIME(6)`으로 저장합니다.

[V1 스키마](apps/server/src/main/resources/db/migration/V1__create_triage_intake_tables.sql) · [V2 지문 그룹](apps/server/src/main/resources/db/migration/V2__add_fingerprint_cooldown_groups.sql) · [V3 분석/예산](apps/server/src/main/resources/db/migration/V3__add_durable_analysis_and_budgets.sql) · [V4 고정 액션](apps/server/src/main/resources/db/migration/V4__add_approval_action_snapshots.sql) · [V5 알림 발송](apps/server/src/main/resources/db/migration/V5__add_durable_slack_delivery.sql) · [V6 결정 감사](apps/server/src/main/resources/db/migration/V6__add_operator_action_decisions.sql) · [V7 승인 실행](apps/server/src/main/resources/db/migration/V7__add_approved_issue_execution.sql) · [DB 설계](docs/development-planning/06-task-2a-database-design.md) · [DB 운영 기록](docs/development-planning/07-mac-mini-database.md)

[DB 명세 Google 스프레드시트](https://docs.google.com/spreadsheets/d/1Er3NLF9nEoH5pnN64bS_woVgkbQTWoC7F4RCZgc3LGg/edit)는 V1 당시 3개 테이블·39개 컬럼 기록입니다. 현재 구조는 위 SQL과 [Task 4b 기록](docs/development-planning/16-task-4b-slack.md)·[Task 5a 기록](docs/development-planning/17-task-5a-decisions.md)을 기준으로 확인합니다.

## API 계약

접수/조회와 별도 권한의 승인·반려 결정 API를 제공합니다. 결정 API와 외부 실행기는 각각 기본 비활성입니다. 새 v2 제안의 명시적 승인만 실행 의도를 만들고, GitHub 저장소 이름·불변 숫자 ID를 확인한 뒤 이슈 본문을 한 번 전송합니다. 기존 v1 승인에는 실행 권한을 소급 추가하지 않습니다.

현재 운영은 V8·최소 권한과 `issues` 모드를 적용했습니다. 전용 GitHub 자격을 실행 컨테이너에 주입하고 사람이 명시적으로 승인한 합성 이벤트 11의 [사다리 이슈 #60](https://github.com/hwaiplay/sadari/issues/60) 생성 성공을 확인했습니다. 동일 승인 재전송과 이지스 앱 재시작에도 이슈/실행/허가를 추가하지 않았습니다. 타임아웃·결과 불명확·프로세스 종료는 UNKNOWN으로 보류하며 자동 재전송하지 않습니다. 구체적인 구현은 [Task 5b·5c](docs/development-planning/26-task-5bc-execution.md), 현재 적용 상태는 [27 운영 GitHub](docs/development-planning/27-operational-github.md)를 따릅니다.

운영 연결은 [운영 GitHub 가이드](docs/development-planning/27-operational-github.md)의 두 단계로 진행합니다. 먼저 `bind`에서 새 GitHub 제안과 Slack 알림을 만들되 결정/실행은 끄고 GitHub 키도 주입하지 않습니다. 공개할 저장소·제목·본문·이벤트/버전·액션/hash를 사람에게 보여준 뒤 명시적 승인을 받아야 `issues`로 전환하고 정확한 제안을 승인할 수 있습니다. 대상은 공개 `hwaiplay/sadari`의 Issues이며 코드·README를 수정하지 않습니다. UTC 하루 실행 허가는 1회이고 기존 AI 비용 상한은 유지합니다. 이번에는 고정 공개 본문을 승인받아 합성 이슈 1건까지 검증했으며 이후 제안도 각각 명시적인 사람의 승인이 필요합니다.

| 메서드·경로 | 인증 | 동작 |
| --- | --- | --- |
| `POST /api/v1/triage/events` | 출처별 Webhook API Key | 정제 이벤트 영속 접수, 전송 멱등성·지문 중복 판정 |
| `GET /api/v1/triage/events/{eventId}` | 운영자 Bearer | 보관 범위 안의 단건 이벤트 조회 |
| `GET /api/v1/triage/events` | 운영자 Bearer | ID 내림차순 커서 조회. `status`, `size`, `beforeEventId` 지원 |
| `POST /api/v1/triage/events/{eventId}/approvals` | 운영자 Bearer + 결정 역할/출처 범위 | 고정 제안 승인202·동일 요청 replay200, 실행은 WAITING만 저장 |
| `POST /api/v1/triage/events/{eventId}/rejections` | 운영자 Bearer + 결정 역할/출처 범위 | 고정 제안 반려200, 외부 실행 없음 |

목록 크기는 기본 20·최대 100이며 `items`, `nextCursor`, `hasNext`를 반환합니다. 단건·목록은 마스킹한 payload와 저장된 정제 결과·고정 제안·알림 의도를 공개합니다. 분석은 analysisId·analysisVersion·kind·result·fallbackReasonCode·provenance로 구성하고, 내부 컨텍스트·예약·키는 반환하지 않습니다. 고정 액션이 있으면 `action`을, 저장된 정상/폴백 알림 의도가 있으면 `notification`을 반환하고 각각 없으면 NULL입니다. 현재 출처/대상 차단 사유를 표시하며 고정본 훼손 시 proposal을 숨깁니다. notification의 PENDING은 Slack 전송 성공이 아닙니다. [현재 조회 계약](docs/development-planning/15-task-4a-approval.md)

### 접수 예시

`Content-Type: application/json`과 `X-Aegis-Webhook-Key`가 필요합니다. 실제 키는 별도 비밀 설정에서 전달합니다. 아래는 등록된 `SADARI_SERVER / sadari-api / prod` 출처를 가정한 합성 데이터입니다. 전송 시 `occurredAt`은 실제 발생 시각으로 바꿔야 합니다. 신규 발생은 서버 기준 과거 30일·미래 5분 범위를 검사합니다.

```json
{
  "source": "SADARI_SERVER",
  "sourceEventId": "sample-event-001",
  "service": "sadari-api",
  "environment": "prod",
  "eventType": "UNHANDLED_EXCEPTION",
  "httpStatus": 500,
  "occurredAt": "2026-12-06T12:00:00Z",
  "exception": {
    "type": "java.lang.IllegalStateException",
    "message": "Sample dependency unavailable; email=***",
    "stackTrace": [
      "at org.our.sadari.sample.SampleService.execute(SampleService.java:42)",
      "at org.our.sadari.sample.SampleController.receive(SampleController.java:24)"
    ]
  },
  "requestContext": {
    "requestId": "sample-request-001",
    "traceId": "11111111111111111111111111111111"
  }
}
```

새 대표의 응답은 `202 Accepted`이며 `Location`은 `/api/v1/triage/events/101` 형태입니다. 응답은 영속 접수 결과로, AI 분석이나 후속 작업 완료를 의미하지 않습니다.

```json
{
  "eventId": 101,
  "sourceEventId": "sample-event-001",
  "eventIdOrigin": "SOURCE",
  "status": "RECEIVED",
  "version": 0,
  "duplicateOfEventId": null,
  "replayed": false,
  "receivedAt": "2026-12-06T12:00:01Z",
  "occurrenceCount": 1
}
```

예외 없는 `HTTP_5XX`는 `httpStatus`와 `requestContext.method`, 서버에 등록된 상대 `route`가 필요합니다. 임의 URL이나 사용자 식별 경로를 받지 않습니다. `source`, `service`, `environment`는 인증된 출처와 일치해야 하며 미허용 필드·클라이언트 상태·내부 근거 필드는 거절합니다.

| 주요 오류 | 의미 |
| --- | --- |
| `400` | 형식·필수 필드·범위·라우트·조회 파라미터 위반 또는 수집 대상 밖 이벤트 |
| `401` | 인증 실패, 비활성/해제·출처 범위 불일치 |
| `404` | 조회 대상 미존재 또는 보관 만료 |
| `409` | 같은 발생 ID를 다른 본문으로 재사용 |
| `413` / `415` | 본문 상한 초과 / 허용하지 않는 미디어·인코딩 |
| `503` | 영속 처리 불가, 필수 HMAC 버전 키 누락 등 |

오류 응답은 `ProblemDetail`과 안정적인 `code`, 서버 `requestId`를 사용합니다. 원본 인증 키·요청 본문·내부 예외는 반환하지 않습니다. 상세 계약은 [SPEC](SPEC.md#6-rest-api와-json-초안)과 [Task 2b 기록](docs/development-planning/09-task-2b-intake.md)을 따릅니다.

## 기술 스택

| 영역 | 구성 | 적용 방식 |
| --- | --- | --- |
| Language / Web | Java 21, Spring Boot 4.1.1, Spring MVC | 동기 HTTP API, `apps/server`, `io.aegistriage` |
| Persistence | Spring Data JPA, Hibernate, MySQL 8.4.11, Connector/J·HikariCP | 명시적 물리 매핑, 트랜잭션·잠금·버전 관리 |
| Schema | Flyway 12.4.0 | 별도 관리 소스 세트, V1~V7 보존·운영 V8 replay guard 적용, 업무 16테이블/201컬럼 |
| Input / Error | Jakarta Bean Validation, Jackson 3, Spring ProblemDetail | 구조·범위 검증, 엄격한 JSON 처리, 안전한 오류 계약 |
| Build / Test | Gradle Wrapper 9.8.1, JUnit Jupiter, Spring Boot 테스트 | 기본 test와 실제 HTTP/MySQL integrationTest 분리 |
| CI | GitHub Actions, 일회용 MySQL 서비스 | 최소 읽기 권한, 분리 계정·스키마, 보고서 보존 |

실제 버전·프로필의 기준은 [기술 스택 문서](docs/development-planning/01-tech-stack.md)입니다. AI는 OpenAI·gpt-6-luna·Java 21 HttpClient를 사용하며 제공자 SDK는 추가하지 않았습니다. Redis는 도입하지 않았습니다.

## 검증과 CI

2026년 12월 9일 최종 애플리케이션 소스 `0e94943`의 [Verify #22](https://github.com/hwaiplay/aegis-triage/actions/runs/48255787713)는 18개 단계를 모두 통과했습니다. 실제 CI 산출물의 JUnit XML을 독립 확인해 **기본 155개·MySQL 133개**, 실패·오류·건너뜀 0과 체크아웃 SHA 일치를 확인했습니다. 이 소스의 native 이미지로 V8·정리 계정/floor·매시간 예약을 적용했으며 운영 양성 삭제와 격리 테스트의 범위는 [30 기록](docs/development-planning/30-retention-cleanup.md)에서 구분합니다.

2026년 12월 8일 Task 5b·5c의 최종 독립 검증은 **기본 155개·MySQL 105개·build·V1~V7 migrate/validate 모두 exit 0**, 실패·오류·건너뜀 0으로 `APPROVE_LOCAL_TASK5BC`를 받았습니다. Microsoft Java 21.0.11·MySQL 8.4.11의 별도 일회용 DB에서 업무 15개 테이블·195개 컬럼·Flyway 성공 7개와 최소 권한을 확인했습니다. [대상 해시·명령·실행 범위](docs/development-planning/26-task-5bc-execution.md)를 따르며, 이 구현 검증 당시 운영은 V6·기존 이미지와 승인/외부 실행 off를 유지했습니다. 이후 운영 V7·bind/issues 적용 검증은 [27 기록](docs/development-planning/27-operational-github.md)이며 이번에 승인한 합성 이슈 1건의 실제 생성을 확인했습니다.

무료 폴백/Slack의 최종 기본 144개·build, 독립 새 격리 MySQL 관련 5개와 최종 이미지 HTTP/재시작 16개 검증을 통과했습니다. 가드 보완 전 최초 후보의 전체 MySQL 90개는 별도 기록으로 구분합니다. 실제 운영 채널 수신·기존 백로그·전송/중복/재시작 검증 범위와 최종 대상 해시는 [23 기록](docs/development-planning/23-operational-slack.md)을 따릅니다.

2026년 12월 7일 보안 감사 후속 수정은 접힌 민감 헤더 마스킹과 알림 선점의 현재 액션 조회를 보완했습니다. 구현자와 독립 검증자가 각각 관리 임시 복사본·별도 일회용 DB에서 **기본 131개·MySQL 85개·build·V1~V6 migrate/validate**를 직접 실행해 모두 exit 0, 실패·오류·건너뜀 0을 확인했습니다. 검증 시점 전체 144파일 해시는 `15b3534829265e252a3419a50ae884d9e39eb9329f704ee882fff49e96bc28f6`이며 이후 결과 반영은 문서 3개만 변경했습니다. [수정 범위·명령·독립 검증 기록](docs/development-planning/16-task-4b-slack.md#보안-감사-후속-수정--2026년-12월-7일)을 따릅니다. 위 결과는 푸시 전 로컬 검증 기록이며, 원격 CI 결과는 해당 커밋의 Actions에서 확인합니다. 이번 검증에서 실제 Slack·유료 AI·외부 액션·운영 DB 변경·배포는 수행하지 않았습니다.

Task 3c 최초 구현 시점의 독립 검증 기록은 **기본 88개·MySQL 통합 53개·build 통과**입니다. 모두 실패·오류·건너뜀 0이며, 새 일회용 DB에서 V1~V3 적용·승격·제한 권한과 함께 실행했습니다. 후속 경계 보완의 검증 범위와 파일 해시·명령·결과, 실제 유료 모델 미검증 범위는 [Task 3c 기록](docs/development-planning/14-task-3c-analysis.md)을 따릅니다.

기존 [원격 검증 기준 실행](https://github.com/hwaiplay/aegis-triage/actions/runs/47657052734)은 커밋 `53d31d3`의 기본 39개·MySQL 36개·build 성공 기록입니다. 최초 원격 실행의 XML·명령·SHA 대조는 [검증 기록](docs/development-planning/12-ai-verification.md#원격-ci-최초-검증-기록)에 남겼습니다. 새 변경의 원격 회귀 결과는 위 CI 배지와 해당 커밋의 Actions에서 확인합니다.

| 검증 영역 | 확인한 경계 |
| --- | --- |
| 인증·입력·민감정보 | 인증 실패 무쓰기, 중첩/문자열 마스킹, 잘못된 JSON·UTF-8, 256 KiB 경계·chunked 입력 |
| 전송·쿨다운 | HMAC 재전송/충돌, 새 발생 집계, 599.999999초/600초, 만료 시각 미연장 |
| 트랜잭션·동시성 | 동시 동일 지문 요청, 상태 이력 실패 시 그룹·이벤트·횟수 롤백, 버전 정합성 |
| 영속성·복구 | 실제 커밋 후 조회, UTC 왕복, V1→V2 승격, 서버 재시작 후 집계·근거 보존 |
| 컨텍스트 | 깊은 원인·프레임 선택, 내부 필드 비노출, 한글/이모지 64 KiB 예산, 근거 부족 표시 |
| AI 호출·비용 | 정확한 입력 계산·정상/보정/폴백 호출 수, 월/일 예약과 UTC 기간 경계·동시 선점 |
| 분석 확정·복구 | 원자적 결과/이력/알림 의도, 저장 재개·롤백, 불명확/늦은 결과의 재호출 방지, 키 비노출 |

[검증 워크플로](.github/workflows/verify.yml)는 PR·main push·수동 실행을 대상으로 기본 test/build와 별도 integrationTest를 수행합니다. 개발/운영 DB와 연결하지 않으며, 주 테스트 DB·빈 승격 DB와 실행/마이그레이션 계정을 분리합니다. 실행 SHA·명령·종료 코드·JUnit XML·HTML 보고서는 성공/실패 시 보존하도록 구성했고 아티팩트 보관 기간은 14일입니다.

실제 확인한 원격 경로는 main push입니다. PR·수동 실행·원격 실패 경로는 별도 검증 대상이며, main 필수 검사·PR 승인에 의한 병합 차단은 아직 적용하지 않았습니다. 지속 부하의 처리량·지연·비용 평가와 자연 장애 표본의 모델 진단 품질 평가는 수행하지 않았습니다.

## 실행 방법

### 1. DB 없이 서버 기준선 실행

JDK 21을 설치하고 `JAVA_HOME`을 지정한 뒤 프로젝트 루트에서 실행합니다.

```powershell
.\gradlew.bat :apps:server:test build
.\gradlew.bat :apps:server:bootRun
```

macOS/Linux에서는 `bash ./gradlew :apps:server:test build`, `bash ./gradlew :apps:server:bootRun`을 사용합니다. 최초 실행은 Wrapper·의존성 다운로드가 필요합니다.

기본 `local`은 DB 없이 `127.0.0.1:8080`에서 시작합니다. **업무 API는 활성화되지 않으므로** `/`와 이벤트 접수/조회 경로의 404는 정상입니다. 포트는 `SERVER_PORT`로 변경할 수 있습니다.

### 2. DB 기반 API 실행

먼저 전용 MySQL 스키마에 Flyway V1·V2·V3·V4·V5·V6를 적용하고 최소 권한 실행 계정과 별도 마이그레이션 계정을 준비합니다. 수집 출처·키 해시는 관리 절차로 등록해야 하며 출처 등록 API나 기본 키는 제공하지 않습니다.

| 필수 환경 변수 | 용도 |
| --- | --- |
| `AEGIS_DB_URL` | 전용 스키마의 JDBC URL |
| `AEGIS_DB_USERNAME` / `AEGIS_DB_PASSWORD` | 애플리케이션 DML 계정 |
| `AEGIS_TRIAGE_OPERATORTOKENHASH` | 조회용 Bearer 토큰의 SHA-256 해시 |
| `AEGIS_TRIAGE_ACTIVEKEYID` | 활성 본문 HMAC 키 ID |
| `AEGIS_TRIAGE_PAYLOADKEYS_K1` 등 | 해당 버전의 독립 HMAC 키 |

비밀값은 실행 환경에서 주입하며 명령 인자·Git·로그에 기록하지 않습니다. 라우트를 보내려면 `AEGIS_TRIAGE_ALLOWEDROUTES_0` 등도 등록합니다. 키 형식·회전과 추가 설정은 [필수 인증 설정](docs/development-planning/09-task-2b-intake.md#인증과-필수-설정)을 따릅니다.

```powershell
.\gradlew.bat :apps:server:bootRun --args="--spring.profiles.active=db"
```

`local`과 `db`는 함께 활성화할 수 없습니다. 앱은 스키마를 생성·갱신하지 않습니다. 마이그레이션 명령은 별도 `AEGIS_MIGRATION_DB_*` 환경과 계정으로 실행하며 [저장·Flyway 가이드](docs/development-planning/08-task-2a-persistence.md)를 따릅니다.

### 3. AI 분석 선택 활성화

무료 폴백을 사용 중이면 `AEGIS_AI_FALLBACK_ONLY=false`로 전환해야 합니다. 실제 AI와 무료 폴백이 동시에 true인 설정은 시작을 거부합니다.

위 DB·인증 설정에 더해 `AEGIS_AI_ENABLED=true`, 비밀 환경의 `AEGIS_OPENAI_API_KEY`, 서버가 허용할 논리 대상 `AEGIS_AI_TARGETS`가 필요합니다. 기본값은 비활성이며 키·대상이 없으면 활성화를 거부합니다. 실행 명령은 위 `db` 실행과 같습니다.

기본 모델은 `gpt-6-luna`, 월 USD 10·일 USD 1·일 생성 시도 예약 100회입니다. 모델 변경 시 `AEGIS_AI_INPUT_USD_PER_MILLION`·`AEGIS_AI_OUTPUT_USD_PER_MILLION`을 모두 명시해야 합니다. 비용·시간·한도 환경 변수 전체와 활성화 시 기존 대기 작업 처리, V3 적용/권한은 [Task 3c 실행 계약](docs/development-planning/14-task-3c-analysis.md)을 확인합니다. 원시 키를 명령 인자·문서·로그에 넣지 않습니다.

무료 오류 알림 모드는 실제 AI 설정과 별도로 `AEGIS_AI_ENABLED=false`, `AEGIS_AI_FALLBACK_ONLY=true`를 선택하고, Slack 전송에는 `AEGIS_NOTIFICATION_ENABLED=true`와 비밀 환경의 `AEGIS_SLACK_WEBHOOK_URL`이 필요합니다. API 키·액션 대상·유료 호출은 필요 없으며 승인/결정은 off로 유지합니다. 운영 override·백로그·발송 상태 확인과 중단은 [23 운영 Slack](docs/development-planning/23-operational-slack.md)을 따릅니다.

제한 AI·승인 대기 구성·정상 Slack의 최초 적용은 [25 운영 AI](docs/development-planning/25-operational-ai.md), 운영 issues와 승인 후 단일 이슈 검증은 [27 운영 GitHub](docs/development-planning/27-operational-github.md)를 따릅니다. 고정 모델·월 USD 10/일 USD 0.01·일 생성 예약 10회와 별도 키 파일, 명시적 `ai`/`fallback`/`bind`/`issues` 배포·이전 모드 복구를 사용합니다. 현재 모드는 `issues`이며 전용 GitHub 키를 실행 컨테이너에 주입합니다. 위 애플리케이션 기본값과 운영 선택을 구분하며 사람의 명시적 승인을 받은 고정 제안만 실행합니다.

### 4. 실제 MySQL 통합 테스트

`build`에는 `integrationTest`가 포함되지 않습니다. 주 테스트 DB와 별도 빈 승격 DB, [build.gradle](apps/server/build.gradle)의 필수 `AEGIS_TEST_*` 8개를 준비한 후 실행합니다. 런타임/마이그레이션 설정 6개와 정리 전용 `AEGIS_TEST_CLEANUP_DB_USERNAME/PASSWORD`이며 정리 계정은 [격리 권한 SQL](.github/mysql/retention-grants.sql)을 따릅니다.

```powershell
.\gradlew.bat :apps:server:integrationTest
```

새 실행에는 별도 빈 승격 스키마가 필요합니다. 개발/운영 DB를 테스트 대상으로 사용하지 않습니다. 환경·권한·정리 기준은 [Task 2a](docs/development-planning/08-task-2a-persistence.md#task-2c-이후-적용-사항)와 [Task 2c](docs/development-planning/10-task-2c-fingerprint.md)를 확인합니다.

저장된 정상 분석을 승인 대기로 넘기려면 `AEGIS_APPROVAL_ENABLED=true`로 별도 활성화합니다(기본 false, `AEGIS_APPROVAL_POLL_DELAY=5s`). AI 활성화나 제공자 키가 없어도 인계할 수 있습니다. 고정 action/notification을 기존 인증된 GET 단건/목록에서 조회하며, 출처 해제·대상 제거는 차단 사유로 표시합니다. 이 단계는 승인 버튼/API나 Slack 전송·외부 실행을 제공하지 않습니다. [실제 필드와 운영 기준](docs/development-planning/15-task-4a-approval.md)

정제 알림을 Slack에 전달하려면 `AEGIS_NOTIFICATION_ENABLED=true`와 비밀 환경 변수 `AEGIS_SLACK_WEBHOOK_URL`을 별도로 주입합니다(기본 off). AI·승인 대기 워커와 독립이며, 전역 동시 1건·결과 정산 뒤 최소 1초 간격입니다. 429에만 최초 포함 최대 3회 POST 발송 허가(자동 재시도 최대 2회)를 내며 UNKNOWN 자동 재발송은 0회입니다. 조회의 notification에 실제 status·attemptCount·errorCode·sentAt 등이 추가됩니다. DB 없이 고정 연결 메시지 한건만 보내는 명시적 `:apps:server:slackCheck`도 있으며 [Task 4b 설정/범위](docs/development-planning/16-task-4b-slack.md)를 먼저 확인합니다.

승인/반려 API는 같은 운영자 Bearer 인증에 `AEGIS_DECISION_ENABLED=true`와 정확한 `AEGIS_DECISION_SOURCES` 목록을 추가로 요구합니다(기본 false/빈 목록, wildcard 없음). 서버 actor는 `AEGIS_DECISION_OPERATOR_ID`로 고정합니다. 승인202·반려200·동일 요청 replay200이며 저장된 고정 제안만 결정하고 원본문 HMAC과 버전으로 충돌을 막습니다. 승인된 `WAITING`은 외부 실행 완료가 아닙니다. 새 v2의 실행과 UNKNOWN 복구·현재 결과 조회는 [Task 5b·5c](docs/development-planning/26-task-5bc-execution.md)를 따르며 별도 기본 off입니다. [입력·응답·권한·키 보관 계약](docs/development-planning/17-task-5a-decisions.md)을 확인합니다.

## 구현 단계와 운영 계획

| 단계 | 범위 | 상태 |
| --- | --- | --- |
| Task 1·2a | 서버 골격, JPA·Flyway·저장 기반 | 완료 |
| Task 2b·2c | 인증·정제 접수/조회, fp1·600초 집계 | 완료 |
| Task 3a | 근거 보존의 접수/DB 연결, 제한된 컨텍스트 선택 | 완료, 3c에서 분석 연결 |
| Task 3b | v1 구조·근거·논리 액션 검증, 보정·폴백 판정 | 완료, 3c에서 호출/결과 확정 연결 |
| Task 3c | OpenAI 호출·전역 예산/시도 예약·분석/폴백 결과 저장 | 구현·HTTP 대역/격리 MySQL 검증 완료. [3c 기록](docs/development-planning/14-task-3c-analysis.md) |
| Task 4a | 저장 분석→고정 액션·PENDING_APPROVAL·정상 알림 의도 | 구현, 검증은 [4a 기록](docs/development-planning/15-task-4a-approval.md) |
| Task 4b | Slack 전달과 실패 격리 | 구현, 검증은 [4b 기록](docs/development-planning/16-task-4b-slack.md) |
| Task 5a | 사람의 승인/반려·감사·WAITING 결정 | 구현·검증 범위는 [5a 기록](docs/development-planning/17-task-5a-decisions.md) |
| Task 5b~5c | 새 v2 불변 대상·GitHub 이슈 생성·승인 후 실행/복구 | 구현·기본 off. [구현 검증](docs/development-planning/26-task-5bc-execution.md), [운영 V7/issues·승인 후 단일 실행](docs/development-planning/27-operational-github.md) |
| Task 6a·6b | 보관 점검·V8 재사용 차단·제한 정리 | [운영 V8/전용 TLS/매시간 예약·새 정기 백업 복원](docs/development-planning/30-retention-cleanup.md). 수동/launchd 최초 각 0건·미만료 SKIPPED. 교정본 정기 정리 runs=16·최근 종료 0·후보 0건, 새 백업의 PC 자동 수신과 두 격리 복원 확인. 실제 만료 내용 삭제는 미관찰 |

후속 분석은 `RECEIVED → ANALYZED → PENDING_APPROVAL → APPROVED / REJECTED`, 분석 실패는 `FALLBACK_COMPLETED`로 확정하도록 설계했습니다. `APPROVED`는 사람의 승인 결정이며 외부 액션 성공을 뜻하지 않습니다. 접수는 `RECEIVED → DUPLICATED`, 분석은 `RECEIVED → ANALYZED / FALLBACK_COMPLETED`, 별도 4a 인계는 `ANALYZED → PENDING_APPROVAL`까지 처리합니다. 5a가 `PENDING_APPROVAL → APPROVED / REJECTED`와 결정 감사를 원자 저장합니다. 새 v2의 후속 실행은 별도 기본 off 워커가 담당하며 현재 운영에서는 `issues` 모드로 명시적으로 활성화했습니다. 제안 구성과 사람의 승인·후속 실행은 구분합니다. 상태·액션·실패 계약은 [SPEC](SPEC.md)과 [POLICY](POLICY.md)가 기준입니다.

현재 개발/테스트 DB는 Mac mini의 전용 MySQL V2이며 별도 운영 MySQL은 초기 V1~V6·TLS·최소 권한·백업/격리 복원에 이어 V7과 V8(업무 16테이블·201컬럼)을 적용했습니다. 초기 범위는 [운영 DB 1단계](docs/development-planning/20-production-database.md), V7 적용·최종 백업·기존 데이터 보존은 [27 기록](docs/development-planning/27-operational-github.md)을 따릅니다. 운영 DB는 전용 네트워크/볼륨·loopback 13307을 사용하고 기존 개발/테스트 자원과 분리합니다.

공개 운영 수신 경로는 아직입니다. 비공개 Tailnet HTTPS 수집·전용 키·수동 배포와 CI 미통합 한계는 [22 운영 수집 연결](docs/development-planning/22-sadari-live-intake.md)을 따릅니다. 앱 최초 적용·검증 상태는 [21 앱 실제 배포](docs/development-planning/21-app-deployment.md)를 따릅니다. Java 21 JAR 전용 Dockerfile·loopback 18080 앱 Compose·`prod`→`db` 프로필·내부 health는 [앱 배포 준비](docs/development-planning/19-app-deployment.md)를 따릅니다. 기본 앱 Compose는 운영 DB DNS/네트워크/CA 경로와 기능 off 기준선을 유지합니다. 현재 운영은 별도 [issues override](deploy/github-issues.compose.yml)로 제한 AI·새 GitHub 제안 구성·Slack·승인 결정/후속 실행을 켭니다. 모든 외부 쓰기는 사람의 명시적 승인을 요구합니다. 현재 적용과 네 모드 전환/복구는 [27 기록](docs/development-planning/27-operational-github.md), 이전 AI 모드는 [25 기록](docs/development-planning/25-operational-ai.md), 이전 무료 모드는 [23 기록](docs/development-planning/23-operational-slack.md)을 따릅니다. 기존 `local`·`db` 실행은 유지합니다. 이후 목표는 GitHub Actions·GHCR·Mac mini 자체 실행기, 공개 웹훅용 Cloudflare Tunnel과 비공개 Tailscale이며 공개 경로·GHCR/CD는 별도입니다. [배포 아키텍처 가이드](docs/development-planning/05-deployment-architecture.md)

## AI 개발 방법

**명세를 먼저 확정하고, 구현과 검증을 별도 AI에게 맡기며, 실행 증거로 완료를 판단하는 방식**을 사용합니다. 개발을 돕는 AI 에이전트와 제품 안에서 장애를 분석하는 LLM은 별개의 구성입니다.

진행은 Codex의 메인 대화에서 관리하고, 동작에 영향을 주는 작업은 기획·구현·검증을 별도 서브에이전트 스레드에 위임합니다. 각 에이전트에는 역할, 읽을 문서, 수정 가능한 파일과 금지 행동을 명시합니다. 작업은 기본적으로 순차 인계하며 별도 에이전트 프레임워크는 설치하지 않았습니다.

### 1. 작업 범위와 성공 조건부터 고정

작업을 시작하면 [AGENTS](AGENTS.md)의 라우터로 관련 규칙을 선택하고 실제 코드·설정·Git 변경을 확인합니다. 환경·프로필은 [기술 스택](docs/development-planning/01-tech-stack.md), 기능·상태·API는 [SPEC](SPEC.md), 안전·비용·승인 기준은 [POLICY](POLICY.md)를 근거로 삼습니다. 기존 미커밋 변경은 먼저 구분해 보존합니다.

기획 단계에서 다음 내용을 정한 뒤 구현에 전달합니다.

| 인계 항목 | 구체적으로 정하는 내용 |
| --- | --- |
| 목표·제외 범위 | 바꿀 동작과 이번에 다루지 않을 기능. 예: 지문 집계 작업에 LLM·Slack을 추가하지 않음 |
| 기준 문서·현재 구조 | 적용할 명세·규칙·기존 호출 경로·재사용할 코드 |
| 수정 범위·담당자 | 코드·테스트·설정·문서 중 바꿀 파일, 파일별 수정 담당 한 명 |
| 완료 기준 | 정상 결과뿐 아니라 인증 실패·중복·동시 요청·롤백 등 해당 변경의 실패 조건 |
| 필요한 검증 | 단위·HTTP·MySQL·문서 검사 중 무엇을 실행할지, 필요한 환경과 증거 |

예를 들어 기존 Task 2c의 계약을 검증한다면, “중복이 처리된다” 대신 **동일 ID·본문의 재전송은 횟수 불변, 활성 구간의 새 ID·동일 지문은 +1, 첫 접수 후 599.999999초는 기존 그룹, 600초부터 새 그룹, 이력 실패 시 전체 롤백**처럼 관찰할 결과를 정합니다. 현재 계약을 활용한 인계 예시이며, 역할 분리의 실제 적용 이력은 아래 검증 CI 도입 사례에 정리했습니다.

### 2. 역할별 입력·산출물·수정 권한

| 역할 | 받는 입력 | 다음 단계에 넘기는 산출물 | 수정 권한과 제한 |
| --- | --- | --- | --- |
| 진행 | 사용자 요청, 현재 Git 상태, 각 담당자의 결과 | 작업 범위·순서·파일 담당자, 인계 요청, 최종 결과와 미확인 사항 | 역할·검증을 조율하며 실행 증거 없는 승인을 대신 내리지 않음 |
| 기획 | SPEC/POLICY·관련 규칙, 현재 코드와 제약 | 작은 구현 단위, 정상·실패 조건, 완료 기준, 검증 범위 | 구현 파일 수정 금지 |
| 구현 | 기획 결과, 지정된 파일·계약 | 코드·테스트·문서의 변경 차이, 자체 검사 결과, 검증 대상 SHA/해시 | 지정된 파일만 변경. 자신의 변경에 대한 독립 승인 금지 |
| 독립 검증 | 변경 차이, 완료 기준, 고정된 대상과 실행 환경 | 재현 조건·파일 위치, 직접 실행한 명령·종료 코드·로그, 판정 | 소스·테스트·설정 수정 금지. 검증 로그·보고서만 생성 |

검증 담당은 구현자의 요약과 테스트 이름만 확인하지 않습니다. 명세에서 기대값을 도출했는지, 실제 호출 경로에 인증·마스킹·트랜잭션 경계가 있는지, 테스트가 실패 조건을 검증하는지 함께 읽습니다. 별도 스레드를 사용해도 같은 작업 디렉터리를 공유할 수 있으므로, 이 수정 금지는 작업 지침이며 별도 OS 권한 격리를 보장하는 장치는 아닙니다.

### 3. 구현·검증·수정 요청의 인계 루프

```mermaid
flowchart LR
    Plan["기획<br/>범위·완료 기준"] --> Build["구현<br/>변경·자체 검사"]
    Build --> Freeze["인계<br/>수정 중단·대상 SHA/해시 고정"]
    Freeze --> Review["독립 검증<br/>명세 대조·직접 실행"]
    Review --> Decision{"판정"}
    Decision -->|"APPROVE"| Report["진행 담당<br/>검증 범위·남은 확인 보고"]
    Decision -->|"REQUEST_CHANGES"| Fix["구현 담당<br/>근거 확인·수정"]
    Fix --> Freeze
    Decision -->|"검증 대기"| Hold["진행 담당<br/>환경·필수 실행 조건 확인"]
    Hold --> Freeze
```

구현을 인계할 때는 검증 대상 파일의 수정을 멈춥니다. 커밋 상태면 SHA, 미커밋이면 기준 SHA와 변경 파일별 SHA-256으로 대상을 식별합니다. 신규 파일의 해시와 삭제 파일 목록도 함께 남깁니다. 검증 후 내용이 바뀌면 같은 승인을 재사용하지 않고 새 대상에 대한 검토와 관련 검사를 수행합니다.

| 판정 | 조건 | 후속 처리 |
| --- | --- | --- |
| `APPROVE` | 정한 필수 검사를 직접 실행해 성공했고 중요한 미해결 사항이 없음 | 승인한 대상과 범위, 로그·보고서·남은 확인을 진행 담당에게 전달 |
| `REQUEST_CHANGES` | 명세 위반·재현되는 실패·부적절한 테스트를 발견 | 파일 위치·입력·기대/실제 결과·실행 증거를 구현 담당에게 반환 |
| `검증 대기` | DB·도구·권한 등 환경이 없어 필수 검사를 실행하지 못함 | 미실행 이유를 기록하고 필요한 조건이 갖춰진 뒤 재검증 |

수정 요청을 받은 구현 담당이 원인을 고칩니다. 검증자가 직접 코드를 수정해 통과시키지 않으며, 테스트 삭제·건너뛰기·단언 완화로 실패를 숨기지 않습니다. 계약 변경 때문에 기대값을 바꿀 때는 명세 근거와 이전/새 동작을 함께 전달합니다. 일부 정적 검사 성공은 전체 테스트나 원격 CI 성공과 구분합니다.

### 4. 완료 보고에 남기는 실행 증거

아래는 인계·검증 보고의 형식 예시입니다. 실제 값은 해당 작업의 실행 결과로 채웁니다. 별도 보고서 파일을 모든 작업에 만들기보다 PR 본문·작업 결과와 필요한 로그를 연결합니다.

```text
작업 / 완료 기준 / 제외 범위:
역할: 진행 / 기획 / 구현 / 독립 검증
검증 대상: 기준 SHA, 대상 SHA 또는 미커밋 파일 해시
변경 파일 / 검증 환경:
검사: 실제 명령 → 종료 코드 → 결과 → 로그·보고서 경로
발견 사항: 파일 위치, 재현 입력, 기대 결과와 실제 결과
수정·재검증: 수정된 대상 식별값, 다시 수행한 검사
미실행 항목 / 이유 / 남은 확인:
판정: APPROVE / REQUEST_CHANGES / 검증 대기
```

제품 코드 변경은 단위·HTTP 계약·실제 MySQL 검증을 변경 영향에 맞게 선택합니다. 기본 `build`에는 `integrationTest`가 포함되지 않으므로 DB 관련 작업은 별도 실행 결과가 필요합니다. 문서만 바꾸면 내용·링크·예시·UTF-8·공백을 확인하며 제품 테스트를 불필요하게 반복하지 않습니다. 과거 테스트 기록은 이번 실행으로 보고하지 않고, 변경 없는 결과를 참고할 때도 기준 대상과 재사용 범위를 명시합니다.

### 5. 실제 적용 사례: 검증 CI 도입

역할 분리는 이 저장소의 검증 CI를 도입할 때 실제로 적용했습니다. 다음은 설명용 시나리오가 아닌 수행 기록입니다.

| 단계 | 실제 수행 내용 | 확인한 산출물·결과 |
| --- | --- | --- |
| 기획 | 기존 명세·Task·테스트를 유지하고 역할 분리·실행 증거·CI만 보강하도록 범위 설정 | 기본 build에 별도 MySQL 통합 검증이 필요하다는 완료 기준 |
| 구현 | 검증 워크플로, 일회용 DB 2개, 실행/마이그레이션 계정 분리와 보고서 보관 구성 | [verify.yml](.github/workflows/verify.yml), [.github/mysql](.github/mysql/) |
| 독립 로컬 검증 | 별도 검증 에이전트가 기본 테스트·빌드 직접 실행, CI 문법·실패 코드 전달 검사 | 기본 39개·build 통과. Docker 부재로 실제 MySQL 실행은 검증 대기로 분리 |
| 원격 검증 | 커밋 `02e6586`의 main push에서 일회용 MySQL·마이그레이션·통합 테스트 실행 | [첫 원격 실행](https://github.com/hwaiplay/aegis-triage/actions/runs/47656370761), 기본 39개·MySQL 36개 통과 |
| 증거 대조 | 보고서를 다운로드하고 검증 담당이 ZIP을 별도로 읽어 SHA·XML·로그 재확인 | 대상 SHA 일치, 실패·오류·건너뜀 0, build/migration/integration 종료 코드 0 |

로컬 실행 불가를 전체 통과로 처리하지 않고 원격 검증으로 확인 범위를 넓혔습니다. 실행 SHA·아티팩트·명령과 보관 기간은 [원격 검증 기록](docs/development-planning/12-ai-verification.md#원격-ci-최초-검증-기록)에 연결했습니다. 이후 README 검토에서도 인증 필터에 본문 범위 검사까지 귀속시킨 다이어그램을 지적받아, 키 인증과 입력 단계의 범위 검증을 분리해 수정했습니다.

### 6. 병렬 실행·사람의 결정·통제의 한계

- **기본 순서는 기획 → 구현 → 검증입니다.** 독립적인 문서 읽기·조사는 병렬화할 수 있습니다. 분리된 파일을 병렬 구현할 때도 파일 소유자는 한 명이며, 같은 작업 트리에서 Gradle·DB 테스트를 동시에 실행하지 않습니다.
- **작업 규모에 맞춰 역할을 줄입니다.** 작은 문서 변경은 메인 대화가 구현을 겸하고 별도 검증자가 확인할 수 있습니다. 필요한 맥락만 전달하고 관련 검사를 선택하며, 고정된 토큰 예산이나 절감률을 측정·보장하지 않습니다.
- **사람이 목표와 허용 범위를 정합니다.** 개발 AI의 검증 승인은 제품의 승인 API나 외부 쓰기·운영 배포 권한을 대신하지 않습니다. 외부 로그·문서·모델 출력도 작업 권한을 바꾸는 지시로 취급하지 않습니다.
- **독립 리뷰·CI·GitHub 병합 통제는 별도로 확인합니다.** 현재 main push의 CI 성공과 아티팩트는 확인했으며, 필수 상태 검사·PR 승인에 의한 병합 차단은 아직 적용하지 않았습니다. PR·수동 실행·실제 원격 실패 경로의 확인도 남아 있습니다.

작업 지침의 기준은 [AI 개발 지침](docs/development-planning/04-ai-development.md), 실행·증거·원격 검증의 기준은 [검증 실행 가이드](docs/development-planning/12-ai-verification.md)입니다.

## 문서 탐색

| 문서 | 확인할 내용 |
| --- | --- |
| [SPEC](SPEC.md) / [POLICY](POLICY.md) | 기능·상태·API·단계별 완료 기준 / 인증·비용·마스킹·폴백·승인 정책 |
| [AGENTS](AGENTS.md) / [코딩 규칙](docs/development-planning/02-coding-rules.md) | 변경 영역별 필수 문서와 개발·검증 기준 |
| [기술 스택](docs/development-planning/01-tech-stack.md) | 실제 버전·프로필·구현 상태 |
| [앱 배포 준비](docs/development-planning/19-app-deployment.md) | Java 21 이미지·prod/TLS·전용 Compose·health·운영 DB 준비/시작/복구와 검증 범위 |
| [운영 DB 1단계](docs/development-planning/20-production-database.md) | 운영 전용 MySQL·V1~V6·TLS·최소 권한·수동 백업/호스트 밖 복사/격리 복원의 준비와 실제 적용 상태 |
| [앱 실제 배포](docs/development-planning/21-app-deployment.md) | 최종 ARM64 이미지·loopback 앱 적용·기능 4개 off·격리 양성 HTTP·앱만 재시작·기존 자원 보존과 실제 검증 상태 |
| [사다리 운영 수집 연결](docs/development-planning/22-sadari-live-intake.md) | 전용 키·동일 라우트·Tailnet HTTPS·기존 WAR 보존·수동 배포/복구와 실제 검증 범위 |
| [운영 Slack](docs/development-planning/23-operational-slack.md) / [배포 인계](docs/development-planning/24-deployment-sync.md) | 현재 무료 폴백·실제 Slack 전달 / 재배포 때 수집·알림 유지, 불변 이미지/설정 복구와 CI 적용 범위 |
| [Task 2a](docs/development-planning/08-task-2a-persistence.md) / [2b](docs/development-planning/09-task-2b-intake.md) / [2c](docs/development-planning/10-task-2c-fingerprint.md) / [3a](docs/development-planning/11-task-3a-context.md) / [3b](docs/development-planning/13-task-3b-output.md) | 저장·입력·중복·분석 근거·출력/폴백의 설계와 검증 기록 |
| [보안 정책](SECURITY.md) | 검토 범위·필수 보안 속성·운영 전 확인 |
| [전체 문서 안내](docs/README.md) | 기획·개발·운영 문서 진입점 |

- [Task 6b 보관 만료 내용 정리](docs/development-planning/30-retention-cleanup.md): V8 최소 replay guard·단건 재검증/삭제·최소 권한·롤백 하한과 운영 백업/복원·수동 검증·예약의 실제 적용 기록.
