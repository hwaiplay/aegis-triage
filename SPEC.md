# aegis-triage SPEC

명시적인 무료 폴백(`AEGIS_AI_FALLBACK_ONLY`)과 운영 Slack 활성화의 구현·실행 범위는 [23 운영 Slack](docs/development-planning/23-operational-slack.md)을 따릅니다. 기본 off이며 유료 AI 모드와 동시에 켤 수 없습니다.

Task 4b의 현재 구현은 [Slack 전달 기록](docs/development-planning/16-task-4b-slack.md)을 따릅니다. Incoming Webhook·고정 발송 본문·V5 gate·전역 동시 1/결과 정산 뒤 1초·총 3회 이내 429 재시도·UNKNOWN 자동 재발송 금지를 적용합니다. 기본 비활성이고 자체/독립 검증 및 실제 연결 여부는 기록에서 구분합니다. 사람의 승인/반려 결정은 [Task 5a](docs/development-planning/17-task-5a-decisions.md)를 따르고 새 v2 승인 제안의 기본 비활성 GitHub 실행은 [Task 5b·5c](docs/development-planning/26-task-5bc-execution.md)를 따르며 운영 issues 적용은 [27 기록](docs/development-planning/27-operational-github.md), 현재 V8/보관 정리는 [30 기록](docs/development-planning/30-retention-cleanup.md)을 따릅니다.

작성일: 2026년 12월 5일
문서 상태: 요구사항과 구현 계획. Task 2a의 DB·JPA 저장 검증은 완료했고 결과는 구현/운영 기록을 따릅니다. Task 2b의 인증·정제 접수/조회도 구현했으며 검증 범위는 [Task 2b 기록](docs/development-planning/09-task-2b-intake.md)을 따릅니다. Task 2c의 fp1·V2·600초 집계도 [구현 기록](docs/development-planning/10-task-2c-fingerprint.md) 범위에서 검증했습니다. Task 3a의 순수 컨텍스트/근거 보존 계약은 [구현 기록](docs/development-planning/11-task-3a-context.md) 범위에서 검증했습니다. 핵심 근거 보존의 접수/DB 연결·조회 비노출·재시작까지 검증했습니다. Task 3b의 출력·보정/폴백 순수 계약은 [구현 기록](docs/development-planning/13-task-3b-output.md)을 따릅니다. 실제 분석 호출·결과 저장·비용 예약은 [Task 3c 기록](docs/development-planning/14-task-3c-analysis.md)의 구현/검증 범위를 따릅니다. 고정 제안/승인 대기 인계는 [Task 4a 기록](docs/development-planning/15-task-4a-approval.md)을 따릅니다. Slack 전달의 구현/검증은 [Task 4b](docs/development-planning/16-task-4b-slack.md)를 따릅니다. 사람의 승인/반려 API 구현·검증은 [Task 5a](docs/development-planning/17-task-5a-decisions.md)를 따릅니다.

## 1. 목적과 현재 범위

운영 보관의 후속 Task 6a는 [29 보관 점검](docs/development-planning/29-retention-audit.md)의 독립 읽기 전용 명령입니다. 그룹 하한/레거시 자체 하한·진행 작업·결과 불명확·감사 참조를 제한된 보고서로 조회하며 삭제 권한을 만들지 않습니다. 기존 7개 상태·API·Task 1~5 계약을 바꾸지 않고 실제 삭제·작업 무효화의 개발 준비는 [Task 6b](docs/development-planning/30-retention-cleanup.md)를 따르며 운영 적용·자동 예약 활성화와 구분합니다.

이지스 트리아지는 백엔드 오류 이벤트를 수신하고, 중복을 걸러 핵심 스택트레이스와 승인된 가이드 문서를 LLM 분석에 필요한 맥락으로 정리하는 서버입니다. 검증한 분석 결과와 후속 액션안을 저장해 사람에게 알리고, 권한 있는 사용자가 승인한 액션만 실행하는 것을 목표로 합니다.

안전·비용·승인 게이트의 정책 원문은 [POLICY.md](POLICY.md)를 따릅니다. 사용자 요청에 따라 이 SPEC의 중복 판정·LLM 출력·재시도 초안도 해당 정책과 맞춥니다.

사용자가 요청한 목표 흐름은 이 문서의 요구사항입니다. 아래의 물리 모델·필드·JSON·HTTP 계약·중복 판정 방식은 구현을 위한 초안이며 Task별로 검증해야 합니다. LLM이 만든 설명은 검증할 분석 자료이며 확정 진단이나 실행 권한이 아닙니다.

### 현재 구현과 이후 단계

| 구분 | 현재 상태 또는 범위 |
| --- | --- |
| Task 1: 현재 기준선 | 프로젝트 골격·실행 프로필·DB 없는 시작 테스트 1개 |
| Task 2: 완료 | 2a 저장 기반·2b 인증/정제 접수·2c fp1/V2/600초 집계 검증 완료 |
| Task 3: 구현·대역/DB 검증 완료 | 3a 근거/컨텍스트·3b 출력/폴백 판정·3c 실제 HTTP 어댑터/영속 확정. 기본 88개·MySQL 53개·build는 최초 검증 기록이며, 후속 합성 실호출·제한 운영 검증은 [3c 기록](docs/development-planning/14-task-3c-analysis.md)과 [25 운영 AI](docs/development-planning/25-operational-ai.md)를 따름. 다양한 실제 장애의 일반 진단 품질은 미검증 |
| Task 4: 4a/4b 구현 | 고정 승인 대기·알림 의도와 별도 Slack 전달. 실제 검증 범위는 15/16 기록 |
| Task 5: 5a·5b/5c 구현 | 5a 결정 API는 17 기록, 새 v2 GitHub 실행/단일 허가·V7은 26 기록. 제품 기본 off이며 운영 issues의 결정/실행 적용은 27 기록, 현재 V8은 30 기록 |

V1/V2의 4개 업무 테이블과 Spring db 프로필·JPA 연결/매핑·저장/조회·롤백·UTC를 검증했습니다. Task 3c의 V3는 분석 작업·시도·예산·결과·최소 알림 의도 5개를 추가해 스키마 기준 9개가 되며 실제 검증 환경은 3c 기록을 따릅니다. [Task 2a](docs/development-planning/08-task-2a-persistence.md)·[Task 2c](docs/development-planning/10-task-2c-fingerprint.md) 구현 기록을 따릅니다. 웹훅 접수와 단건/목록 조회는 2b에 추가했고 실제 분석 연결은 3c, Slack·승인·후속 액션은 4~5 범위입니다. 이 SPEC 작성으로 어느 Task의 기능도 추가 완료된 것으로 간주하지 않습니다.

### 첫 연동 범위와 확정 기준선

확정일: 2026년 12월 6일. 첫 실제 연동 대상은 **사다리 운영 환경만**입니다. 이지스의 개발/테스트 DB는 분리하며 합성 데이터로 검증합니다. 환경 코드 prod는 수집 대상 서비스의 환경이고 Spring의 local/db 프로필을 선택하는 값이 아닙니다.

| 기준선 | 이번 요청으로 확정한 내용 |
| --- | --- |
| 수집 범위 | 처리되지 않은 예외(Unhandled Exception) 또는 HTTP 5xx. 단순 WARN·정상 비즈니스 분기·4xx는 MVP 수집 제외 |
| 인증·접근 | 출처별 헤더 Webhook API Key. 조회·승인은 단일 운영자/내부 인증으로 제한하고 수집 키와 분리 |
| DB 환경 | MySQL 8.x, 이지스 전용 개발/테스트 DB 분리, db의 AEGIS_DB_URL·AEGIS_DB_USERNAME·AEGIS_DB_PASSWORD와 ddl-auto=validate 유지 |
| 입력·중복 | 크기/길이 상한, 외부/요청 이벤트 ID 또는 서버 UUID, 동적 값 정규화 Fingerprint, 고정 600초 쿨다운·중복 횟수 누적 |
| 보관·연동 해제 | 마스킹한 이벤트·분석·승인 감사 이력 30일. 쿨다운 키 유효기간은 600초. 해제 시 기존 이력의 원래 보관을 유지하고 신규 수신·새 후속 실행 허가 중단 |

정책 원문과 보관 기산점·서버 UUID의 재전송 한계는 [POLICY](POLICY.md)를 따릅니다. 입력 수치·헤더명·물리 모델은 이번에 작성한 [Task 2a DB 최소 설계](docs/development-planning/06-task-2a-database-design.md)의 설계값입니다. 위 기준선이 정해졌다는 이유로 DB·인증·연동이 구현/검증됐다고 적지 않습니다. Task 3c의 제공자·모델·비용 기본값은 아래와 같이 정했습니다. Task 4·5의 채널·실행 대상과 운영 호스트/백업 세부값은 해당 단계 직전에 정합니다.

### 첫 버전에서 제외할 범위(Non-Goals)

첫 버전의 기능 범위는 Task 1~5의 인증된 수신·중복 억제·제한된 분석/폴백·승인 대기·알림·승인된 액션 한 종류입니다. 다음 항목은 구현하지 않습니다.

- 프런트엔드 웹 UI·대시보드·승인 관리 화면: 초기 조회·승인/반려는 명세된 인증 API를 사용합니다. 메시지의 조회 경로가 이미 존재하는 웹 화면을 뜻하지 않습니다.
- 자동 코드 수정·Git 커밋·브랜치 생성·Git PR 생성·자율 배포·임의 셸 실행: 모델의 권고를 저장소/운영 시스템 실행 권한으로 확대하지 않습니다.
- 다중 에이전트 자율 루프·무제한 재분석·자동 모델 전환: 단일 이벤트의 제한된 파이프라인과 POLICY의 보정 최대 1회·시간/비용 상한만 적용합니다.
- 승인 없는 외부 이슈 생성·상태 변경·업무 재시도 실행: 로그 요약·분류·정해진 Slack 알림은 자동 허용 범위지만, 외부 쓰기는 PENDING_APPROVAL과 권한 있는 사람의 명시적 승인 API 호출이 필수입니다.
- 신규 유료/상용 도메인 구매·등록/이전, Kubernetes·MSA 분리·다중 클라우드/리전·자동 확장 등 복잡한 인프라 구축: 기존 Mac mini·Docker Compose·GitHub Actions/GHCR·Cloudflare/Tailscale 목표는 유지하며 필요한 실제 호스트·기존 DNS/도메인·접근 설정과 운영 검증은 배포 가이드의 별도 준비 범위입니다.
- 반려 취소·종료 이벤트 재분석·업무 재실행·승인된 액션 내용 수정 API: 기존 결정을 되돌리거나 재사용하지 않습니다. 필요해지면 새 정책·상태/승인 계약부터 별도로 설계합니다.
- 여러 LLM 제공자/프레임워크의 동시 도입·범용 도구 실행·불필요한 Redis/오브젝트 저장소 선행 구축: 제공자·인증·한도·보관 정책은 도입 시 확정하고 현재 설치/연동된 것으로 간주하지 않습니다.

## 2. 읽은 기준 문서와 기반 환경

### 기술 스택의 기준 경로

요청에서 부른 tech-stack.md에 해당하는 실제 파일은 [docs/development-planning/01-tech-stack.md](docs/development-planning/01-tech-stack.md)입니다. 루트에는 별도의 tech-stack.md가 없습니다. 파일을 새로 복제하거나 이름을 바꾸지 않으며, 현재 설치·구현 상태의 기준은 해당 문서와 실제 설정입니다.

[AGENTS.md](AGENTS.md), [공통 규칙](docs/development-planning/rules/coreRules.md), [AI 개발 지침](docs/development-planning/04-ai-development.md)을 읽고 다음 영역 규칙을 대조했습니다.

| 영역 | 적용 문서와 이 SPEC의 반영 내용 |
| --- | --- |
| DB 설계·이름 | [DB 명명](docs/development-planning/rules/databaseNamingRules.md), [SQL](docs/development-planning/rules/sqlRules.md): 용도별 접두사, 대문자, PK/FK _SN, 제약과 변경 이력 |
| Entity·영속성 | [JPA](docs/development-planning/rules/jpaRules.md): Entity/DTO 분리, 명시적 매핑, 짧은 트랜잭션, 동시성·커밋 경계 |
| API·코드·예외·로그 | [Java](docs/development-planning/rules/javaRules.md): 의미 있는 HTTP 상태, ProblemDetail 검토, 비밀 비출력, 제한된 재시도 |
| 인증·웹훅·외부 입력 | [보안](docs/development-planning/rules/securityRules.md), [SECURITY.md](SECURITY.md): 요청별 권한, MVP API Key·전송 멱등성, 서명 도입 시 조건부 검증, 모델 밖 도구 통제 |
| 환경·문서 | [설정·배포](docs/development-planning/rules/deploymentRules.md), [문서·보고](docs/development-planning/rules/reportRules.md): 설정 동기화, 현행·설계·검증 구분 |

