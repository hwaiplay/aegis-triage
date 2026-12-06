# aegis-triage

백엔드 트리아지 에이전트 서버입니다. 서버 골격·전용 개발/테스트 DB와 Task 2a의 JPA 저장 기반을 구현·검증했습니다. 웹훅·AI·Slack·승인 API는 아직 없습니다.

로컬 `lofi-atelier`의 서버 설정을 기준으로 Java 21, Spring Boot 4.1.1, Gradle Wrapper 9.8.1, Spring MVC, Spring Data JPA, MySQL Connector/J를 사용합니다. JPA와 MySQL 드라이버 버전은 Spring Boot의 의존성 관리에 따릅니다.

```text
aegis-triage/
├─ apps/server/
│  ├─ build.gradle
│  └─ src/
│     ├─ main/java/io/aegistriage/AegisTriageApplication.java
│     ├─ main/java/io/aegistriage/triage/
│     ├─ main/resources/application*.yml
│     ├─ main/resources/db/migration/V1__create_triage_intake_tables.sql
│     ├─ test/java/io/aegistriage/
│     ├─ integrationTest/java/io/aegistriage/triage/
│     └─ database/java/io/aegistriage/database/
├─ compose.infra.yml
├─ gradle/wrapper/
├─ gradlew
├─ gradlew.bat
└─ settings.gradle
```

## 실행

JDK 21을 설치하고 `JAVA_HOME`을 해당 JDK 경로로 지정합니다. IntelliJ IDEA에서는 프로젝트 루트를 열고 Gradle JVM을 JDK 21로 선택합니다.

Windows PowerShell에서 프로젝트 루트를 기준으로 실행합니다.

```powershell
.\gradlew.bat build
.\gradlew.bat :apps:server:bootRun
```

macOS/Linux에서는 최초에 `chmod +x gradlew`를 실행한 뒤 `./gradlew build`, `./gradlew :apps:server:bootRun`을 사용합니다. 최초 실행 시 Gradle과 의존성을 내려받을 네트워크 연결이 필요합니다.

기본 `local` 프로필은 DB 연결 없이 `127.0.0.1:8080`에서 서버를 시작합니다. 포트는 `SERVER_PORT` 환경 변수로 변경할 수 있습니다. 아직 API가 없으므로 `/` 요청에는 404를 반환합니다.

## MySQL DB와 테이블 명세

Mac mini의 전용 MySQL 8.4.11에 개발 DB `aegis_triage_dev`와 테스트 DB `aegis_triage_test`를 생성했습니다. 각각 `TM_TRIAGE_SOURCE`, `CT_TRIAGE_EVENT`, `TH_TRIAGE_EVENT_STATE` 3개 테이블이 있으며 사다리의 DB·계정·볼륨과 분리했습니다.

- [DB 테이블 명세 Google 스프레드시트](https://docs.google.com/spreadsheets/d/1Er3NLF9nEoH5pnN64bS_woVgkbQTWoC7F4RCZgc3LGg/edit): 실제 테이블·39개 컬럼·키/제약·검증 결과
- [Mac mini DB 접근·운영·검증 기록](docs/development-planning/07-mac-mini-database.md): SSH 터널, 비밀 파일 위치, 권한·변경 이력과 미검증 범위
- [적용 SQL](apps/server/src/main/resources/db/migration/V1__create_triage_intake_tables.sql): 양쪽 DB에 수동 적용 후 Flyway 버전 1 기준선으로 편입한 V1

`AEGIS_DB_URL`, `AEGIS_DB_USERNAME`, `AEGIS_DB_PASSWORD` 환경 변수를 전용 실행 계정으로 주입한 뒤 아래 명령을 사용할 수 있습니다. Spring db 프로필의 실제 MySQL 연결·JPA 매핑·저장/조회·롤백·UTC 왕복 검증을 완료했습니다.

```powershell
.\gradlew.bat :apps:server:bootRun --args="--spring.profiles.active=db"
```

`AEGIS_DB_URL`은 전용 DB를 가리키는 JDBC URL입니다. 원격 DB는 해당 환경에 맞게 TLS와 인증서 검증을 구성합니다. 연결 정보에 기본 비밀번호는 없으며 JPA는 `ddl-auto: validate`로 스키마 변경을 수행하지 않습니다. `local`과 `db` 프로필을 함께 활성화하지 않습니다.

Entity·Repository 3개씩과 별도 MySQL 통합 테스트 6개를 구현했습니다. 기본 test는 DB 없는 시작 테스트 1개와 Y/N 변환 테스트 2개이며 build에서 실행합니다. 실제 MySQL 테스트는 아래 명령으로 따로 실행하고 필수 테스트 환경 변수가 없으면 실패합니다.

```powershell
.\gradlew.bat :apps:server:integrationTest
```

Flyway 12.4.0은 서버 실행과 분리된 관리 도구입니다. 명시적 dbMigrate·dbValidate·dbBaseline 명령, 실행/테스트 설정과 기존 V1 편입 절차는 [Task 2a 저장 구현](docs/development-planning/08-task-2a-persistence.md)을 따릅니다. 업무 테이블 3개 외에 공식 flyway_schema_history 관리 테이블 1개가 각 DB에 있습니다. 수집 인증·마스킹·중복·업무 API·AI·Slack·승인·앱 배포는 아직 없습니다.

## 개발 규칙과 AI 작업

AI 개발을 시작할 때 [AGENTS.md](AGENTS.md)를 읽고 실제 변경 영역의 [코딩 규칙](docs/development-planning/02-coding-rules.md)을 적용합니다. 규칙은 로파이 아뜰리에의 백엔드 기준을 이 프로젝트에 맞게 이관했습니다.

- [SPEC.md](SPEC.md): 트리아지 요구사항·상태 전이·모델/API 초안과 단계별 완료 기준
- [POLICY.md](POLICY.md): 기능 도입 시 적용할 인증·중복/비용·마스킹·폴백·승인 운영 기준
- [배포 아키텍처 가이드](docs/development-planning/05-deployment-architecture.md): 사다리와 같은 Mac mini·Docker·GHCR·자체 실행기 배포 목표와 준비·검증·복구 기준
- [기술 스택과 구현 상태](docs/development-planning/01-tech-stack.md)
- [AI 개발 지침](docs/development-planning/04-ai-development.md)
- [보안 정책](SECURITY.md)
- [전체 문서 안내](docs/README.md)
