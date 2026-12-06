# aegis-triage 개발 지침

## 현재 범위와 구조

- 백엔드 트리아지 에이전트 서버입니다. Task 2a의 출처·이벤트·상태 이력 Entity/Repository와 MySQL 연결·저장/조회·롤백·UTC·권한을 검증했습니다. 기본 DB 없는 테스트와 별도 integrationTest를 구분합니다. Task 2b의 인증·정제 접수/조회와 Task 2c의 fp1·V2·600초 중복 집계를 구현·검증했습니다. Task 3a는 순수 컨텍스트/근거 보존 계약과 테스트를 추가했으며 현재 접수에는 연결하지 않았습니다. 실제 검증 범위는 각 구현 기록을 따릅니다.
- Java 21, Spring Boot 4.1.1, Gradle Wrapper 9.8.1, Spring MVC, Spring Data JPA, MySQL Connector/J를 사용합니다. 실제 버전과 상태는 [기술 스택](docs/development-planning/01-tech-stack.md)을 확인합니다.
- 서버는 apps/server, 기본 패키지는 io.aegistriage입니다. 기능이 생기면 기능별 패키지로 나누고 필요 전 공통 모듈·추상화 계층·빈 패키지를 만들지 않습니다.
- 기본 local 프로필은 DB 없이 실행합니다. db 프로필은 AEGIS_DB_URL·AEGIS_DB_USERNAME·AEGIS_DB_PASSWORD와 Task 2b 운영자/HMAC 설정을 필수로 받습니다. local과 db를 함께 활성화하지 않습니다.
- 웹 화면·AI 연동·승인/실행·추가 DB 기능·애플리케이션 배포는 해당 Task 요청 때 구현합니다. 관련 규칙이 있다는 이유로 기능이나 의존성을 설치하지 않습니다.
- 로파이 아뜰리에와 사다리의 DB·계정·비밀 설정·파일·배포 설정을 복사하지 않습니다. 사다리와 같은 배포 구조나 물리 호스트를 사용하더라도 이 프로젝트 전용 자원·권한·포트·디렉터리로 분리합니다.
- 프로젝트 요구사항과 구현·검증 상태를 구분합니다. 문서 안내는 [docs/README.md](docs/README.md)입니다.

## 작업 전에 읽을 문서

모든 작업은 [공통 규칙](docs/development-planning/rules/coreRules.md)과 [AI 개발 지침](docs/development-planning/04-ai-development.md)을 읽고, 아래에서 실제 변경 영역의 규칙만 추가로 읽습니다. 세부 기준과 이관 범위는 [코딩 규칙 안내](docs/development-planning/02-coding-rules.md)에 있습니다.