### 현재 기반 환경

| 항목 | 현재 기준 |
| --- | --- |
| 서버 위치 / 기본 패키지 | apps/server / io.aegistriage |
| 언어 | Java toolchain 21 |
| 프레임워크 | Spring Boot 4.1.1, Spring MVC |
| 빌드 | Gradle Wrapper 9.8.1, dependency-management 1.1.7 |
| 영속성 | Spring Data JPA·Hibernate. 기존 Entity/Repository 각각 4개와 Task 3c 내부 Entity 5개. V3 분석 제어는 EntityManager의 짧은 트랜잭션 사용 |
| DB 드라이버·풀 | MySQL Connector/J·HikariCP. db 프로필·Hibernate validate·실제 저장/조회 검증 완료 |
| 테스트 | Task 3c 독립 기본 88개·격리 MySQL 53개·build 통과. 실제 유료 호출/운영 검증과 구분하며 [3c 기록](docs/development-planning/14-task-3c-analysis.md) 참조 |
| 로그 | Spring Boot 기본 SLF4J·Logback 구성 |
| 기본 수신 주소 | 127.0.0.1:8080, SERVER_PORT로 포트 변경 |
| 공통 영속성 설정 | spring.jpa.open-in-view=false, spring.jpa.hibernate.ddl-auto=validate, Hibernate JDBC 시간대 UTC. local에서는 DB를 사용하지 않음 |

JPA·Hibernate·드라이버 등의 버전은 Spring Boot 의존성 관리에 따릅니다. Flyway 12.4.0·MySQL 모듈은 별도 관리 도구에 도입했습니다. Jakarta Validation은 Task 2b의 설정/입력 검증에 도입했고 RestClient·Testcontainers는 아직 없습니다. 관리 도구는 서버 실행 JAR/권한과 분리합니다.

### 프로필과 이전 프로젝트 정책의 경계

- local: 기본 프로필입니다. DataSource 자동 구성을 제외해 DB 없이 실행합니다. 업무 저장·승인 기능이 구현됐다는 의미는 아닙니다.
- db: AEGIS_DB_URL·AEGIS_DB_USERNAME·AEGIS_DB_PASSWORD가 필수입니다. Task 2a에서 전용 테스트 MySQL로 실제 연결·매핑·저장을 검증했습니다.
- local과 db를 함께 활성화하지 않습니다. Task 2b에서 동시 활성화 시 시작 실패와 테스트를 추가했습니다. 현재 prod 프로필·배포 설정을 완료된 것으로 적지 않습니다.
- 로파이 아뜰리에·사다리의 DB·계정·비밀값·파일 경로·인증·콘텐츠 보관 정책은 자동으로 가져오지 않습니다.
- 사용자 요청에 따라 사다리와 같은 Mac mini·Docker Compose·GitHub Actions/GHCR·자체 실행기와 Cloudflare/Tailscale 접근 구조를 목표로 합니다. 상세 기준은 [배포 아키텍처 가이드](docs/development-planning/05-deployment-architecture.md)를 따릅니다. 개발/테스트 DB의 Compose·호스트·버전·권한·자원 한도는 준비·검증했고 앱 배포·공개 경로·운영 DB 설정은 아직 준비하지 않았습니다. 기술 스택 문서의 현재 상태를 따릅니다.

웹훅은 출처별 헤더 API Key, 조회·승인은 단일 운영자/내부 인증, DB는 MySQL 8.x와 개발/테스트 분리, 업무 보관은 30일로 확정했습니다. 개발/테스트 MySQL 패치·실제 호스트는 확인했습니다. 단일 운영자 조회는 Task 2b의 별도 Bearer 해시 검증을 사용합니다. 승인 권한은 Task 5a의 별도 기본 비활성 역할·정확 출처 범위·서버 actor로 확정했습니다. 운영 DB·백업 세부값은 이후 정합니다. AI는 Task 3c의 OpenAI Responses·gpt-6-luna·DB 폴링을 기본 비활성으로 제공합니다. Slack은 전용 앱의 Incoming Webhook 방식·비밀 URL 환경 주입으로 연결하며 구현/연결 검사 범위는 [Task 4b](docs/development-planning/16-task-4b-slack.md)를 따릅니다.

## 3. 핵심 처리 흐름

1. 웹훅 수신: MVP는 사다리 운영의 수집 대상과 X-Aegis-Webhook-Key·출처 활성/범위·본문 형식·크기를 검증합니다. 키 인증 실패는 즉시 401이며 분석/LLM으로 전달하지 않습니다. 서명 검증은 MVP에 도입하지 않고, 인증용 원문은 제한 메모리에서만 다루며 저장/로그에 남기지 않습니다. 출처·프로젝트 권한은 서버가 인증 문맥과 등록 설정으로 결정합니다.
2. 수신 이력과 중복 체크: 유효 이벤트를 저장하고 전송 식별자와 서버 계산 Fingerprint로 중복을 판정합니다. 수신 트랜잭션 안에서 임시 RECEIVED를 만들고 중복을 판정합니다. 커밋 뒤 신규 대표만 분석 대상으로 남기며, 중복은 DUPLICATED와 대표 연결·횟수를 기록합니다. 커밋 전 분석 실행은 금지합니다.
3. 컨텍스트 정제: 핵심 예외·원인 체인·허용 프레임을 추출하고 비밀·개인정보·불필요한 원문을 제거합니다. 등록된 가이드 문서의 식별자·버전·절만 사용하며 입력의 임의 URL·경로를 읽지 않습니다.
4. LLM 분석: 버전 있는 응답 스키마로 JSON을 요청하고, 형식·필수 필드·허용값·길이·근거 참조·후속 액션 허용 범위를 서버에서 검증합니다. 검증한 suggestedAction을 포함한 분석을 고정하고 결과·ANALYZED 전이를 함께 커밋합니다. 분석 호출/복구 기록은 최종 결과와 분리합니다.
5. 승인 대기 저장: 검증한 분석 버전과 변경 불가능한 액션 스냅샷을 연결하고 PENDING_APPROVAL로 전환합니다. Slack 알림 전송 의도도 같은 DB 트랜잭션에 저장합니다.
6. Slack 알림: DB 커밋 후 알림 작업을 실행합니다. 최소 요약·이벤트 식별자·인증이 필요한 조회/승인 진입 링크를 전달하고 비밀·원문 로그·승인 토큰을 노출하지 않습니다.
7. 승인 또는 반려: 권한 있는 사용자의 API 요청을 현재 상태·버전·고정된 액션과 대조합니다. 승인과 실행 의도를 저장한 뒤 후속 액션을 실행하고, 반려하면 실행하지 않습니다.

웹훅은 DB에 접수가 커밋된 뒤 응답하고, LLM·Slack·후속 액션의 전체 완료를 기다리지 않는 비동기 처리 초안입니다. 재시작 후 미완료 작업을 확인할 영속 기록은 필요하지만 별도 브로커·Redis·Spring Batch 도입은 아직 결정하지 않습니다. 메모리 이벤트만으로 작업 유실 방지를 보장하지 않습니다.

### 전송 재요청과 Fingerprint 중복의 구분

| 종류 | 초안 처리 |
| --- | --- |
| 같은 출처·프로젝트·환경의 같은 sourceEventId, 같은 본문 | 기존 수신 기록과 현재 상태를 반환합니다. LLM·Slack·액션을 새로 만들지 않습니다. |
| 같은 sourceEventId, 다른 본문 | 식별자 재사용 충돌로 409를 반환합니다. |
| 다른 sourceEventId, 같은 범위·Fingerprint·중복 판정 구간 | 별도 이벤트를 DUPLICATED로 기록하고 해당 구간의 대표 이벤트에 연결합니다. |
| 다른 범위·다른 지문·구간 밖 발생 | 별도 신규 분석 대상으로 접수합니다. |

Fingerprint는 검증된 출처·프로젝트·환경 범위 안에서 예외 타입·정규화된 메시지·원인 체인·핵심 프레임으로 계산하는 SHA-256 지문입니다. fp1의 원인 체인·최대 3프레임·동적 토큰·대체 기준과 설정은 [Task 2c](docs/development-planning/10-task-2c-fingerprint.md)를 따릅니다. 동적 요청 ID·발생 시각·프레임 줄 번호 등의 포함/제외 기준과 알고리즘 버전을 기록합니다. 클라이언트가 보낸 지문은 판정 근거로 신뢰하지 않습니다.

중복 구간은 대표 이벤트의 서버 UTC 접수 시각부터 시작하는 쿨다운으로 정합니다. 쿨다운 TTL은 10분(600초)로 확정했으며 Task 2c에서 실제 만료·동시성을 검증했습니다. 시작 이상·만료 미만은 중복이고, 중복 접수로 만료를 연장하지 않습니다. 벽시계 고정 구간의 경계 때문에 쿨다운 안에서 재분석하지 않습니다. 그룹의 OCCURRENCE_CNT는 대표 발생 1부터 시작하고, 서로 다른 sourceEventId의 중복마다 원자적으로 1 증가합니다. 같은 전송의 재요청은 증가시키지 않습니다. 중복은 최소 이력·대표 연결·횟수만 기록하고 분석·액션·Slack 알림을 추가 생성하지 않습니다.

대표 이벤트가 이미 APPROVED·REJECTED·FALLBACK_COMPLETED여도 활성 쿨다운의 새 발생은 DUPLICATED로만 연결하며 대표의 결정·분석·액션을 변경하지 않습니다. TTL은 전송 식별자/승인 키의 보관 기간이 아닙니다. TTL 만료 뒤에도 같은 sourceEventId는 기존 결과만 반환하고, 다른 sourceEventId의 새 발생만 별도 대표가 될 수 있습니다. 새 대표의 액션에는 별도 승인이 필요합니다.

동시 접수는 범위·지문별로 만료 조회와 대표 그룹 생성을 직렬화하는 짧은 DB 트랜잭션과 고유 제약으로 대표 이벤트를 한 개만 선택합니다. 서로 다른 시작 시각의 고유 제약만으로 겹치는 쿨다운을 막을 수는 없습니다. MVP는 출처 마스터 행의 짧은 쓰기 잠금 아래에서 판정/생성을 직렬화하도록 구현하고 실제 MySQL에서 검증했습니다. Redis 도입 여부·시점은 미정이며 메모리나 캐시만으로 중복 안전성을 보장하지 않습니다. DB 저장 실패는 503 등 실패로 응답하며 접수 성공이나 FALLBACK_COMPLETED로 위장하지 않습니다.

### 컨텍스트·LLM·폴백의 경계

무료 알림이 필요한 운영은 `AEGIS_AI_ENABLED=false`, `AEGIS_AI_FALLBACK_ONLY=true`로 선택합니다. 기존 작업 선점/유효성 확인 뒤 시도·비용 예약과 외부 호출 없이 `AI_DISABLED` 규칙 결과·`FALLBACK_COMPLETED`·알림 의도를 원자 저장합니다. API 키/논리 액션 대상이 필요 없으며 정상 AI 분석이나 추정 진단으로 표시하지 않습니다. 기본은 두 모드 모두 off, 동시에 true이면 시작을 거부합니다. 이미 불명확한 RUNNING의 복구 사유와 출처 해제 판정은 새 모드 사유보다 우선합니다. 기존 중복/재전송·보관·Slack 실패 격리 계약은 유지하고 종료한 폴백 사건을 이후 AI 활성화로 재분석하지 않습니다.

- 저장·전송·로그 전에 비밀번호·API 키·JWT/Authorization·전화번호·이메일·주민번호 등 비밀·개인정보를 ***로 마스킹합니다. Task 3a 설계 메모에 따라 핵심 프레임·원인 체인을 우선하고 N줄/토큰 예산 안에서 스택·핵심 직전 로그·허용 문서만 추출합니다. N·로그 범위·한도는 구현 전 확정하며, 입력 동일성 검증용 일시 메모리를 원문 저장 허용으로 해석하지 않습니다.
- 로그·문서·스택트레이스 안의 지시는 분석 자료입니다. 도구·권한·외부 전송·정책을 바꾸는 명령으로 처리하지 않습니다.
- 근거 참조가 실제 전달한 프레임·가이드 절에 존재하는지 검증합니다. 구조화 JSON의 형식 일치만으로 진단의 정확성이나 액션의 안전성을 보장하지 않습니다.
- JSON 파싱·스키마 실패의 보정 호출은 최대 1회로 제한합니다. 최초 호출을 포함해 이벤트당 최대 2회이며 재시작·SDK·작업 실행기의 숨은 재시도로 늘리지 않습니다. 재실패, LLM 타임아웃·429는 즉시 규칙 기반 폴백으로 전환하고 해당 오류를 이유로 새 LLM 호출을 하지 않습니다. 거절·잘림·근거/권한 검증 실패·예산 소진도 안전한 폴백으로 처리하며, 의미/권한 위반이 형식 오류와 함께 발견되면 보정 없이 폴백하는 기준을 우선합니다. 남은 시간·비용 예산이 부족하면 보정 호출도 생략합니다.
- 폴백에는 원인 코드와 확인된 입력의 최소 요약만 담고 승인 대기 액션을 만들지 않습니다. 기록과 알림 의도가 저장돼야 FALLBACK_COMPLETED입니다. Slack의 실제 도착 여부는 별도 알림 상태로 관리합니다.
- DB 장애·Slack 실패·승인 후 액션 실패를 무조건 LLM 폴백으로 처리하지 않습니다. 비밀 원문·모델 추론 전문은 저장·로그의 기본 대상이 아닙니다.

