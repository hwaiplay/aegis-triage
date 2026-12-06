# 기술 스택과 현재 상태

확인일: 2026년 12월 6일

로파이 아뜰리에의 백엔드 스택으로 시작합니다. 버전의 단일 기준은 실제 빌드·Wrapper 설정이며 이 문서가 최신 릴리스 설치를 요구하지 않습니다.

| 영역 | 구성 | 현재 상태 |
| --- | --- | --- |
| 언어 | Java toolchain 21 | 적용 |
| 서버 | Spring Boot 4.1.1, Spring MVC | 골격·시작 테스트 |
| 빌드 | Gradle Wrapper 9.8.1, dependency-management 1.1.7 | 적용 |
| ORM | Spring Data JPA·Hibernate | 의존성 포함, Entity·Repository 없음 |
| DB 연결 | MySQL Connector/J·HikariCP | 의존성과 db 프로필 준비. Mac mini MySQL 8.4.11의 개발/테스트 DB·테이블 3개 생성 및 SQL 클라이언트 검증 완료, Spring/JPA 연결 미검증 |
| 테스트 | JUnit Jupiter, Spring Boot MVC 테스트 스타터 | DB 없는 시작 테스트 1개 |
| 로그 | Spring Boot 기본 SLF4J·Logback | 기본 구성 |

JPA·Hibernate·드라이버·테스트 라이브러리는 Spring Boot 의존성 관리에 따릅니다. 버전 업그레이드는 공식 호환성·변경 기록·보안 공지를 확인하고 빌드·테스트하는 별도 변경으로 진행합니다.

## 구조와 프로필

- 서버: apps/server, 기본 패키지: io.aegistriage. 기능별로 필요한 코드만 추가합니다.
- 기본 local 프로필: DataSource 자동 구성을 제외해 DB 없이 실행합니다.
- db 프로필: AEGIS_DB_URL·AEGIS_DB_USERNAME·AEGIS_DB_PASSWORD가 필수입니다. local과 함께 활성화하지 않습니다.
- 공통 설정: 기본 127.0.0.1:8080, SERVER_PORT로 포트 변경, OSIV 비활성, ddl-auto validate, Hibernate JDBC 시간대 UTC.
- JPA 물리 명명 전략은 제품 Entity 도입 시 [DB 명명](rules/databaseNamingRules.md) 기준과 일치하도록 구성·검증합니다. 현재 대문자 테이블 3개를 수동 SQL로 생성했으며 JPA 매핑/명명 전략은 아직 미구현·미검증입니다.

## 기능 도입 시 적용할 기준

Jakarta Bean Validation, Spring RestClient, Flyway·MySQL 지원 모듈, 격리된 MySQL 통합 테스트는 해당 기능을 구현할 때 도입 여부와 호환 버전을 확인합니다. 현재 설치됐다고 가정하지 않습니다.

사다리 운영만 수집, 출처별 헤더 Webhook API Key·단일 운영자/내부 접근, MySQL 8.x·개발/테스트 DB 분리, 600초 중복 억제·정제 업무 이력 30일 기준은 문서 정책으로 확정했습니다. 구체적인 기산점/입력 상한과 [DB 최소 설계](06-task-2a-database-design.md)는 SPEC/POLICY를 따르며 해당 업무 로직은 아직 미구현입니다. 개발/테스트 DB 호스트는 Mac mini, MySQL은 8.4.11 고정 다이제스트로 확인했습니다. V1 SQL을 수동 적용했으며 Flyway는 미설치입니다. [DB 운영 기록](07-mac-mini-database.md)을 따릅니다. 운영자 인증 구현·AI 제공자/모델/SDK·작업 실행 방식·운영 배포·백업 세부는 각 단계 도입 전에 정합니다. 로파이의 OAuth·유튜브·미디어·Mac mini 정책을 이 프로젝트에 자동 적용하지 않습니다.

## 목표 배포 구조

사용자 요청에 따라 사다리와 같은 Mac mini 단일 호스트·Docker Compose·GitHub Actions·GHCR·자체 실행기 구조를 목표로 합니다. 공개 웹훅은 Cloudflare Tunnel, 비공개 운영 접근은 Tailscale로 설계합니다. [배포 아키텍처 가이드](05-deployment-architecture.md)를 따르며 전용 DB의 compose.infra.yml·호스트 루트·네트워크·볼륨은 작성·적용했습니다. Dockerfile·앱 Compose·워크플로·운영 프로필·공개 수신 경로는 아직 없습니다. Redis는 도입 시점 미정이며 기존 서비스의 DB·키·볼륨·포트를 공유하지 않습니다.

실행 명령과 환경 변수 사용법은 [프로젝트 README](../../README.md)를 따릅니다.