| 변경 영역 | 적용 문서 |
| --- | --- |
| 환경·프로필·빌드 기반·현재 구현 상태 | [기술 스택](docs/development-planning/01-tech-stack.md): 환경·프로필·빌드 기반과 설치·연결·테스트의 현재 상태를 확인·변경할 때 읽습니다. |
| 기능·상태·API·데이터 모델·태스크 | [SPEC.md](SPEC.md): 기능 명세, 7개 상태(RECEIVED ~ FALLBACK_COMPLETED)의 전이, API 계약, 데이터 모델/테이블 초안, Task 1 ~ Task 5 분할·완료 기준을 확인·설계·구현·검토할 때 읽습니다. 변경 영역별 규칙도 함께 적용합니다. |
| 인증·중복·마스킹·스키마 검증/폴백·승인 게이트 | [POLICY.md](POLICY.md): 웹훅 인증의 401 차단, 지문(Fingerprint) 중복 억제·쿨다운, 컨텍스트 제한·민감정보 마스킹, JSON 스키마 검증·재시도·폴백, Slack 실패 격리, Human-in-the-loop 승인 게이트를 적용·구현·검토하거나 테스트를 작성할 때 읽습니다. 변경 영역별 규칙도 함께 적용합니다. |
| Java·서버 테스트·API | [Java](docs/development-planning/rules/javaRules.md). 웹훅 인증·입력 제한·마스킹·전송 멱등성·접수/조회 구현·테스트·실행 설정은 [Task 2b 구현](docs/development-planning/09-task-2b-intake.md)을 함께 읽습니다. |
| 지문 정규화·쿨다운·집계·V2 | [Task 2c 구현](docs/development-planning/10-task-2c-fingerprint.md): fp1·절단 전 계산·600초 경계·출처 잠금·횟수/버전·그룹 보관·V2 적용 및 테스트 시 읽습니다. Java·JPA·SQL·DB 명명·보안 규칙도 함께 적용합니다. |
| 분석 컨텍스트·핵심 근거·가이드·토큰 예산 | [Task 3a 구현](docs/development-planning/11-task-3a-context.md): ctx1 순수 보존/선택·기존 잘림 데이터·등록 가이드·토큰 계산 실패·접수 연결의 남은 경계를 확인·구현·검토할 때 읽습니다. Java·보안·SPEC/POLICY도 함께 적용합니다. |
| Entity·Repository·JPQL·영속성 테스트 | Java + [JPA](docs/development-planning/rules/jpaRules.md) + [SQL](docs/development-planning/rules/sqlRules.md) + [DB 명명](docs/development-planning/rules/databaseNamingRules.md). 실제 매핑·통합 테스트·Flyway 관리 명령은 [Task 2a 저장 구현](docs/development-planning/08-task-2a-persistence.md)도 읽습니다. |
| DB 설계·직접 SQL·마이그레이션 | SQL + DB 명명. 실제 Mac mini DB 접근·적용·검증·변경/복구 시 [DB 운영 기록](docs/development-planning/07-mac-mini-database.md)도 읽습니다. |
| 인증·권한·API·DB·파일·외부 연동·에이전트 도구·배포 | 해당 규칙 + [보안](docs/development-planning/rules/securityRules.md), 검토 경계는 [SECURITY.md](SECURITY.md) |
| YAML·환경 변수·배포 | [설정·배포](docs/development-planning/rules/deploymentRules.md) + [배포 아키텍처 가이드](docs/development-planning/05-deployment-architecture.md): 사다리와 같은 Mac mini·Docker·CI/CD·공개/비공개 접근 구조를 설계·구현·검토할 때 읽습니다. 목표 구성과 현재 미구현 상태를 구분합니다. |
| PowerShell·셸·Gradle | [스크립트](docs/development-planning/rules/scriptRules.md) |
| 기획·설계·README·완료 보고 | [문서·보고](docs/development-planning/rules/reportRules.md) |

## 실행과 완료 기준

- Java는 공백 4칸·이어쓰기 8칸·120자 기준, 설정·Gradle은 공백 2칸입니다. .editorconfig와 .gitattributes를 따릅니다.
- 프로젝트 루트에서 Windows는 .\gradlew.bat :apps:server:test, macOS/Linux는 ./gradlew :apps:server:test를 사용합니다. 빌드·의존성 변경은 build도 실행합니다.
- 순수 문서 변경은 링크·내용·UTF-8·공백을 확인합니다. 실행한 검사와 미실행 검사를 구분해서 보고합니다.
- 기존 사용자 변경을 보존하고 요청과 관련된 파일만 수정합니다. 실제 실행 방법·설정·구조가 바뀌면 README와 관련 문서도 함께 고칩니다.
- 비밀값은 환경 변수 또는 Git에서 제외한 비밀 설정으로 관리합니다. 도구 출력이나 문서에 비밀을 복사하지 않습니다.

## Code Review Rules

- 다른 사용자 데이터 접근, 외부 입력·모델 출력의 실행 권한 승격, 비밀 노출, 중복 과금·상태 변경, 무제한 재시도와 데이터 손실 경로를 우선 확인합니다.
- 실패·권한·상태 전환의 실제 호출 흐름과 검증 근거를 읽습니다. 문서에 적힌 통제나 테스트 이름만으로 구현·안전성을 단정하지 않습니다.
- 기능이 없는 상태를 기능 취약점으로 보고하지 않고, 확인한 코드 위치·발생 조건·영향과 미확인 가정을 구분합니다.