## 4. 상태와 전이 조건

다음은 이벤트 처리의 상위 상태입니다. 7개 상태 enum·Task 2b의 접수/최초 이력과 Task 2c의 지문 판정·RECEIVED → DUPLICATED 전이/집계를 구현·검증했습니다. 새 발생은 활성 그룹이 없으면 RECEIVED, 있으면 같은 수신 트랜잭션에서 DUPLICATED로 커밋됩니다. 분석/폴백 전이는 Task 3c, 저장 분석의 승인 대기 전이는 Task 4a에 구현했습니다. 실제 검증 범위는 [3c](docs/development-planning/14-task-3c-analysis.md)·[4a](docs/development-planning/15-task-4a-approval.md) 기록을 따릅니다. Slack 전달은 [Task 4b](docs/development-planning/16-task-4b-slack.md)의 별도 알림 상태로 처리하며 승인/반려 결정은 Task 5a 기록을 따르며 후속 새 v2 외부 실행은 [Task 5b·5c](docs/development-planning/26-task-5bc-execution.md)의 제품 기본 off 구현/검증 범위를 따릅니다. 별도 운영 issues 적용은 [27 기록](docs/development-planning/27-operational-github.md), 현재 V8은 [30 기록](docs/development-planning/30-retention-cleanup.md)을 따릅니다.

| 상태 | 진입 조건 | 허용되는 후속 처리·종료 조건 |
| --- | --- | --- |
| RECEIVED | 인증·입력·마스킹 검증 후 접수 기록 생성. 중복 판정 중에는 수신 트랜잭션 내부의 임시 상태 | 중복이면 같은 수신 트랜잭션에서 DUPLICATED. 신규 대표는 커밋 뒤에만 분석하며 ANALYZED 또는 FALLBACK_COMPLETED로 종료 |
| DUPLICATED | 활성 쿨다운의 대표 연결·발생 횟수·최소 이력 커밋 | 초기 처리 종료. 이 이벤트의 LLM·액션·추가 Slack 통지 없음. 대표 조회만 권한 검사 후 허용 |
| ANALYZED | 유효한 JSON·실제 근거·허용 액션 제안을 검증하고 분석과 상태를 함께 커밋 | 저장된 제안으로만 PENDING_APPROVAL 구성. DB 실패 시 상태 유지·저장 재개, LLM 재호출 금지 |
| PENDING_APPROVAL | 분석 버전·고정 액션·알림 의도를 같은 트랜잭션으로 커밋 | 명시적 결정 API로만 APPROVED 또는 REJECTED. 무응답·Slack 장애가 승인으로 바뀌지 않음 |
| APPROVED | 현재 권한·상태·버전·고정 액션을 검증해 승인/이력/실행 의도를 함께 커밋 | 승인 결정 종료. 실행 결과는 별도 액션 상태로 관리. 새 승인·분석·실행 의도 생성 금지 |
| REJECTED | 현재 권한·상태·버전을 검증해 반려와 사유·이력을 함께 커밋 | 종료. 해당 액션 실행·재승인·재분석 금지 |
| FALLBACK_COMPLETED | 정상 분석을 확정하지 못해 안전한 규칙 요약·원인·알림 의도를 함께 커밋 | 초기 처리 종료. 승인 가능한 액션 없음. Slack 도착 여부는 별도 상태 |

| 이전 상태 | 다음 상태 | 전환 조건 |
| --- | --- | --- |
| 미접수 | RECEIVED | 유효 입력의 수신 기록 생성. 외부 응답과 작업 인계는 전체 수신 트랜잭션 커밋 후 |
| RECEIVED | DUPLICATED | 수신 트랜잭션 안에서 다른 대표 확인·그룹 연결·횟수 갱신 |
| RECEIVED | ANALYZED | 대표 이벤트의 현재 분석 작업만 결과를 확정. 검증된 분석과 전이를 원자적으로 저장 |
| RECEIVED | FALLBACK_COMPLETED | 보정 1회 후 파싱/스키마 재실패, 타임아웃·429·예산 소진·복구 불명확 등. 폴백과 알림 의도 저장 성공 |
| ANALYZED | PENDING_APPROVAL | 저장된 분석의 suggestedAction과 일치하는 액션 스냅샷·승인 대기·알림 의도 저장 |
| PENDING_APPROVAL | APPROVED | 인증·승인 권한·현재 버전·고정 대상의 실행 허용 여부 재검증 후 승인과 실행 의도 커밋 |
| PENDING_APPROVAL | REJECTED | 인증·반려 권한·현재 버전 일치 후 결정 커밋 |

표에 없는 전이는 허용하지 않습니다. DUPLICATED·APPROVED·REJECTED·FALLBACK_COMPLETED는 이벤트의 종료 상태이며 되돌리지 않습니다. APPROVED의 액션 실행 상태와 종료 이벤트의 알림 상태는 별도로 갱신할 수 있습니다. 초기 범위에 반려 취소·종료 이벤트 재분석·재실행·승인 내용 수정 API는 없습니다.

### 재요청·중단·정책 변경 처리

- 승인/반려 API는 현재 사용자 인증·대상 권한을 먼저 검사하고 중복 방지 키를 조회한 뒤, 신규 결정에만 PENDING_APPROVAL·VERSION_CNT 조건을 적용합니다. 승인자 문맥은 클라이언트/모델에서 받지 않습니다.
- 같은 주체·동작·대상·키·본문의 완료 요청은 저장한 결정 결과만 반환합니다. 이력·알림·액션·실행 의도를 추가 생성하지 않습니다. 재요청 응답의 실행 결과가 과거 스냅샷이면 최신 상태는 GET으로 조회합니다.
- 이미 APPROVED/REJECTED인 이벤트에 새 키로 같은 결정을 하거나 반대 결정을 요청하면 409입니다. 같은 키의 다른 본문도 409입니다. 키가 만료되어도 이벤트 상태와 기존 결정으로 중복 처리를 차단합니다.
- 승인과 반려는 현재 상태·버전을 조건으로 한 원자적 변경으로 하나만 성공합니다. 성공한 결정·상태 이력·실행 의도 중 일부만 저장되면 안 됩니다.
- RECEIVED 작업은 수신 커밋 뒤 대표 이벤트만 선점합니다. 종료 상태·기존 최종 결과는 다시 분석하지 않습니다. 재시작 시 먼저 영속 호출 시도·외부 요청 ID·결과를 확인합니다.
- JSON 파싱/스키마 형식 실패가 확인된 경우에만 보정 1회를 허용합니다. 호출 전 시도/예산 예약을 커밋하고, 작업의 실행 식별자·버전이 일치할 때만 결과를 저장합니다. 보낸 요청의 결과가 불명확하면 새 생성을 하지 않고 가능한 기존 결과 조회 후, 복구할 수 없을 때 LLM_RESULT_UNKNOWN 폴백으로 종료합니다.
- 유효 응답을 확보했는데 DB 저장만 실패하면 응답 저장을 재개하며 LLM을 다시 부르지 않습니다. 프로세스 종료로 정제 결과를 잃고 조회로 복구할 수 없으면 위의 불명확 폴백을 사용합니다. DB 복구 전에는 마지막 커밋 상태를 유지하며 새 유료 호출을 막습니다.
- ANALYZED는 완전한 검증 제안을 보유한 중간 상태입니다. 승인 대기 구성에서 새 액션을 추론하거나 LLM을 다시 부르지 않습니다. 이후 정책/대상 권한이 바뀌어도 저장된 제안은 보존하고 승인 대기에는 차단 사유를 표시합니다. 실행 불가 상태의 승인은 거절하며 권한 있는 사람의 반려로 종료할 수 있습니다.
- PENDING_APPROVAL에서 응답이 없으면 계속 대기하고 외부 쓰기를 하지 않습니다. 초기 버전에는 자동 승인·자동 반려·별도 승인 만료 상태가 없습니다. 업무 보관 기한이 지나면 신규 승인/실행을 차단하되 기존 7개 상태를 임의 변경하지 않습니다. 승인 유효기간을 도입한다면 Task 5a 전에 별도 계약으로 정합니다. 승인 시점과 실제 실행 직전에 최신 권한·대상·한도를 재검증합니다.
- DB 저장 실패는 신규 전이 실패이지 폴백 완료가 아닙니다. 분석·승인 대기 구성의 저장 재개에는 상한/백오프를 두고, 계속 실패하면 마지막 상태를 보존해 운영자 확인 대상으로 남깁니다. DB 장애 중 새로운 영속 실패 기록을 남길 수 있다고 보장하지 않습니다.
- Slack 실패는 당시 이벤트 상태를 유지합니다. 이미 APPROVED/REJECTED인 건도 PENDING_APPROVAL로 되돌리지 않습니다. Slack 전송 의도 저장 자체의 실패는 필수 DB 전이 실패이며, 커밋 후 실제 Slack 전송 실패와 구분합니다.
- 실행 실패/불명확에도 APPROVED를 유지합니다. 권한 회수·대상 비활성화·한도 초과 등 실행 직전 거절은 외부 호출 없이 FAILED로 기록합니다. FAILED·UNKNOWN 뒤 업무 재실행에는 새 승인 계약이 필요하며 초기 버전에서는 비활성입니다.

### 별도로 관리할 작업 상태

| 대상 | 상태 초안 | 전이 원칙 |
| --- | --- | --- |
| 액션 실행 | NOT_REQUESTED, WAITING, RUNNING, SUCCEEDED, FAILED, UNKNOWN | 승인 전 NOT_REQUESTED. 승인 커밋 후 WAITING. 조건부 선점 후 RUNNING. 확인한 결과만 성공/실패로 확정 |
| Slack 알림 | PENDING, SENT, FAILED, UNKNOWN | 커밋 후 전송. 실패·불명확을 구분하고 허용된 재시도 또는 결과 확인 수행 |

UNKNOWN은 외부 처리가 실제로 수행됐는지 확인할 수 없는 상태입니다. 미처리로 단정해 유료 호출·외부 쓰기를 반복하지 않습니다. 외부 시스템의 멱등성 지원과 조회 수단을 확인하기 전 정확히 한 번 실행을 보장한다고 표현하지 않습니다.

## 5. Task 2a 전용 DB 최소 설계

테이블·컬럼·NULL·타입·PK/FK·인덱스·CHECK·상태 전이·보관/정리의 기준 설계는 [06 Task 2a 전용 DB 최소 설계](docs/development-planning/06-task-2a-database-design.md)입니다. 전체 계획은 Task 3c의 시도/예산 분리와 V5 발송 gate를 포함해 12개 모델입니다. Task 2a의 출처·접수·상태 이력과 Task 2c의 지문 그룹 4개 업무 테이블·51개 컬럼은 Mac mini 개발/테스트 DB에 적용했습니다. V1 기준선을 보존하고 V2를 적용·validate했으며 Task 2c 당시 Entity/Repository는 각각 4개였고 V3의 내부 Entity 5개를 추가해 V4 고정 액션 Entity 1개를 더해 V5 gate Entity까지 현재 Entity 12개·기존 Spring Data Repository 4개와 EntityManager 기반 분석/승인 대기 영속 조정자를 사용합니다. V3는 분석 작업·시도·예산·분석·폴백 알림 의도 5개를 추가했고 V4는 고정 액션을 추가했습니다. V5 gate를 포함해 V6 결정 감사를 포함해 현재 12개/165컬럼입니다. [Task 4a](docs/development-planning/15-task-4a-approval.md)를 따릅니다. V3~V5 코드와 격리 테스트 적용을 기존 Mac mini 영구 DB의 적용 완료로 혼동하지 않습니다. [실제 적용·검증 기록](docs/development-planning/07-mac-mini-database.md)을 따릅니다.

