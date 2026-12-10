# 기술 스택과 현재 상태

확인일: 2026년 12월 8일

로파이 아뜰리에의 백엔드 스택으로 시작합니다. 버전의 단일 기준은 실제 빌드·Wrapper 설정이며 이 문서가 최신 릴리스 설치를 요구하지 않습니다.

| 영역 | 구성 | 현재 상태 |
| --- | --- | --- |
| 언어 | Java toolchain 21 | 적용 |
| 서버 | Spring Boot 4.1.1, Spring MVC | Task 2~6 접수·분석·승인/실행·보관 정리 구현. 현재 활성화와 실제 검증 범위는 [README 현재 상태](../../README.md#현재-구현과-운영) |
| 빌드 | Gradle Wrapper 9.8.1, dependency-management 1.1.7 | 적용 |
| ORM | Spring Data JPA·Hibernate | 기존 Entity/Repository 각각 4개와 V3의 내부 영속 Entity 5개. V7 대상·실행·게이트 Entity 3개, V8 replay guard Entity 1개 추가. V4 고정 액션 Entity 1개·V5 알림 gate·V6 결정 감사 Entity를 각각 1개 추가. 분석/승인 대기 제어는 짧은 EntityManager 트랜잭션으로 처리, 검증은 [Task 3c](14-task-3c-analysis.md) 기준 |
| DB 연결 | MySQL Connector/J·HikariCP | Mac mini MySQL 8.4.11의 전용 개발/테스트 DB, db 프로필 연결·Hibernate validate·JPA 저장/조회·롤백·UTC 검증 완료 |
| 테스트 | JUnit Jupiter, Spring Boot MVC 테스트 스타터 | Task 3c 최초 구현 시점의 독립 기본 88개·격리 MySQL 53개·build 통과 기록. 후속 검증 범위는 [3c 기록](14-task-3c-analysis.md), 제한 운영 AI·실제 알림 검증은 [25 기록](25-operational-ai.md) |
| 분석 출력 검증 | networknt JSON Schema Validator 3.0.9, 고정 로컬 v1 스키마 | 실제 전달 근거·논리 액션/대상·정제 DTO·보정/폴백 순수 계약 검증. Jackson은 기존 BOM 3.1.5, Task 3c에서 호출/영속 확정에 연결 |
| AI 호출·비용 | OpenAI Responses·Java 21 HttpClient, 기본 gpt-6-luna | 개발 기본 비활성, 현재 운영은 월 USD 10·일 USD 0.01·일 생성 예약 10회의 제한 모드. 정확한 입력 계산·영속 예약/복구는 [Task 3c](14-task-3c-analysis.md), 실제 적용·단일 합성 검증은 [25 기록](25-operational-ai.md) |
| 무료 폴백 | `AEGIS_AI_FALLBACK_ONLY`, 실제 AI와 상호 배제 | 기본 off인 선택 모드이며 현재 운영에서는 false. 신규 예약/AI 호출 없는 무료 안내와 최초 실제 검증은 [23 기록](23-operational-slack.md), AI 모드 전환/복구는 [25 기록](25-operational-ai.md) |
| 승인 대기 인계 | Task 4a DB 전용 폴링·고정 제안/해시 | 제품 기본 비활성. 원자 저장 계약은 [4a 기록](15-task-4a-approval.md), 당시 AI/알림 활성화는 [25 기록](25-operational-ai.md), 이후 승인 결정/실행을 포함한 현재 운영은 [README 현재 상태](../../README.md#현재-구현과-운영) |
| Slack 전달 | Incoming Webhook·Java 21 HttpClient·V5 | 기본 off, 운영은 별도 override로 활성화. 고정 본문·전역 동시/간격·제한 429 재시도·UNKNOWN 복구는 [4b 기록](16-task-4b-slack.md), 이전 무료 알림은 [23 기록](23-operational-slack.md), 정상 AI 알림 실수신은 [25 기록](25-operational-ai.md) |
| 사람의 결정 | 기본 off 별도 역할/출처 범위·V6 감사 | 승인/반려·멱등 결정·WAITING 저장. 제품 기본 off이며 운영 issues에서 활성화. [5a 기록](17-task-5a-decisions.md)·[운영 GitHub](27-operational-github.md) |
| 승인 실행 | GitHub REST 메타데이터·GraphQL 생성·Java 21 HttpClient·V7 | 새 v2 결속·불변 대상·영속 의도/단일 허가·UTC 상한·UNKNOWN, 제품 기본 off·운영 issues에서 활성화. [5b·5c 기록](26-task-5bc-execution.md)·[운영 GitHub](27-operational-github.md) |
| 스키마 관리 | Flyway 12.4.0·MySQL 모듈, 별도 database 소스 세트 | V1~V7을 보존하고 운영 V8 replay guard·16개 업무 테이블/201컬럼(Flyway 포함 17개)을 적용했습니다. [30 운영 기록](30-retention-cleanup.md)을 따릅니다. V7 실행/권한 검증은 [26 기록](26-task-5bc-execution.md)을 따릅니다. Mac mini 기존 개발/테스트 DB 적용은 V2까지이며 V3~V6 격리 검증은 [3c](14-task-3c-analysis.md)·[4a](15-task-4a-approval.md)·[4b](16-task-4b-slack.md)·[5a](17-task-5a-decisions.md) 기준. 서버의 자동 DDL/마이그레이션 없음 |
| 로그 | Spring Boot 기본 SLF4J·Logback | 원문 없는 요청/이벤트 ID·정적 코드. HTTP 상세·SQL/바인딩/SQL 예외 원문 로깅 비활성 |
| 앱 배포 | Java 21 JRE 고정 이미지·prod/DB TLS·전용 Compose·Actuator | Mac mini loopback 18080·내부 상태 health. 초기 off는 [21 기록](21-app-deployment.md), 이전 무료 폴백/Slack은 [23 기록](23-operational-slack.md), 현재 운영은 [README](../../README.md#현재-구현과-운영), 구성 계약은 [배포 준비](19-app-deployment.md) |
| 운영 DB 1단계 | 별도 MySQL 8.4.11 고정 이미지·prod 전용 Compose/TLS·수동 백업 | 당시 V1~V6·12개/165컬럼·최소 권한·TLS·재시작·호스트 밖 격리 복원은 [20 기록](20-production-database.md). 이후 V7/V8은 [30 기록](30-retention-cleanup.md), 기존 개발/테스트 V2와 구분 |
| 사다리 운영 수집 | 전용 웹훅 키·동일 허용 라우트·Tailnet HTTPS·호스트 비밀의 배포 CI 인계 | 최초 수동 연결/복구는 [22 기록](22-sadari-live-intake.md), 이후 CI 인계/검증은 [24 기록](24-deployment-sync.md). 현재 제한 AI·정상 Slack은 [25 기록](25-operational-ai.md), 사람의 승인 결정과는 구분 |
| 검증 CI | GitHub Actions·일회용 MySQL 서비스 | main push 최초 실행에서 기본 test/build·별도 integrationTest·로그/보고서 보관 확인. 대상 SHA와 범위는 [실행 기록](12-ai-verification.md#원격-ci-최초-검증-기록). 필수 검사·PR 승인 설정은 미적용 |

JPA·Hibernate·드라이버·테스트 라이브러리는 Spring Boot 의존성 관리에 따릅니다. 버전 업그레이드는 공식 호환성·변경 기록·보안 공지를 확인하고 빌드·테스트하는 별도 변경으로 진행합니다.

## 구조와 프로필

- 서버: apps/server, 기본 패키지: io.aegistriage. 기능별로 필요한 코드만 추가합니다.
- 기본 local 프로필: DataSource 자동 구성을 제외해 DB 없이 실행합니다.
- db 프로필: AEGIS_DB_URL·AEGIS_DB_USERNAME·AEGIS_DB_PASSWORD와 Task 2b 운영자/HMAC 설정이 필수입니다. local과 함께 활성화하면 시작을 거부합니다.
- 배포용 prod 그룹: db를 포함하며 local과 혼합할 수 없습니다. 컨테이너 내부 업무 수신은 0.0.0.0:8080, 관리 health는 127.0.0.1:8081로 분리합니다. DB는 VERIFY_IDENTITY·전용 PKCS12·AEGIS_DB_TRUSTSTORE_PASSWORD를 요구합니다. 실행/권한/검증 범위는 [앱 배포 준비](19-app-deployment.md)를 따릅니다.
- 공통 설정: 기본 127.0.0.1:8080, SERVER_PORT로 포트 변경, OSIV 비활성, ddl-auto validate, Hibernate JDBC 시간대 UTC.
- JPA 물리 명명 전략은 제품 Entity 도입 시 [DB 명명](rules/databaseNamingRules.md) 기준과 일치하도록 구성·검증합니다. V1/V2의 대문자 업무 테이블 4개와 V3 추가 5개·V4 액션 1개·V5 gate·V6 결정 감사 각 1개에 명시적 JPA 매핑을 사용하며 PhysicalNamingStrategyStandardImpl을 유지합니다. 실제 적용 환경과 검증은 각 Task 기록을 따릅니다.

## 기능 도입 시 적용할 기준

Task 6a의 `:apps:server:retentionAudit`은 기존 `database` 소스 세트·Java 21 JDBC·MySQL Connector/J로 제공하는 별도 읽기 전용 명령입니다. `AEGIS_RETENTION_DB_*`를 받아 서버 읽기 전용 스냅샷을 조회하고 앱 프로필·Entity·스키마를 변경하지 않습니다. 실행·검증 범위는 [29 보관 점검](29-retention-audit.md)을 따릅니다.

Flyway·MySQL 모듈은 별도 관리 도구에 도입했고 전용 MySQL 통합 테스트를 실행했습니다. 명령·설정·범위는 [Task 2a 저장 구현](08-task-2a-persistence.md)을 따릅니다. Jakarta Bean Validation은 Task 2b의 입력·@ConfigurationProperties 검증에 도입했습니다. Jackson 3은 MVC 스타터의 기존 의존성을 사용합니다. Task 3a는 기존 Jackson/마스킹/fp1 판독을 재사용하며 핵심 근거 보존을 기존 접수/DB 저장에 연결했습니다. 내부 필드는 조회에서 숨기고 실제 MySQL/재시작·기존 API 호환을 검증했습니다. 컨텍스트 선택 자체는 순수 계약이며 Task 3c가 실제 분석 작업에 정확한 입력 계산과 함께 연결합니다. Task 3b는 networknt JSON Schema Validator 3.0.9를 추가해 고정 로컬 v1 스키마·실제 근거/대상·정제 DTO·보정/폴백을 검증합니다. Jackson은 기존 BOM의 3.1.5를 유지하며 YAML 모듈은 제외했습니다. [Task 3b 기록](13-task-3b-output.md)을 따르고 Task 3c에서 Java 21 HttpClient의 OpenAI Responses·정확한 입력 계산·영속 예약·결과 확정에 연결합니다. Spring RestClient·제공자 SDK·Testcontainers는 추가하지 않습니다. 설정/검증은 [Task 3c](14-task-3c-analysis.md)를 따릅니다.

사다리 운영만 수집, 출처별 헤더 Webhook API Key·단일 운영자/내부 접근, MySQL 8.x·개발/테스트 DB 분리, 600초 중복 억제·정제 업무 이력 30일 기준은 문서 정책으로 확정했습니다. 구체적인 기산점/입력 상한과 [DB 최소 설계](06-task-2a-database-design.md)는 SPEC/POLICY를 따르며 인증·입력 제한·마스킹·접수/조회·같은 전송 ID 멱등성은 Task 2b에 구현했고 지문 fp1/600초/집계는 Task 2c에서 구현·검증했습니다. 제한 단건 정리와 매시간 예약의 구현/운영 범위는 [30 기록](30-retention-cleanup.md)을 따릅니다. 개발/테스트 DB 호스트는 Mac mini, MySQL은 8.4.11 고정 다이제스트로 확인했습니다. 수동 V1을 신규 적용 스키마와 대조해 Flyway 버전 1 기준선에 편입했습니다. [DB 운영 기록](07-mac-mini-database.md)을 따릅니다. 단일 운영자 조회는 별도 Bearer 해시 검증을 사용하며 상세 실행 설정은 [Task 2b](09-task-2b-intake.md)를 따릅니다. 지문 설정·V2·테스트 실행은 [Task 2c](10-task-2c-fingerprint.md)를 따릅니다. 수집 키 등록/사다리 운영 연동의 실제 범위는 [22 기록](22-sadari-live-intake.md)을 따르며 운영 DB/수동 백업은 [20](20-production-database.md), 앱 실제 적용·검증 상태는 [21](21-app-deployment.md)을 따릅니다. Task 3c는 OpenAI·gpt-6-luna와 DB 폴링을 사용하며 기본 비활성입니다. 활성화·키·모델별 단가·월/일 한도와 타임아웃은 [Task 3c](14-task-3c-analysis.md)를 따릅니다. 로파이의 OAuth·유튜브·미디어·Mac mini 정책을 이 프로젝트에 자동 적용하지 않습니다.

## 목표 배포 구조

사용자 요청에 따라 사다리와 같은 Mac mini 단일 호스트·Docker Compose·GitHub Actions·GHCR·자체 실행기 구조를 목표로 합니다. 공개 웹훅은 Cloudflare Tunnel, 비공개 운영 접근은 Tailscale로 설계합니다. [배포 아키텍처 가이드](05-deployment-architecture.md)를 따르며 개발/테스트 DB의 compose.infra.yml·호스트 루트·네트워크·볼륨은 작성·적용했습니다. 검증 전용 verify.yml의 main push 최초 성공은 [실행 기록](12-ai-verification.md#원격-ci-최초-검증-기록)을 따릅니다. Java 21 JAR 전용 Dockerfile·앱 Compose·prod 프로필과 내부 health는 [배포 준비](19-app-deployment.md), 별도 운영 DB 파일과 실제 적용 상태는 [20 기록](20-production-database.md)을 따릅니다. 기능 4개 off의 loopback 앱 실제 적용·검증 상태는 [21 기록](21-app-deployment.md)을 따릅니다. 비공개 Tailnet HTTPS 수집과 수동 사다리 override는 [22 기록](22-sadari-live-intake.md)을 따릅니다. 배포 워크플로·GHCR 게시·공개 수신 경로는 아직입니다. Redis는 도입 시점 미정이며 기존 서비스의 DB·키·볼륨·포트를 공유하지 않습니다.

실행 명령과 환경 변수 사용법은 [프로젝트 README](../../README.md)를 따릅니다.

## Task 6b 보관 정리

[30 보관 정리](30-retention-cleanup.md)는 기존 `database` 소스 세트의 Java 21 JDBC·MySQL 드라이버만 사용합니다. V1~V7은 보존하고 V8 replay guard 1개를 더해 업무 테이블 16개/201컬럼(Flyway 포함 17개)을 적용했습니다. 앱에는 guard Entity 1개와 원자 INSERT를 추가하며 앱 자동 DDL은 사용하지 않습니다. `maintenance.jar`에는 Retention 클래스/SQL만, `mysql-driver.jar`에는 기존 드라이버를 그대로 패키징하고 정상 앱 ENTRYPOINT를 유지합니다.

설정은 별도 `AEGIS_CLEANUP_DB_URL/USERNAME/PASSWORD`와 선택 `AEGIS_CLEANUP_DB_TRUSTSTORE_PASSWORD`입니다. 감사 명령도 선택 `AEGIS_RETENTION_DB_TRUSTSTORE_PASSWORD`를 지원합니다. 비밀번호는 JDBC Properties로만 전달하며 prod 신원 검증·기존 프로필 경계를 유지합니다. 현재 운영은 **V8·issues 모드**이며 guard-aware 이미지·guard SELECT/INSERT·전용 TLS 정리 계정과 수동 무삭제 점검을 적용했습니다. V8 암호화 백업의 PC 수신과 같은 파일의 두 격리 복원을 검증했습니다. 매시간 예약의 수동/실제 launchd 최초 실행은 각각 0건을 확인했습니다. 이후 정기 정리의 정상 상태와 새 정기 백업의 PC 자동 수신·같은 새 파일의 두 격리 복원 검증은 [30 후속 관찰](30-retention-cleanup.md)을 따릅니다. 실제 만료 내용 삭제는 미관찰입니다. 저장소 설정/예약 예시는 기본 off를 유지합니다.