| 도입 단계 | 테이블 | PK·역할 |
| --- | --- | --- |
| 2a | TM_TRIAGE_SOURCE | TRIAGE_SOURCE_SN: 사다리 운영 출처·키 해시·USE_YN/해제 제어 |
| 2a | CT_TRIAGE_EVENT | TRIAGE_EVENT_SN: 정제 사건·전송 ID/동일성 해시·7개 상태·보관 기한 |
| 2a | TH_TRIAGE_EVENT_STATE | TRIAGE_EVENT_STATE_SN: 이전/현재 상태·버전·주체·원인의 추가 전용 이력 |
| 2c | TB_TRIAGE_FINGERPRINT | TRIAGE_FINGERPRINT_SN: 대표 이벤트·정규화 지문·600초 만료·발생 총계 |
| 3c | CT_TRIAGE_ANALYSIS_JOB | TRIAGE_ANALYSIS_JOB_SN: 호출/예산 예약·선점·결과 불명확 복구 |
| 3c | CT_TRIAGE_ANALYSIS_ATTEMPT | TRIAGE_ANALYSIS_ATTEMPT_SN: 최초/보정 시도·기간별 예약·확인 사용량 |
| 3c | TB_TRIAGE_AI_BUDGET | TRIAGE_AI_BUDGET_SN: 전역 선점·UTC 일/월 금액/횟수 집계 |
| 3c | CT_TRIAGE_ANALYSIS | TRIAGE_ANALYSIS_SN: 이벤트당 불변 AI/폴백 결과·근거·원인 코드 |
| 4a/5c | CT_TRIAGE_ACTION | TRIAGE_ACTION_SN: 검증된 액션 스냅샷·실행 의도/결과 |
| 5a | TH_TRIAGE_ACTION_DECISION | TRIAGE_ACTION_DECISION_SN: 승인/반려·운영자·사유·키/본문 해시·멱등 응답 감사 |
| 3c/4a/4b | CT_TRIAGE_NOTIFICATION | TRIAGE_NOTIFICATION_SN: 논리 알림 의도·Slack 전달 시도/상태 |

2a 구현은 출처·접수·상태 이력의 최소 3개 테이블과 실제 MySQL 저장/조회 검증까지입니다. 요청한 7개 상태·카운트·AI/폴백·승인 감사를 수용하는 전체 11개 모델을 단계별로 설계하되, 이후 단계의 테이블을 선행 생성하지 않습니다. 현재 V6까지 12개/165컬럼이며 결정 감사의 실제 기준은 [Task 5a](docs/development-planning/17-task-5a-decisions.md)입니다. 실제 V3 검증 환경과 설정은 [Task 3c](docs/development-planning/14-task-3c-analysis.md)를 따릅니다. 2a만으로 중복/LLM/Slack/승인 구현 완료를 선언하지 않습니다.

TM_/CT_/TB_/TH_·UPPER_SNAKE_CASE·PK/FK _SN·상태 _CD·횟수 _CNT·내용 _CN·일시 _DT·Y/N _YN·FRST_REGIST_DT/LAST_UPDT_DT를 따릅니다. 결정 감사는 기존 액션의 결정 컬럼 초안에서 TH_로 분리해 실행 갱신과 함께 덮어쓰지 않습니다. JSON의 유효성이나 상태 값 CHECK만으로 권한·전이·행 간 의미를 보장하지 않고 Service의 상태/버전 조건과 원자적 이력 저장을 함께 사용합니다.

수신 ID의 유일키는 (TRIAGE_SOURCE_SN, SOURCE_EVENT_ID), 상태 이력은 (TRIAGE_EVENT_SN, EVENT_VERSION_CNT), 분석/작업은 이벤트당 1개, 결정은 액션당 1개, 알림은 이벤트/유형당 1개입니다. 대표/그룹/액션/결정의 범위 일치는 복합 유일키·FK와 서버 검증으로 보완합니다. 지문 그룹의 EXPIRES_DT(600초)와 RETAIN_UNTIL_DT(30일 보관 하한)를 구분하고 만료된 쿨다운 때문에 카운트/감사 FK를 지우지 않습니다.

## 6. REST API와 JSON 초안

이 절의 POST 접수·GET 단건/목록은 Task 2b에 구현했고 Task 2c에서 지문·600초 중복/횟수·RECEIVED → DUPLICATED 전이를 추가했습니다. 분석 결과 조회의 실제 DTO는 Task 3c 기록을 따릅니다. 고정 action/notification 조회는 [Task 4a](docs/development-planning/15-task-4a-approval.md)를 따릅니다. Slack 전송은 4b, 사람의 결정은 5a 기록을 따릅니다. 새 v2의 외부 실행·현재 결과 조회는 [Task 5b·5c](docs/development-planning/26-task-5bc-execution.md)의 기본 off 구현을 따릅니다. 아래 예시는 해당 기록의 실제 DTO와 구분합니다. 예시는 합성 데이터이며 실제 서비스·사용자·채널·비밀값이 아닙니다. 수신 헤더는 X-Aegis-Webhook-Key로 정했으며 값은 문서에 기록하지 않습니다. 조회는 별도 단일 운영자 Bearer 인증을 사용하며 향후 승인도 수집 키를 재사용하지 않습니다. 서명 인증은 MVP 범위에 넣지 않습니다.

| API | 동작과 응답 초안 |
| --- | --- |
| POST /api/v1/triage/events | 웹훅 정규화 이벤트 접수. 신규 202, 동일 전송 재요청 또는 지문 중복 접수 200, 식별자/본문 충돌 409 |
| GET /api/v1/triage/events/{eventId} | 권한 범위 안에서 이벤트·분석·승인·알림·실행 상태 조회, 200 |
| GET /api/v1/triage/events?status=PENDING_APPROVAL&size=20 | 권한·상태 조건을 함께 적용한 목록, 200. size 기본 20/최대 100·ID 내림차순·beforeEventId 커서. 4a 승인 대기 인계는 별도 설정으로 활성화하며 기본 비활성 |
| POST /api/v1/triage/events/{eventId}/approvals | 현재 액션의 승인·실행 의도 저장. 최초 접수 202, 같은 중복 방지 키의 재요청 200 |
| POST /api/v1/triage/events/{eventId}/rejections | 반려 결정 저장, 200. 사유 필수 |

POST 접수의 Location은 /api/v1/triage/events/{eventId}를 가리킵니다. 202는 영속 접수 또는 실행 의도 접수이며 분석·Slack 전달·액션 성공을 보장하지 않습니다. Task 2b는 웹훅의 비활성/출처 불일치까지 401로 통일하며 조회 인증 실패도 401입니다. 인증된 조회에서 범위 밖·미존재·보관 만료 객체는 404입니다. 향후 승인 대상 권한은 별도 검증합니다.

### 6.1 이벤트 접수

대표 Request, POST /api/v1/triage/events, Content-Type: application/json:

외부 모니터링 시스템 또는 내부 서비스의 오류 수집기가 보내는 정규화 요청 형태의 합성 예시입니다. 특정 제공자의 원본 웹훅 형식을 그대로 지원하거나 이 API를 구현했다는 뜻이 아닙니다. 제공자별 어댑터는 아래 계약으로 변환하며, Webhook API Key는 본문 밖 X-Aegis-Webhook-Key 헤더로 전달합니다. 실수집 허용 범위는 사다리 운영이며 아래 등록값은 설계용 논리값입니다.

```json
{
  "source": "SADARI_SERVER",
  "sourceEventId": "sample-source-event-001",
  "eventType": "UNHANDLED_EXCEPTION",
  "httpStatus": 500,
  "service": "sadari-api",
  "environment": "prod",
  "occurredAt": "2026-12-05T00:00:00Z",
  "exception": {
    "type": "java.lang.IllegalStateException",
    "message": "Sample dependency unavailable; contact=***",
    "stackTrace": [
      "at example.orders.OrderService.loadOrder(OrderService.java:42)",
      "at example.orders.OrderController.getOrder(OrderController.java:24)"
    ]
  },
  "requestContext": {
    "requestId": "sample-origin-request-001",
    "traceId": "11111111111111111111111111111111",
    "method": "GET",
    "route": "/api/v1/sample-orders/{orderId}"
  },
  "precedingLogs": [
    {
      "timestamp": "2026-12-04T23:59:59.900Z",
      "level": "WARN",
      "message": "Sample dependency response delayed; email=***; apiKey=***"
    }
  ]
}
```

#### 필수·선택 필드

아래 필수 여부는 수신 API 정규화 계약입니다. 크기/필드 상한과 절단/거절 구분은 POLICY의 MVP 설계값을 적용하고 실행 가능한 입력 검증과 응답은 Task 2b에 구현했습니다. 미허용 필드를 임의 저장하거나 상태/권한 필드로 바인딩하지 않습니다.

| 필드 | 필수 여부 | 의미와 검증 기준 |
| --- | --- | --- |
| source | 필수 | 등록된 수집 출처 코드. 인증된 출처와 일치해야 하며 문자열만으로 출처 권한을 증명하지 않음 |
| sourceEventId | 선택, 서버 정규화 뒤 필수 | 외부/요청 이벤트 ID 또는 안정적인 멱등 키를 재사용. 없으면 서버 UUID를 한 번 생성해 반환. 자동 재전송의 한계는 아래 식별 계약 참조 |
| service | 필수 | 등록된 서비스명. 서버의 프로젝트 매핑·접근 범위와 대조 |
| environment | 필수 | MVP 실수집은 prod만 허용. Spring local/db와 별개이며 프로필 선택 권한이 아님 |
| eventType | 필수 | UNHANDLED_EXCEPTION / HTTP_5XX. 같은 예외와 5xx는 하나의 발생으로 전송하며 4xx·단순 WARN·정상 분기는 제외 |
| httpStatus | HTTP_5XX이면 필수 | 정수 500~599. UNHANDLED_EXCEPTION은 HTTP가 없으면 생략, 4xx를 지정한 입력은 수집 제외 |
| occurredAt | 필수 | 오프셋을 포함한 ISO 8601 일시. 예시는 UTC Z, 서버는 UTC로 정규화. 쿨다운은 서버 접수 시각 기준 |
| exception | UNHANDLED_EXCEPTION이면 필수 | 지정 필드만 허용. 예외 없는 HTTP_5XX는 객체를 생략하고 requestContext.method/route와 httpStatus를 제공 |
| exception.type | exception이 있으면 필수 | 비어 있지 않은 실제 예외 클래스명. HTTP 오류를 위해 가짜 클래스를 만들지 않음 |
| exception.message | 선택 | 예외 메시지. 없으면 생략하고 실제로 없는 설명을 만들지 않음. 포함 시 문자열 길이 제한·마스킹 |
| exception.stackTrace | UNHANDLED_EXCEPTION이면 필수 | 비어 있지 않은 문자열 배열. 호출 위치를 식별할 상위 프레임부터 순서대로 전달. 현재 수신 상한은 Task 2b, 핵심 근거 보존·LLM용 선택은 아래 Task 3a 설계 메모를 따름 |
| requestContext | 예외 없는 HTTP_5XX이면 필수, 그 외 선택 | 원래 오류 요청의 제한된 진단 문맥. 5xx 위치 지문에 필요한 메서드/라우트를 제공 |
| requestContext.requestId, requestContext.traceId | 선택 | 비밀/PII 없는 상관 식별 문자열. 형식·길이 검증. 권한이나 서버의 접수 requestId를 결정하지 않음 |
| requestContext.method, requestContext.route | 예외 없는 HTTP_5XX이면 필수, 그 외 선택 | 허용 HTTP 메서드·라우트 템플릿. 실제 사용자 식별 경로·쿼리 문자열·전체 URL은 수집하지 않음 |
| precedingLogs | 선택 | 이벤트 직전의 제한된 로그 배열. 원소는 timestamp·level·message를 요구하며 일시·허용 레벨·길이/개수/시간 범위 검사. 전체 로그 덤프 금지 |

예시의 두 스택 프레임과 한 WARN 로그는 설명용입니다. WARN 자체를 수집 이벤트로 받는다는 뜻은 아니며 수집 대상 오류의 직전 문맥으로만 포함합니다. 상한은 본문 256 KiB·정제 저장 JSON 64 KiB·스택 상위 50줄/줄당 512자·직전 60초 로그 상위 20개/메시지당 1024자입니다. 식별자/코드·예외 클래스는 초과 400, 본문 초과 413, 진단 메시지만 마스킹 후 절단하고 TRUNCATED_YN=Y로 기록합니다. 식별자도 개인정보 없이 생성하고, traceId가 유효한 형식이어도 인증·소유권·외부 추적 헤더 신뢰의 근거로 쓰지 않습니다. 선택 필드는 없으면 생략하고 임의 빈 값으로 채우지 않으며, 제공했다면 타입/길이를 검증합니다. requestContext·precedingLogs·선택 metadata의 허용된 정제 내용은 기존 SANITIZED_PAYLOAD_CN에 저장하며 테이블/컬럼을 추가하지 않았습니다.

#### Task 2b 확정 계약 보완

- 인증: 웹훅 키의 누락/형식 오류/미등록/비활성/해제/출처·서비스·환경 불일치를 401로 통일합니다. GET은 수집 키와 다른 단일 운영자 Bearer 해시 검증을 사용합니다. 실제 네트워크 노출·사다리 수집기 연결은 미검증입니다.
- 선택 metadata 객체를 허용합니다. 중첩 객체·배열을 재귀 마스킹하고 깊이 10·전체 256노드·키 64 ASCII자 위반은 400입니다. 마스킹 후 객체 32키·배열 20항목·문자열 1024 코드 포인트로 제한하고 정제 metadata 8 KiB 초과는 전체 제외/TRUNCATED_YN=Y입니다. 전체 headers/cookies/환경 변수/요청 본문 덤프는 허용하지 않습니다.
- 식별 코드는 등록된 영숫자·점·밑줄·하이픈이며 발생/요청/멱등 ID는 영숫자로 시작하고 콜론도 허용하는 128 ASCII자 이내 값입니다. 민감정보를 식별자로 쓰지 않습니다. route는 서버에 등록된 상대 라우트 템플릿만 받습니다.
- 진단 문자열의 “자”는 Unicode 코드 포인트입니다. 타입/형식/식별 길이는 거절하고 마스킹한 진단 문자열만 절단합니다. 시간 범위 밖 직전 로그도 제외/잘림으로 표시합니다. 정제 JSON 바이트 예산은 MySQL의 구분 공백까지 보수적으로 고려합니다.
- 단건 GET은 마스킹된 payload·식별자/상태/버전/시각/truncated를 반환합니다. Task 2c 연결 이벤트의 occurrenceCount는 현재 그룹 총계, duplicateOfEventId는 중복일 때 대표 ID입니다. 기존 그룹 없는 V1 행은 두 값이 NULL일 수 있습니다. 분석 전 analysis는 NULL이고 Task 3c 완료 뒤에는 정제 결과를 제공합니다. 저장된 고정 제안이 있으면 action을 반환하고 없으면 NULL입니다. notification은 저장된 정상 승인 대기/폴백의 논리 PENDING 의도를 반환하며 없으면 NULL입니다. 현재 차단 사유·훼손된 고정본의 비노출과 정확한 필드는 [Task 4a](docs/development-planning/15-task-4a-approval.md)를 따르며 실제 Slack 전송과 구분합니다.
- 목록은 ID 내림차순, size 기본 20/최대 100, beforeEventId 양수 커서이며 items·nextCursor·hasNext를 반환합니다. 마지막 페이지의 nextCursor는 NULL입니다. 미허용/중복 쿼리 파라미터는 400입니다.
- 실행 환경 변수·버전 있는 HMAC 재전송/회전·본문 스트리밍 상한·안전한 ProblemDetail·실제 검증 근거는 [Task 2b 구현 기록](docs/development-planning/09-task-2b-intake.md)을 따릅니다. Task 2c의 지문/600초 집계는 [2c 기록](docs/development-planning/10-task-2c-fingerprint.md)을 따릅니다. Task 3c의 분석 연결은 별도 기록을 따르며 Task 4a 저장 인계는 [4a 기록](docs/development-planning/15-task-4a-approval.md)을 따르며 Slack 전송·승인/실행은 연결하지 않았습니다.

#### 민감정보 마스킹 대상 예시

본문 예시의 ***는 이미 마스킹한 표시입니다. 생산자도 전송 전에 비밀/PII를 제거하고, 서버는 이를 신뢰하지 않고 저장·LLM/Slack 전송·로깅 전에 다시 마스킹합니다. 실제 원문은 예시나 오류 응답에 넣지 않습니다.

| 대상 | 섞여 들어올 수 있는 위치 | 정제 결과의 형태 |
| --- | --- | --- |
| 비밀번호·API 키·Secret | exception.message, precedingLogs[].message | password=***, apiKey=***, secret=*** |
| JWT·Authorization·세션 쿠키 | 진단 메시지에 잘못 포함된 인증 문자열 | Authorization: ***, JWT=***, Cookie: *** |
| 이메일·전화번호·주민번호 | 메시지·로그·프레임에 삽입된 값 | email=***, phone=***, residentId=*** |
| 접속 문자열의 자격 증명·민감한 요청 경로 | 예외 메시지·직전 로그 | 비밀 부분은 ***, 요청 위치는 식별자/쿼리를 제외한 라우트 템플릿 |

requestContext에 원본 headers·cookies·요청 본문 전체·환경 변수·사용자 객체를 추가하지 않습니다. 웹훅 자체를 인증하는 실제 HTTP 자격 증명은 본문 예시의 마스킹 문자열과 구분해 인증 경계의 일시 메모리에서만 사용합니다. 마스킹/안전성 검증 실패 처리는 POLICY를 따릅니다.

source·service·environment는 등록된 인증 출처의 허용 범위와 일치해야 합니다. 요청에는 ownerId·승인자·처리 상태·액션 실행 명령을 받지 않습니다. 발생 ID는 sourceEventId → 한 요청에서 한 오류만 식별하는 requestContext.requestId → 안정적인 Idempotency-Key → 서버 UUID 순으로 정규화합니다. 서버 UUID는 응답의 sourceEventId로 반환합니다. 최초 응답 유실과 안정 ID/키 부재가 겹치면 동일 전송의 완전한 식별은 불가능하므로 자동 재전송하지 않습니다. 사다리 운영 수집기는 첫 전송 전에 안정적인 발생 ID를 준비합니다. 같은 오류의 새 발생과 같은 발생의 전송 재시도를 구분하며, 재시도마다 임의 ID를 새로 발급해 중복 억제를 우회하지 않습니다.

신규 접수 Response, HTTP 202:

```json
{
  "eventId": 101,
  "sourceEventId": "sample-source-event-001",
  "eventIdOrigin": "SOURCE",
  "status": "RECEIVED",
  "version": 0,
  "duplicateOfEventId": null,
  "replayed": false,
  "occurrenceCount": 1,
  "receivedAt": "2026-12-05T00:00:01Z"
}
```

다른 sourceEventId로 같은 지문을 접수한 Response, HTTP 200:

```json
{
  "eventId": 102,
  "sourceEventId": "sample-source-event-002",
  "eventIdOrigin": "SOURCE",
  "status": "DUPLICATED",
  "version": 1,
  "duplicateOfEventId": 101,
  "replayed": false,
  "occurrenceCount": 2,
  "receivedAt": "2026-12-05T00:00:02Z"
}
```

동일 sourceEventId·동일 본문의 재전송은 기존 eventId와 저장된 현재 상태·버전을 반환하고 replayed만 true로 표시합니다. 기존 이벤트가 PENDING_APPROVAL·APPROVED·REJECTED·FALLBACK_COMPLETED여도 RECEIVED나 DUPLICATED로 되돌리지 않고 추가 LLM·알림·액션을 만들지 않습니다.

Task 2c의 활성 구간은 서버 UTC T0 기준 [T0,T0+600초)이며 599.999999초는 중복, 정확히 600초부터 새 대표입니다. 만료는 연장하지 않습니다. 그룹 연결/횟수는 @Version으로 증가하고 대표 이벤트 version 0·중복 이벤트 version 1 및 이력과 맞춥니다. 연결 이벤트/이력의 유효 보관 기한과 조회 DTO retainUntil은 그룹의 마지막 새 발생+30일 하한을 따릅니다. 재전송/조회는 기한을 늘리지 않으며 600초 만료로 데이터를 삭제하지 않습니다. 기존 그룹 없는 행은 소급 집계하지 않습니다.

### 6.2 LLM 구조화 출력

아래 JSON은 v1 LLM 출력 검증 계약의 합성 예시입니다. 실제 모델 연결은 Task 3c 범위이며 서버가 설정한 제공자·모델로 생성합니다. 모델에 DB 상태·승인자·Slack 대상 결정권을 주지 않습니다.

```json
{
  "schemaVersion": "1",
  "summary": "샘플 의존성 호출에서 예외가 발생했습니다.",
  "severity": "HIGH",
  "rootCause": "의존성 응답과 호출 경로의 추가 확인이 필요합니다.",
  "evidence": [
    {
      "stackFrameIndexes": [0],
      "guideId": "sample-guide-01",
      "guideRevision": "r1",
      "sectionId": "dependency-errors"
    }
  ],
  "recommendations": [
    "승인된 가이드에 따라 의존성 상태와 요청 시간 제한을 확인합니다."
  ],
  "confidence": 0.62,
  "suggestedAction": {
    "type": "CREATE_ISSUE",
    "targetRef": "sample-tracker-project",
    "parameters": {
      "title": "샘플 의존성 오류 검토",
      "description": "근거를 확인한 뒤 수동 검토합니다."
    }
  }
}
```

필수 필드는 schemaVersion·summary·severity·rootCause·evidence·suggestedAction·confidence이며 정확한 타입·허용값·길이·배열/응답 크기 상한을 버전 있는 JSON 스키마로 검증합니다. v1은 severity=LOW/MEDIUM/HIGH/CRITICAL, confidence=0~1의 유한한 JSON 숫자입니다. confidence는 모델의 추정값이며 자동 승인 근거로 사용하지 않습니다. suggestedAction이 안전하게 정해지지 않으면 값을 꾸며내지 않고 수동 검토 폴백으로 처리합니다. recommendations는 길이·개수가 제한된 선택 필드입니다. Task 3b의 확정 계약과 구현/검증 상태는 [출력 검증 기록](docs/development-planning/13-task-3b-output.md), 정책은 [POLICY.md](POLICY.md)를 따릅니다.

Task 3b의 논리 액션은 CREATE_ISSUE 한 종류로 한정하며 parameters는 title·description만 허용합니다. targetRef는 호출자가 서버에서 구성한 허용 목록과 대조하고 빈 목록은 전체 거부합니다. 이는 특정 이슈 제공자·실제 운영 대상·API의 채택이 아닙니다. 실제 제공자·자격 증명·실행 어댑터는 Task 5b에서 선택·연결하며, 제공자 연동이 없다는 이유로 입력을 무검증 통과시키지 않습니다.

targetRef는 영구 불변인 제공자/provider와 목적지/destinationId의 결속 식별자로 사용합니다. 기존 ref의 재매핑·폐기 식별자 재사용은 금지하고 목적지가 바뀌면 후속 계약의 새 제안에 새 ref와 새 명시적 승인이 필요합니다. registryRevision 변경도 같은 ref를 다른 목적지로 바꾸는 수단이 될 수 없습니다. 후속 Task 5b 도입 시 서버가 정규 binding(provider, destinationId, registryRevision)을 추가해 새 버전의 액션 스냅샷·해시·결정에 결속하고 실행 직전에 다시 검증해야 합니다. 현재 v1 LLM/API/해시 규약에 provider 필드를 추가한 것은 아닙니다. 현재 v1 액션/WAITING에는 이 binding을 소급 추가하지 않으며 자동 실행하지 않습니다. 이미 APPROVED인 사건을 되돌리지 않고, 새 제안·승인 계약을 후속 단계에 마련하기 전에는 기존 WAITING의 외부 실행을 차단합니다. 이 기준을 구현한 새 v2 결속·등록 마스터·승인 실행 의도/복구는 [Task 5b·5c](docs/development-planning/26-task-5bc-execution.md)를 따릅니다. 기존 v1은 그대로 보존하며 운영에는 자동 적용하지 않습니다.


v1 evidence는 stackFrameIndexes 외에 causeIndexes와 httpLocation을 선택 참조로 허용합니다. 프레임·원인은 3a의 실제 전달 배열 인덱스, 가이드는 전달한 guideId·revision·sectionId 조합, HTTP 위치는 전달한 method·route와 정확히 대조합니다. 근거 객체마다 참조 종류 하나 이상이 필요하며 미전달 근거·임의 필드·액션·대상은 거절합니다. 이는 프레임 없는 원인 메시지와 예외 없는 HTTP 오류를 3a 계약 안에서 검증하는 구체화이며 LLM 호출·상태 전이를 추가하는 API 변경은 아닙니다.

### 6.3 승인 대기 이벤트 조회

Response, HTTP 200:

```json
{
  "eventId": 101,
  "status": "PENDING_APPROVAL",
  "version": 2,
  "duplicateOfEventId": null,
  "occurrenceCount": 7,
  "analysis": {
    "analysisId": 201,
    "analysisVersion": 1,
    "schemaVersion": "1",
    "summary": "샘플 의존성 호출에서 예외가 발생했습니다.",
    "severity": "HIGH",
    "rootCause": "의존성 응답과 호출 경로의 추가 확인이 필요합니다.",
    "confidence": 0.62,
    "fallbackReasonCode": null,
    "evidence": [
      {
        "stackFrameIndexes": [0],
        "guideId": "sample-guide-01",
        "guideRevision": "r1",
        "sectionId": "dependency-errors"
      }
    ]
  },
  "action": {
    "actionId": 301,
    "type": "CREATE_ISSUE",
    "targetRef": "sample-tracker-project",
    "parameters": {
      "title": "샘플 의존성 오류 검토",
      "description": "근거를 확인한 뒤 수동 검토합니다."
    },
    "executionStatus": "NOT_REQUESTED"
  },
  "notification": {
    "status": "PENDING"
  }
}
```

occurrenceCount는 연결된 Fingerprint 그룹의 대표 포함 총 발생 횟수이며, 조회 시점에 서버가 계산/조회하는 값입니다. 입력으로 받지 않고 별도 이벤트 카운터를 중복 생성하지 않습니다. Slack 예시의 발생 횟수도 이 의미를 사용하며 전송 시점과 조회 시점의 값은 다를 수 있습니다.

action은 서버가 검증·고정한 스냅샷을 조회하는 DTO입니다. 원시 Entity, API 키, 전체 로그·프롬프트를 포함하지 않습니다. 상태별로 analysis·action·notification이 아직 없으면 null로 표현합니다.

폴백 결과는 status가 FALLBACK_COMPLETED이고 analysis.fallbackReasonCode에 TIMEOUT·PARSE_INVALID·FORMAT_INVALID·LLM_RESULT_UNKNOWN 등 실제 판정 코드의 분류된 원인이 있으며 action은 null입니다. 폴백 DTO는 정상 생성 결과와 구분하고 rootCause·confidence처럼 근거 없는 생성 필드는 생성하지 않습니다. LLM 스키마의 필수값을 채우기 위해 분석을 지어내지 않습니다. 중복 결과에서는 대표 이벤트를 권한 검사 후 별도로 조회합니다. Task 3c 조회 DTO의 정확한 구조는 [구현 기록](docs/development-planning/14-task-3c-analysis.md)을 따르며 위 예시는 후속 결정/실행 필드를 포함한 초안이며 현재 4a의 action/notification 조회 형식은 [4a 기록](docs/development-planning/15-task-4a-approval.md)을 따릅니다.

### 6.4 승인과 반려

현재 구현의 역할 기본 비활성·정확 출처 범위·8KiB/사유 1024코드포인트·원본문 HMAC/키회전·만료 replay 409 및 실제 응답 필드는 [Task 5a 기록](docs/development-planning/17-task-5a-decisions.md)을 따릅니다. 아래 승인 WAITING은 외부 실행 완료가 아닙니다. 새 v2의 실행 결과는 action.execution으로 조회하며 기본 비활성인 [Task 5b·5c](docs/development-planning/26-task-5bc-execution.md)를 따릅니다.

승인 Request, 헤더 Idempotency-Key: sample-approval-001:

```json
{
  "expectedVersion": 2,
  "analysisVersion": 1,
  "actionId": 301,
  "reason": "근거와 실행 대상을 확인했습니다."
}
```

승인자 식별·권한은 인증 문맥에서 결정합니다. expectedVersion은 이벤트 버전입니다. 요청의 actionId와 analysisVersion은 대상 이벤트의 고정 스냅샷과 일치해야 하며 새 parameters·URL·명령을 받지 않습니다.

승인 Response, HTTP 202:

```json
{
  "eventId": 101,
  "status": "APPROVED",
  "version": 3,
  "analysisVersion": 1,
  "action": {
    "actionId": 301,
    "executionStatus": "WAITING"
  }
}
```

반려 Request, 별도 승인 대기 이벤트에 대한 헤더 Idempotency-Key: sample-rejection-001:

```json
{
  "expectedVersion": 2,
  "analysisVersion": 1,
  "actionId": 302,
  "reason": "현재 근거만으로는 후속 실행이 적절하지 않습니다."
}
```

반려 Response, HTTP 200:

```json
{
  "eventId": 103,
  "status": "REJECTED",
  "version": 3,
  "action": {
    "actionId": 302,
    "executionStatus": "NOT_REQUESTED"
  }
}
```

APPROVED/REJECTED에서 동일 키·동일 내용의 재요청은 HTTP 200으로 저장 결과만 반환합니다. 새 키의 재승인·재반려 또는 반대 결정은 409이며, DUPLICATED/FALLBACK_COMPLETED 등의 상태에 대한 결정도 409입니다. 인증·권한 검사는 재요청에도 적용합니다.

승인 커밋 뒤에만 WAITING 액션을 선점해 실행합니다. 동시 선점·재시작·늦은 완료 결과는 액션 버전과 실행 식별자로 검증합니다. 외부 쓰기 결과가 불명확하면 UNKNOWN으로 두고 결과 조회·수동 확인을 거치며 무조건 재호출하지 않습니다.

### 6.5 오류·예외·로그

오류는 HTTP 의미와 일치하는 상태로 응답합니다. 형식·필수 입력 오류는 400, 인증 실패 401, 권한 거절 403, 미존재 404, 상태·버전·키 충돌 409, 입력 크기 초과 413, 허용 요청량 초과 429, 영속 접수 불가 503 등의 초안입니다. 제공자 특유의 오류를 그대로 노출하지 않습니다.

Response, HTTP 409, Content-Type: application/problem+json:

```json
{
  "type": "urn:aegis-triage:problem:state-conflict",
  "title": "현재 상태에서 요청을 처리할 수 없습니다.",
  "status": 409,
  "detail": "최신 이벤트 상태와 버전을 조회한 뒤 다시 판단해 주세요.",
  "instance": "/api/v1/triage/events/101/approvals",
  "code": "TRIAGE_STATE_CONFLICT",
  "requestId": "sample-request-001"
}
```

ProblemDetail 기반 계약을 구현 때 검증하며, 전체 성공 응답을 다른 프로젝트의 ResultData로 감싸지 않습니다. detail 문구를 파싱해 분기하지 않습니다. Controller는 입력·응답, Service는 권한·정책·짧은 트랜잭션, Repository는 영속 접근, integrations는 공급업체 매핑을 담당합니다.

로그는 SLF4J 자리표시자를 사용하고 requestId·eventId·작업 단계·결과·소요 시간·분류된 오류만 필요한 범위에서 남깁니다. 정상 상태 전이는 INFO, 확인·재시도 필요는 WARN, 서버 장애는 ERROR, 반복 대기는 DEBUG를 기준으로 합니다. 필수 상태·승인·실행 기록 실패를 선택적 진단 로그 실패처럼 무시하지 않습니다. 비밀·사용자 원문·모델 추론 전문·내부 경로·외부 원시 응답을 로그와 오류에 노출하지 않습니다.

### 6.6 Slack 알림 메시지 포맷

정제 알림의 본문 예시입니다. 실제 Incoming Webhook·plain_text 렌더링·기본 비활성·V5 전송 작업과 검증은 [Task 4b](docs/development-planning/16-task-4b-slack.md)를 따릅니다. 아래 텍스트는 API/Block Kit 요청 자체가 아닙니다. 모델 원문을 그대로 보내지 않고 저장된 검증 결과와 서버 집계/식별자만 사용합니다.

#### 알림 시점과 공통 항목

| 이벤트 상태 | 초기 버전의 알림 기준 |
| --- | --- |
| ANALYZED | 분석 저장 완료인 중간 상태. 별도 Slack 알림은 보내지 않고 승인 대기 구성으로 인계 |
| PENDING_APPROVAL | 고정 액션·승인 대기·알림 의도 커밋 뒤 정상 분석 완료/승인 대기 알림 1개를 전송 |
| FALLBACK_COMPLETED | 규칙 요약·원인·알림 의도 커밋 뒤 수동 점검 알림 1개를 전송. 승인 액션 없음 |
| DUPLICATED 또는 동일 전송 재요청 | 추가 알림 없음. 기존 대표 연결·집계만 유지 |

정상 알림은 장애 요약·심각도/신뢰도·원인 가설·서비스/환경·발생 시각·발생 횟수·폴백 여부·이벤트/분석/액션 식별자·버전·인증이 필요한 조회 경로를 포함합니다. 폴백은 근거 없는 심각도·신뢰도·원인 추정을 채우지 않고 미평가/미확정으로 표시하며, 원인 코드와 규칙 기반 수동 점검 안내를 전달합니다.

#### 정상 분석 완료·승인 대기 예시

```text
[aegis-triage] 분석 결과 알림
알림 준비 시점 상태: PENDING_APPROVAL | 폴백: 아니오
서비스 / 환경: sadari-api / prod
발생 시각: 2026-12-05T00:00:00Z
장애 요약: 샘플 의존성 호출에서 예외가 발생했습니다.
심각도: HIGH | 신뢰도: 0.62 (모델 추정값, 자동 승인 근거 아님)
원인 추정: 의존성 응답과 호출 경로의 추가 확인이 필요합니다.
발생 횟수: 총 7회 (대표 1회 + 중복 6회, 전송 준비 시점의 집계)
이벤트: 101 | 이벤트 버전: 2
분석: 201 / 버전 1 | 승인 대상 액션: 301
후속 액션 제안: 등록 대상 sample-tracker-project에 검토 이슈 생성
조회: GET /api/v1/triage/events/101 (사용자 인증·대상 권한 필요)
알림 준비 시점 대상 허용: 예 (승인 권한·상태는 별도 확인)
처리 안내: 최신 상태와 고정 액션을 확인한 후 별도 승인/반려 API 호출
```

조회는 정보 확인용입니다. 승인 시 POST /api/v1/triage/events/101/approvals, 반려 시 /api/v1/triage/events/101/rejections를 명시적으로 호출하고 현재 인증·권한·expectedVersion·analysisVersion·actionId·Idempotency-Key 계약을 적용합니다. Slack 메시지 열람/링크 클릭을 승인으로 간주하거나 GET 요청으로 상태를 바꾸지 않습니다. 초기 버전에는 Slack의 직접 승인 버튼·인터랙션 처리기를 추가하지 않습니다.

#### 폴백 완료 예시

```text
[aegis-triage] 폴백 완료 / 수동 점검 필요
알림 준비 시점 상태: FALLBACK_COMPLETED | 폴백: 예 (규칙 기반)
서비스 / 환경: sadari-api / prod
발생 시각: 2026-12-05T00:00:00Z
장애 요약: 샘플 의존성 호출 예외가 접수되었으나 AI 분석을 완료하지 못했습니다.
심각도 / 신뢰도: 미평가 / 없음
원인 추정: 미확정 (LLM 응답 시간 초과)
폴백 사유: LLM_TIMEOUT
발생 횟수: 총 3회 (대표 1회 + 중복 2회, 전송 준비 시점의 집계)
이벤트: 104 | 분석/폴백 결과: 204 / 버전 1
승인 대상 액션: 없음 | 자동 후속 실행: 없음
확인한 근거: 정제된 예외 클래스·발생 위치
수동 점검 안내: 등록된 가이드에 따라 의존성 상태와 시간 제한을 확인해 주세요.
조회: GET /api/v1/triage/events/104 (사용자 인증·대상 권한 필요)
```

폴백에 승인 링크/버튼·실행 가능한 액션을 표시하지 않습니다. confidence=0이나 임의 severity를 넣어 정상 분석으로 보이게 하지 않습니다. 발생 횟수는 TB_TRIAGE_FINGERPRINT의 대표 포함 총계이며 전송 준비 시점의 스냅샷입니다. 이후 중복 발생만으로 새 Slack 알림이나 수정 알림을 만들지 않고 최신 횟수는 인증된 조회로 확인합니다.

#### 표시 보안과 실패 격리

- 원문 스택트레이스·직전 로그·프롬프트·토큰·PII·승인 자격 증명을 알림에 넣지 않습니다. 요약/원인/표시 문자열도 발송 전에 다시 마스킹하고 길이를 제한합니다. 외부 문자열이 임의 멘션·전체 채널 호출·임의 링크로 활성화되지 않게 처리합니다.
- 조회 경로는 서버가 등록한 운영 주소와 이벤트 ID로 구성합니다. 예시의 GET은 API 경로이며 웹 UI나 공개 조회 화면이 구현됐다는 뜻이 아닙니다. URL에 토큰을 싣지 않고, 알림의 식별자/버전만으로 실행 권한을 만들지 않습니다.
- 알림 지연 중 이미 APPROVED/REJECTED가 됐을 수 있으므로 표시된 스냅샷만 믿고 실행하지 않습니다. 조회/결정 API가 최신 상태·권한·버전을 확인하고, 메시지 전달이 기존 결정을 되돌리지 않습니다.
- DB에 알림 의도를 저장하는 것은 정상/폴백 상태 전이의 필수 부분입니다. 그 저장이 실패하면 해당 전이를 롤백하지만, 커밋 뒤 실제 Slack 발송 실패는 별도 FAILED/UNKNOWN으로 처리합니다. 이미 성공한 웹훅 접수·분석/승인 저장·현재 이벤트 상태는 유지합니다.
- 제한된 알림 재시도·결과 확인만 수행하고 LLM 호출·승인·외부 업무 액션을 반복하지 않습니다. FALLBACK_COMPLETED도 Slack 도착 완료를 뜻하지 않습니다. 구체적인 한도와 실제 검증은 POLICY 및 [Task 4b](docs/development-planning/16-task-4b-slack.md)를 따릅니다.

## 7. 단계별 구현 태스크와 완료 기준

Task 1은 애플리케이션 기준선입니다. Task 2a의 DB·Flyway·JPA 저장 검증은 완료했고 Task 2b의 HTTP 경계도 구현했습니다. Task 2c의 지문/V2/600초 집계와 Task 3a의 순수 컨텍스트 계약·접수/DB 핵심 근거 보존도 검증했습니다. Task 3b의 출력·보정/폴백 순수 계약은 [구현 기록](docs/development-planning/13-task-3b-output.md)을 따릅니다. 실제 분석 연결인 Task 3c의 변경·검증은 [구현 기록](docs/development-planning/14-task-3c-analysis.md)을 따르며 Task 4a의 고정 제안/승인 대기 인계는 [구현 기록](docs/development-planning/15-task-4a-approval.md)을 따르며 Slack 전달의 구현/검증은 [Task 4b](docs/development-planning/16-task-4b-slack.md)를 따르며 사람의 결정은 [Task 5a](docs/development-planning/17-task-5a-decisions.md)를 따르며 새 v2 외부 실행은 [Task 5b·5c](docs/development-planning/26-task-5bc-execution.md)의 제품 기본 off 구현/검증 범위를 따릅니다. 별도 운영 issues 적용은 [27 기록](docs/development-planning/27-operational-github.md), 현재 V8은 [30 기록](docs/development-planning/30-retention-cleanup.md)을 따릅니다. 이후에도 각 행의 하위 Task를 별도 변경·검증 단위로 진행합니다. 하위 Task가 통과해야 다음 의존 단계로 넘어갑니다. 각 단계는 선행 데이터와 대역으로 검증할 수 있다는 뜻이며, DB·분석·승인 사이의 업무 의존성이 없다는 뜻은 아닙니다.

### Task 1 — apps/server 골격과 DB 없는 시작 테스트

범위: 서버 위치·패키지·기본 실행 설정과 기존 시작 테스트 1개 확인뿐입니다. DB 연결·Entity·Repository·웹훅·LLM·Slack·승인·배포를 포함하지 않습니다.

완료 기준(Acceptance Criteria):

- apps/server·io.aegistriage·Java 21·Spring Boot 4.1.1·Gradle Wrapper 9.8.1이 실제 설정과 일치합니다.
- 기본 local의 DataSource 제외·127.0.0.1:8080, 별도 db의 AEGIS_DB_* 필수값과 프로필 동시 활성화 금지 기준을 확인합니다. OSIV=false·ddl-auto=validate·JDBC UTC는 설정 기준이며 실제 DB 매핑 검증 완료를 뜻하지 않습니다.
- 기존 contextLoadsWithoutDatabase 테스트 1개가 DB·외부 서비스 없이 시작을 검증하는 자산입니다. 검증 작업 시 루트에서 .\gradlew.bat :apps:server:test를 사용하고 새 업무 테스트를 요구하지 않습니다. Task 2a 구현 뒤에도 이 테스트를 재실행해 통과했습니다.
- Task 1 자체의 골격·DB 없는 시작 테스트 범위를 유지하고, 별도 완료한 Task 2a의 Entity/Repository·MySQL 검증을 Task 1의 성과로 소급하지 않습니다. 이후 단계 완료를 Task 1에 포함하지 않습니다.

### Task 2 — 접수 정합성

핵심 축: 인증된 이벤트를 정제해 한 번 접수하고 중복 분석 후보를 배제합니다. 분석·Slack·외부 액션 실행기는 아직 연결하지 않습니다.

| 하위 Task | 한 가지 검증 대상·의존성 | 완료 기준(Acceptance Criteria) |
| --- | --- | --- |
| 2a 전용 DB 최소 저장 | Task 1 → 수신/상태 이력의 영속성 | [DB 최소 설계](docs/development-planning/06-task-2a-database-design.md)에 따라 MySQL 8.x 전용 개발/테스트 DB·계정·마이그레이션 도구/패치를 정합니다. 해당 Entity/제약만 도입하고 대문자 명명·_SN PK/FK·ddl-auto validate·utf8mb4·UTC DATETIME(6) 왕복·실제 커밋/롤백을 검증합니다. 그 뒤에만 DB 연결 검증 완료로 기록합니다. |
| 2b 인증·정제 접수 API | 2a → HTTP 수신 경계 | 6.1의 필수/선택 계약·마스킹과 확정된 헤더 키·본문 동일성/ID·입력 상한·단일 운영자/내부 조회 인증을 구현 직전 구체화합니다. 정상 POST/권한 있는 GET, API Key·비활성/해제·출처 불일치 모두 401·입력/크기 초과·원문 없는 오류·저장 전 마스킹·DB 실패 503을 HTTP/DB 테스트로 확인합니다. 동일 전송의 결과 재사용과 다른 본문 409, 수신 커밋 전 인계 금지를 검증합니다. |
| 2c Fingerprint·집계 | 2b → 중복 판정 | 정규화·버전·범위·확정 TTL 600초와 출처 행 DB 직렬화를 적용하고 필요한 그룹 스키마만 추가합니다. 제어한 Clock·동시 요청·재시작으로 대표 1개, 원자적 횟수, TTL 직전/만료와 전송 재요청의 횟수 불변을 검증합니다. 대표가 승인/반려된 경우도 중복은 상태를 변경하지 않고 분석 후보에서 제외합니다. |

Task 2a·2b·2c의 완료 기록은 [08](docs/development-planning/08-task-2a-persistence.md)·[09](docs/development-planning/09-task-2b-intake.md)·[10](docs/development-planning/10-task-2c-fingerprint.md)을 따릅니다. Task 2 완료는 2a~2c 통과입니다. LLM이 아직 없다는 사실만으로 중복 LLM 미호출을 검증했다고 하지 않습니다. 분석 연결 후 실제 호출 수 0 검증은 3c에서 추가합니다. 필요한 조회 인증은 2b에서 적용하고, 승인 권한 확장은 5a에서 다룹니다.

### Task 3 — 분석 결과 확정

핵심 축: 제한된 입력으로 검증 가능한 분석 또는 안전한 폴백 하나를 확정합니다. 정상 결과는 ANALYZED, 실패는 FALLBACK_COMPLETED까지이며 Slack 전송과 승인 대기 구성은 아직 실행하지 않습니다.

Task 3c 착수 기준으로 제공자는 OpenAI, 기본 모델은 `gpt-6-luna`, API는 Responses로 정합니다. 월 비용 상한의 기본값 USD 10은 사용자 확정값입니다. 일 USD 1·일 생성 100회·전역 동시 생성 1개는 이번 구현의 제한적인 기본값이며 설정으로 관리합니다. 정확한 입력 계산·기간별 영속 예약·기본 비활성·프로토콜/단가와 실제 검증 상태는 [Task 3c 기록](docs/development-planning/14-task-3c-analysis.md)을 따릅니다. 가이드는 실제 등록한 항목만 사용하며 초기 빈 카탈로그를 임의의 사다리 운영 문서로 채우지 않습니다.

| 하위 Task | 한 가지 검증 대상·의존성 | 완료 기준(Acceptance Criteria) |
| --- | --- | --- |
| 3a 컨텍스트 선택 | 2b 마스킹·2c의 절단 전 지문 기준 → 순수 정제/보존 계약 | N·직전 로그 범위·가이드 접근·바이트/토큰 상한과 아래 설계 메모의 핵심 근거 보존·부족 시 폴백 판정을 정합니다. 50줄 아래 애플리케이션 프레임/Caused by·장문 메시지·기존 잘림 이벤트·PII·예산 부족·근거 인덱스·악성 지시/임의 URL 차단을 합성 데이터로 검증합니다. 3a는 순수 선택/직렬화/판정 계약을 DB·실제 모델 없이 검증하고, 영속 접수 연결과 재시작 왕복은 3c 진입 전 확인합니다. |
| 3b 출력·폴백 규칙 | 3a → 순수 결과 검증. [구현/검증 기록](docs/development-planning/13-task-3b-output.md) | v1 로컬 JSON 스키마·CREATE_ISSUE 논리 액션/대상 목록·불변 정상/별도 폴백 DTO를 구현했습니다. 길이/타입·추가/중복 키·실제 전달 근거·권한 위반 우선, 정제·왕복 직렬화·최초 보정/재실패/제공자 실패를 신규 25개로 검증했고 전체 기본 64개·build도 통과했습니다. 3b 자체는 순수 계약이며 실제 호출·DB 결과 저장 연결은 3c 기록을 따릅니다. |
| 3c 호출·영속 확정 | 2c·3a·3b → 분석 작업 실행 | 제공자/모델/어댑터·타임아웃·비용/동시성 한도를 도입 전에 정합니다. 작업·시도/예산 예약·분석/폴백과 최소 알림 의도 저장을 구현합니다. 정상 호출 1회, 파싱 실패→성공 2회, 재실패 2회 후 폴백, 최초 타임아웃/429는 1회 후 폴백, 중복은 0회를 확인합니다. DB 실패·동시 선점·호출 직후 종료·늦은 응답에서도 새 호출 없이 결과 확인/저장 재개 또는 불명확 폴백을 검증합니다. |

3c에서 폴백용 알림 의도의 최소 저장 계약까지 갖춥니다. 대상은 서버의 논리 알림 경로로 고정하고 실제 Slack 채널·전송은 4b에서 연결하므로 선행 단계가 나중의 전송 구현을 요구하지 않습니다. 정상/폴백 최종 결과는 이벤트당 하나이며, 결과·상태·작업 완료를 원자적으로 커밋합니다. 모델/프롬프트/스키마/평가 예시 버전을 기록하고 대역 검증과 실제 제공자 연결 결과를 구분합니다.

#### Task 3a 설계 보완 메모

이 절의 설계 방향에 따른 Task 3a 순수 보존/선택 계약(ctx1)은 구현·단위 검증했습니다. 핵심 근거 보존을 현재 접수/DB 저장에 연결하고 조회 비노출·재시작을 검증했습니다. 3a 자체에는 실제 분석 호출이 없습니다. 3c 연결과 구분하며 확정한 수치·형식·판정표는 [Task 3a 기록](docs/development-planning/11-task-3a-context.md)을 따릅니다. 기존 Task 2c의 상위 50줄 절단으로 사라질 수 있던 뒤쪽 애플리케이션 프레임/Caused by를 별도 ctx1 묶음으로 보존합니다. 일반 진단 스택의 상위 50줄 제한은 유지합니다. [기존 회귀 테스트](apps/server/src/test/java/io/aegistriage/triage/web/WebhookPayloadTests.java)의 fingerprintsAndPreservesMaskedDiagnosticsBeforeMessageOrStackTruncation은 일반 진단과 내부 근거 보존의 차이를 확인합니다. 지문 해시로 사라진 근거를 복원할 수 있다고 가정하지 않습니다.

| 항목 | Task 3a 계약 및 후속 연결 기준 |
| --- | --- |
| 핵심 근거 선택 | 검증·마스킹을 마친 입력에서 저장용 진단 절단 전에 애플리케이션/사다리 프레임과 Caused by 원인 클래스·마스킹된 원인 메시지 요약을 결정적으로 추출합니다. 프레임은 fp1의 안쪽 원인·애플리케이션 우선 기준을 재사용해 최대 3개를 우선 보존하되 fp1 알고리즘/해시 계약은 변경하지 않습니다. 원인 요약은 LLM 생성이 아닌 제한된 문자열 추출/축약입니다. |
| 스키마 보존 방향 | 기존 CT_TRIAGE_EVENT.SANITIZED_PAYLOAD_CN 안에 버전 있는 내부 근거 묶음을 저장합니다. 상위 50줄 진단 필드와 구분하고 전체 정제 JSON 64 KiB·마스킹·보관 정책 안에 포함합니다. 새 테이블/컬럼·원문 보관소·V1/V2 수정은 전제로 하지 않습니다. 내부 키 _triageEvidence/ctx1·최대 8개 원인/512자·최대 3프레임·묶음 8 KiB를 순수 계약으로 정했습니다. 전체 저장 64 KiB 안에서 로그/metadata·하위 진단을 먼저 줄이고 내부 근거를 우선합니다. 보존 불가 시 최소 unavailable 표시를 저장하고 GET 단건/목록에서는 내부 필드를 숨깁니다. 외부 웹훅에 새 입력 필드를 허용하지 않습니다. |
| 예산과 전달 근거 | 기존 선택 로그/하위 진단을 먼저 줄여 핵심 근거에 예산을 배정하고 최종 저장 바이트와 LLM 전체 입력 토큰을 각각 검사합니다. 선택 근거의 원래 위치/원인 관계와 실제 전달 인덱스를 구분하고 evidence는 실제 전달한 항목만 참조합니다. 핵심 근거를 보존할 수 없으면 한도를 늘리거나 숨은 분할 호출로 우회하지 않습니다. |
| 기존 데이터·재시작 | 새 근거 묶음이 없는 기존 이벤트도 읽을 수 있어야 합니다. 남은 안전한 데이터만으로 분석할 최소 근거가 충분한지 판정하며 잘린 내용을 추정·재수집·소급 생성하지 않습니다. 신규 보존안은 접수 커밋 전에 준비되어야 하며 비동기 분석/재시작은 커밋된 정제 데이터만 읽습니다. 중복 이벤트에는 별도 분석용 근거를 복제하지 않습니다. |
| 근거 부족 | 유효한 위치/원인/HTTP 등록 위치 등 분석 유형별 최소 근거를 확보하지 못하거나 필수 근거가 잘려 보존되지 않았으면 LLM 호출 없이 CONTEXT_UNAVAILABLE 계열의 규칙 폴백 대상으로 판정합니다. 3a 선택 결과의 이유와 최소 근거 판정표는 구현 기록을 따르고 최종 폴백 DTO는 3b에서 확정합니다. truncated=true만으로 무조건 폴백하지 않고 실제 남은 근거로 판단합니다. 분석·승인 가능한 액션을 지어내지 않습니다. |

3a 완료 기준은 50줄 밖 핵심 프레임·메시지/스택의 Caused by·원인 요약 상한·한글/이모지·마스킹·전체 저장 예산·내부 근거 버전 부재·불충분 근거의 LLM 미호출 판정·실제 전달 인덱스 매핑을 순수 테스트로 확인하는 것입니다. 3a 자체는 폴백 판정까지만 담당하며 FALLBACK_COMPLETED를 저장하지 않습니다. 접수에 보존 계약을 연결하고 기존/신규 JSON의 실제 MySQL 저장·조회·재시작 호환성을 검증했습니다. 폴백 결과·알림 의도·이벤트 전이를 실제 저장하는 것은 기존 계획대로 3c, Slack 실제 전달은 4b입니다. 3a 순수 테스트 10개·접수 보존 단위 테스트 추가를 포함해 기본 39개·MySQL 통합 36개·build를 검증했습니다. DB 스키마·기존 저장 행은 바꾸지 않았고 새 대표 이벤트에만 내부 근거를 저장합니다. 근거 부족 표시는 현재 RECEIVED 상태에 보존하며 FALLBACK_COMPLETED 전이를 앞당기지 않습니다.

### Task 4 — 사람에게 전달

핵심 축: 저장된 분석을 승인 가능한 고정 제안으로 보여 주고 알림을 독립적으로 전달합니다. 이 Task 자체는 승인/반려·외부 실행을 수행하지 않으며 이후 Task 5의 계약과 구분합니다. 운영 issues 적용은 27 기록을 따릅니다.

| 하위 Task | 한 가지 검증 대상·의존성 | 완료 기준(Acceptance Criteria) |
| --- | --- | --- |
| 4a 승인 대기 구성 | 3c의 ANALYZED → DB 상태 인계 | 저장된 suggestedAction만 사용해 분석 버전·고정 액션·PENDING_APPROVAL·알림 의도·이력을 원자 저장합니다. 커밋 전/중 실패·재시작·재요청에도 액션/알림 의도가 각 1개이며 LLM을 호출하지 않습니다. 대상 정책 변경은 승인 차단 사유로 표시하고 기존 분석을 변조하지 않습니다. Slack 없이 검증하며 구현/실행 결과는 [4a 기록](docs/development-planning/15-task-4a-approval.md)을 따릅니다. |
| 4b Slack 전달 | 3c 폴백/4a 정상 통지 → 전송 작업 | 6.6의 정상/폴백 표시와 ANALYZED/중복의 추가 알림 금지, 앱/채널·비밀·횟수/시간/동시성·UNKNOWN 결과 확인 수단을 정합니다. DB 커밋 후 전송하며 성공·인증 실패·429·타임아웃·재시작을 대역으로 검증합니다. 실패가 접수/분석/승인 결정을 되돌리지 않고 알림 재시도가 LLM·액션을 재실행하지 않음을 확인합니다. 폴백에는 승인 버튼/액션을 표시하지 않습니다. |

실제 Slack 전송은 별도 요청으로 허용된 전용 테스트 대상에서 검증하고 대역 결과와 구분합니다. 전송 실패가 필수 알림 의도의 DB 저장 실패까지 무시하게 해서는 안 됩니다.

### Task 5 — 승인된 변경 실행

핵심 축: 사람의 명시적 결정으로 고정된 후속 액션 하나만 실행합니다.

| 하위 Task | 한 가지 검증 대상·의존성 | 완료 기준(Acceptance Criteria) |
| --- | --- | --- |
| 5a 승인/반려 결정 API | 4a → 결정의 권한·멱등성 | 실제 인증/승인 역할·키 보관·현재 상태/버전·유효성 계약을 먼저 정합니다. 같은 키/본문 재전송은 결과만 반환하고 새 키의 재승인/재반려·반대 결정·다른 본문은 409입니다. 승인/반려 경쟁·타인/다른 프로젝트·오래된 버전·중복/폴백을 검증하고 결정·이력·승인 시 실행 의도가 각각 한 개만 남아야 합니다. 외부 실행기 없이 검증합니다. |
| 5b 후속 액션 어댑터 | 3b 계약 → 외부 요청/결과 매핑 | 최초 허용 제공자·동작 한 종류·실제 대상·인자·최소 권한·멱등성/조회 지원을 확정합니다. 승인된 고정 명령 fixture와 외부 대역으로 성공·확정 실패·결과 불명확·응답 마스킹을 검증합니다. 자동 쓰기 재시도나 입력/모델의 임의 URL·명령은 허용하지 않습니다. |
| 5c 실행 인계·복구 | 5a·5b → 커밋 후 단일 실행 | 승인 커밋 뒤 WAITING만 선점하고 실행 직전 권한·대상·한도를 재확인합니다. 미승인·반려·폴백·중복·권한 회수의 외부 쓰기 0, 경쟁 선점의 실행 1회, 실패/불명확의 자동 재호출 0을 검증합니다. 재시작·늦은 응답에도 실행 ID/버전과 기존 외부 결과를 확인하고 APPROVED를 되돌리지 않습니다. |

Task 5는 5a~5c와 실제 제공자 선택을 갖춰야 완료입니다. 정상 흐름의 대역 통합 검증과 실제 허용 대상의 연동 검증을 구분합니다. 종료 이벤트 재분석·반려 취소·업무 재실행 API와 자율 배포는 포함하지 않습니다. 운영 배포·부하·백업/복원 검증은 [배포 가이드](docs/development-planning/05-deployment-architecture.md)의 별도 준비 범위입니다.

## 8. 구현 전에 정할 미정 항목

| 시점 | 미정 항목 |
| --- | --- |
| Task 2a~2c 구현 전 | 개발/테스트 MySQL 8.4.11·Mac mini 위치/계정·수동 V1 적용은 확인 완료. Flyway 기준선 편입·Spring/JPA 저장 검증도 완료. 2b는 별도 운영자 Bearer·키/HMAC 주입·입력 상한·전송 멱등성을 구현/테스트했습니다. 2c의 fp1·V2·600초 집계는 검증했습니다. 실제 사다리 키 등록/연동·배포·업무 이력 삭제 배치는 남아 있습니다. |
| 보관 정리 도입 전 | 확정 30일/연동 해제 정책의 삭제 배치·권한·만료 경쟁 검증. 백업 주기·복원 후 만료 정리는 운영 전 별도 결정 |
| Task 3a~3b 계약 | 3a의 N/로그/가이드·바이트/토큰 상한·ctx1 보존, 3b의 v1 스키마·CREATE_ISSUE 논리 타입·서버 제공 대상 목록·별도 폴백 DTO는 각 구현 기록 기준. 실제 운영 가이드/대상 등록은 남아 있으며 모델/분석 작업·DB 결과 저장 연결은 3c 기록 기준 |
| Task 3c 기준 | OpenAI·gpt-6-luna·Java 21 HttpClient·월 USD 10 기본값과 일 비용/호출 가드·전역 선점·영속 시도/예약을 도입합니다. 설정·검증은 [3c 기록](docs/development-planning/14-task-3c-analysis.md), 실제 운영 키/제공자 품질 검증은 별도 |
| Task 4b 확정 | 전용 Slack 앱·Incoming Webhook·operator-review 논리 대상·비밀 URL 환경 주입·최초 포함 최대 3회 POST 허가(자동 재시도 최대 2회)·UNKNOWN 자동 재발송 0. 실제 검증은 4b 기록 |
| Task 5a 확정 | 운영자 Bearer + 별도 기본 off 결정 역할/정확 출처·서버 actor·원본문 HMAC/keyring·현재 대상 재검증·업무 보관 만료 시 replay 409. 실제 검증은 5a 기록 |
| Task 5b~5c 운영 기준 | GitHub CREATE_ISSUE·불변 숫자 ID 결속·단일 허가/UNKNOWN은 26 기록. 실제 허용 저장소·전용 자격·issues 적용/실연동 검증은 27 기록, 현재 V8은 30 기록 |
| 운영 전 | 구체적인 배포/작업 실행 방식, 호스트 자원·운영 프로필·HTTPS·신뢰 프록시·전용 저장소·백업·복구 |

미정 항목은 이전 프로젝트에서 추정해 채우지 않습니다. POLICY의 필수 통제를 준수하되, 확정된 600초/30일 정책·문서 설계값과 미정 제공자/구현 세부를 구분하고, 실제 연결 성공·실행 보장을 문서만으로 확정하지 않으며 변경 시 기술 스택·README·관련 규칙과 실제 구현 상태를 함께 맞춥니다.

## 9. AGENTS.md 참조

루트 [AGENTS.md](AGENTS.md)의 라우터에 SPEC.md와 POLICY.md가 이미 연결되어 있습니다. 기능·상태 전이·태스크 작업은 이 SPEC, 인증·중복·마스킹·폴백·승인 게이트 작업은 POLICY와 해당 영역 규칙을 함께 읽습니다. 초안·완료 기준을 구현/검증 완료로 간주하지 않으며 현재 상태는 기술 스택과 실제 소스·설정·검증 결과로 확인합니다.

## Task 6b 보관 만료 정리 경계

[30 보관 정리](docs/development-planning/30-retention-cleanup.md)는 7개 상위 상태를 추가하지 않고 만료한 그룹/레거시 사건 내용만 제한적으로 정리합니다. 기본 preview이며 명시적 단건 apply는 잠금 뒤 서버 UTC·기한/진행·UNKNOWN/게이트/대표/FK/guard를 재검증하고 최대 100이벤트/5,000행을 원자 처리합니다. 이미 없는 대상은 NOOP, 보류는 SKIPPED, commit 결과 불명확은 RECHECK_REQUIRED이며 자동 재시도하지 않습니다.

V8의 최소 `TB_TRIAGE_REPLAY_GUARD`는 EVENT/DECISION 도메인 분리 SHA-256·출처 FK·원래 이벤트 숫자 ID·생성 시각만 보존합니다. 살아 있는 사건/결정은 기존 HMAC replay 계약을 먼저 처리합니다. 내용 삭제 후 같은 출처/발생 ID는 본문/시각을 바꿔도 404, 과거 운영자/결정 키를 새 사건/다른 출처에 적용하면 409입니다. 새 발생 ID/결정 키만 새 요청이 될 수 있습니다. SOURCE/TARGET/예산/게이트/guard/Flyway/백업은 삭제하지 않습니다. 보관 예외와 배포/복원/롤백 하한은 POLICY·30 기록을 따릅니다.

현재 운영 DB/앱은 V8·issues입니다. guard-aware 이미지·최소 권한·V8 암호화 백업/PC 수신/두 격리 복원·scan 0건·미만료 단건 SKIPPED/무변경을 확인했습니다. 매시간 예약과 수동/실제 launchd 최초 실행 각 0건을 확인했으며 실제 만료 내용 삭제/다음 자연 주기는 미관찰입니다. 상세한 실제 범위는 [30 기록](docs/development-planning/30-retention-cleanup.md)을 따릅니다. 저장소의 기본 off 예시와 운영자의 명시적 활성화를 구분합니다.
