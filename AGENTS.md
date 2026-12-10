# aegis-triage 개발 지침

## 현재 범위와 구조

- 백엔드 트리아지 에이전트 서버입니다. Task 2a의 출처·이벤트·상태 이력 Entity/Repository와 MySQL 연결·저장/조회·롤백·UTC·권한을 검증했습니다. 기본 DB 없는 테스트와 별도 integrationTest를 구분합니다. Task 2b의 인증·정제 접수/조회와 Task 2c의 fp1·V2·600초 중복 집계를 구현·검증했습니다. Task 3a의 핵심 근거 보존을 접수/저장에 연결하고 조회 비노출·기존 API 호환·MySQL/재시작을 검증했습니다. Task 3b의 v1 출력·근거·논리 액션 검증과 보정/폴백 판정도 순수 계약으로 구현했습니다. Task 3c의 실제 호출·영속 비용 예약·분석/폴백 결과 확정과 검증 상태는 [구현 기록](docs/development-planning/14-task-3c-analysis.md)을 따릅니다. Task 4a의 고정 액션·승인 대기/정상 알림 의도 인계는 [4a 기록](docs/development-planning/15-task-4a-approval.md)을 따릅니다. 실제 검증 범위는 각 구현 기록을 따릅니다.
- Java 21, Spring Boot 4.1.1, Gradle Wrapper 9.8.1, Spring MVC, Spring Data JPA, MySQL Connector/J를 사용합니다. 실제 버전과 상태는 [기술 스택](docs/development-planning/01-tech-stack.md)을 확인합니다.
- 서버는 apps/server, 기본 패키지는 io.aegistriage입니다. 기능이 생기면 기능별 패키지로 나누고 필요 전 공통 모듈·추상화 계층·빈 패키지를 만들지 않습니다.
- 기본 local 프로필은 DB 없이 실행합니다. db 프로필은 AEGIS_DB_URL·AEGIS_DB_USERNAME·AEGIS_DB_PASSWORD와 Task 2b 운영자/HMAC 설정을 필수로 받습니다. local과 db를 함께 활성화하지 않습니다.
- 배포용 prod는 db를 포함하고 DB TLS 신뢰 설정을 추가로 요구합니다. Java 21 이미지·앱 Compose·내부 health 계약은 [앱 배포 준비](docs/development-planning/19-app-deployment.md), 실제 앱 적용·검증 상태는 [앱 실제 배포](docs/development-planning/21-app-deployment.md)를 따릅니다.
- 사다리 운영 수집의 전용 출처/키·Tailnet HTTPS·라우트 일치·수동 이미지/Compose 인계와 실제 검증 범위는 [운영 수집 연결](docs/development-planning/22-sadari-live-intake.md)을 따릅니다. AI·승인 대기·Slack·결정 활성화와 구분합니다.
- 유료 호출 없는 명시적 폴백·운영 Slack 활성화와 실제 전송/복구 검증은 [운영 Slack](docs/development-planning/23-operational-slack.md)을 따릅니다. 실제 AI와 무료 폴백은 동시에 활성화하지 않습니다.
- 현재 운영은 V8·`issues` 모드로 AI=true·fallback-only=false·Slack=true·승인 대기 구성/승인 결정/외부 실행=true이며 전용 GitHub 키를 실행 컨테이너에 주입합니다. 사람의 명시적 승인 후 합성 이슈 1건 생성과 재전송/재시작 무추가 검증은 [운영 GitHub](docs/development-planning/27-operational-github.md), 이전 AI 전환과 유지하는 모델/비용 기준은 [운영 AI](docs/development-planning/25-operational-ai.md)를 따릅니다. 이후 V8·재사용 차단·전용 정리 계정·백업/복원과 정리 운영 상태는 [30 보관 정리](docs/development-planning/30-retention-cleanup.md)를 따릅니다.
- 운영 DB 전용 Compose·TLS·V1~V6·최소 권한·수동 백업/격리 복원의 준비와 실제 적용 상태는 [운영 DB 1단계](docs/development-planning/20-production-database.md)를 따릅니다. 기존 개발/테스트 DB의 V2 기록과 구분합니다.
- Slack 전달의 현재 구현/검증은 [Task 4b](docs/development-planning/16-task-4b-slack.md)를 따릅니다. 사람의 승인/반려 결정은 [Task 5a](docs/development-planning/17-task-5a-decisions.md)를 따릅니다. 웹 화면·추가 DB 기능·공개 경로와 후속 기능 활성화는 해당 요청 때 구현합니다. 관련 규칙이 있다는 이유로 기능이나 의존성을 설치하지 않습니다.
- 로파이 아뜰리에와 사다리의 DB·계정·비밀 설정·파일·배포 설정을 복사하지 않습니다. 사다리와 같은 배포 구조나 물리 호스트를 사용하더라도 이 프로젝트 전용 자원·권한·포트·디렉터리로 분리합니다.
- Task 5b·5c의 새 v2 목적지 결속·V7·승인 후 GitHub 이슈 실행은 [실행 기록](docs/development-planning/26-task-5bc-execution.md)을 따릅니다. 기본 실행은 off이며 기존 v1 제안에 실행 권한을 소급하지 않습니다. 이후 운영 V7·bind/issues 적용은 별도 [운영 GitHub](docs/development-planning/27-operational-github.md)를 따르며 명시적으로 승인한 합성 이벤트 1건의 실제 이슈 생성을 확인했습니다. 이후 제안에도 각각 사람의 승인이 필요합니다.
- 운영 GitHub 연결의 별도 bind/issues 모드·전용 비밀·V7 적용/복구·공개 본문을 보여준 뒤 사람의 승인을 기다리는 절차와 실제 적용 상태는 [운영 GitHub](docs/development-planning/27-operational-github.md)를 따릅니다.
- 프로젝트 요구사항과 구현·검증 상태를 구분합니다. 문서 안내는 [docs/README.md](docs/README.md)입니다.
- 최초 age 암호화 백업 1개·Windows 전용 읽기 SSH 수신·호스트 밖 파일의 V7 격리 복원·양쪽 예약 등록/초기 실행은 [28 자동 백업](docs/development-planning/28-automatic-backups.md)의 당시 기록입니다. 이후 V8 정기 백업·수신·복원의 현재 상태는 30 기록을 따릅니다. 정책은 POLICY의 운영 DB 자동 백업 절이며 기존/새 백업 모두 자동 삭제하지 않습니다. 해당 영역 변경은 20/27 기록과 보안·설정·스크립트·SQL 규칙을 함께 적용하고 개인 age 키를 Mac에 배치하지 않습니다.
- Task 6b 운영은 V8·guard-aware 앱·전용 TLS 정리 계정·JAR floor·V8 백업의 PC 수신/두 격리 복원 후 매시간 정리를 등록했습니다. 수동/실제 launchd 최초 실행은 각 후보 0건, 미만료 apply는 SKIPPED/무변경입니다. 2026년 12월 10일 KST 교정본의 후속 관찰에서 정기 정리 runs=16·최근 종료 0·SUCCESS/후보 0건을 확인했습니다. 새 정기 백업의 PC 자동 수신과 같은 새 파일의 두 격리 복원을 검증했고 암호문/manifest 4쌍을 보존합니다. 실제 만료 삭제는 미관찰이며 PC 가동 조건·개인키 단일 PC·전체 재해복구 미완료 한계는 유지합니다. [30 보관 정리](docs/development-planning/30-retention-cleanup.md)의 실제 적용 증거와 기본 off 예시를 구분합니다.

## 작업 전에 읽을 문서

모든 작업은 [공통 규칙](docs/development-planning/rules/coreRules.md)과 [AI 개발 지침](docs/development-planning/04-ai-development.md)을 읽고, 아래에서 실제 변경 영역의 규칙만 추가로 읽습니다. 세부 기준과 이관 범위는 [코딩 규칙 안내](docs/development-planning/02-coding-rules.md)에 있습니다.

기능·인증·영속성·빌드/CI 등 동작에 영향을 주는 작업은 AI 개발 지침의 진행·기획·구현·독립 검증 역할을 분리합니다. 서브에이전트를 사용할 수 있으면 기획·구현·검증을 별도 스레드에 위임하고 진행 담당이 순서와 결과를 관리합니다. 파일 수정은 구현 담당만 수행하고 검증 담당은 수정 없이 검사·실행·판정합니다. 단순 문서·오타 변경은 역할 수를 줄일 수 있으나 자기 검토를 독립 검증으로 보고하지 않습니다.

| 변경 영역 | 적용 문서 |
| --- | --- |
| 일상 운영·장애 대응·서버 상실 복구 준비 | [31 운영 runbook](docs/development-planning/31-operations-runbook.md): 읽기 전용 정상 판정·이상 시 보류/재조회·UNKNOWN/사람의 승인·V8/floor/정리 핀·백업/키 한계와 서버 복구 후 재개 조건을 확인·검토할 때 읽습니다. 실제 변경 영역의 원문 규칙과 운영 기록을 함께 적용하며 서버 DR 준비를 실행/검증 완료로 취급하지 않습니다. |
| 보관 만료 내용 정리·V8 재사용 차단 | [30 보관 정리](docs/development-planning/30-retention-cleanup.md): 단건 preview/apply·제한 잠금/삭제·EVENT/DECISION guard·작업 무효화·별도 권한·백업/롤백 하한을 구현·검증할 때 읽습니다. 29 감사와 Java/JPA/SQL/DB 명명·보안·설정·스크립트 규칙도 적용하며 운영 적용·자동 활성화와 구분합니다. |
| 보관 만료 후보·읽기 전용 감사 | [29 보관 점검](docs/development-planning/29-retention-audit.md): 독립 `retentionAudit`·고정 SELECT·그룹/레거시 기한·진행/UNKNOWN/참조 보류·부분 보고서를 확인·변경·검증할 때 읽습니다. Java·SQL·DB 명명·보안·빌드·문서 규칙도 적용하며 실제 삭제·자동 예약·백업 삭제와 구분합니다. |
| 환경·프로필·빌드 기반·현재 구현 상태 | [기술 스택](docs/development-planning/01-tech-stack.md): 환경·프로필·빌드 기반과 설치·연결·테스트의 현재 상태를 확인·변경할 때 읽습니다. |
| 기능·상태·API·데이터 모델·태스크 | [SPEC.md](SPEC.md): 기능 명세, 7개 상태(RECEIVED ~ FALLBACK_COMPLETED)의 전이, API 계약, 데이터 모델/테이블 초안, Task 1 ~ Task 5 분할·완료 기준을 확인·설계·구현·검토할 때 읽습니다. 변경 영역별 규칙도 함께 적용합니다. |
| 인증·중복·마스킹·스키마 검증/폴백·승인 게이트 | [POLICY.md](POLICY.md): 웹훅 인증의 401 차단, 지문(Fingerprint) 중복 억제·쿨다운, 컨텍스트 제한·민감정보 마스킹, JSON 스키마 검증·재시도·폴백, Slack 실패 격리, Human-in-the-loop 승인 게이트를 적용·구현·검토하거나 테스트를 작성할 때 읽습니다. 변경 영역별 규칙도 함께 적용합니다. |
| Java·서버 테스트·API | [Java](docs/development-planning/rules/javaRules.md). 웹훅 인증·입력 제한·마스킹·전송 멱등성·접수/조회 구현·테스트·실행 설정은 [Task 2b 구현](docs/development-planning/09-task-2b-intake.md)을 함께 읽습니다. 실제 사다리 송신기와 수신 계약을 구현·검토·검증할 때는 [수집기 기록](docs/development-planning/18-sadari-collector.md)을 함께 읽습니다. |
| 지문 정규화·쿨다운·집계·V2 | [Task 2c 구현](docs/development-planning/10-task-2c-fingerprint.md): fp1·절단 전 계산·600초 경계·출처 잠금·횟수/버전·그룹 보관·V2 적용 및 테스트 시 읽습니다. Java·JPA·SQL·DB 명명·보안 규칙도 함께 적용합니다. |
| 분석 컨텍스트·핵심 근거·가이드·토큰 예산 | [Task 3a 구현](docs/development-planning/11-task-3a-context.md): ctx1 접수/저장·조회 비노출·용량 부족 표시·기존 데이터 호환·순수 가이드/토큰 선택과 Task 3c의 실제 분석 연결 경계를 확인·구현·검토할 때 읽습니다. Java·보안·SPEC/POLICY도 함께 적용합니다. |
| 분석 출력·JSON 스키마·근거 참조·폴백 판정 | [Task 3b](docs/development-planning/13-task-3b-output.md): v1 구조·실제 전달 근거·논리 액션/허용 대상·반환 전 마스킹·보정/폴백 순수 판정을 확인·구현·검토할 때 읽습니다. 실제 호출·영속 전이는 Task 3c와 구분하고 Java·보안·SPEC/POLICY도 적용합니다. |
| 실제 AI 호출·비용 가드·분석 결과 저장·V3 | [Task 3c](docs/development-planning/14-task-3c-analysis.md): OpenAI 설정·정확한 입력 토큰 계산·월/일 영속 예약·선점/불명확 복구·분석/폴백 원자 저장·안전 조회와 테스트를 확인·구현·검토할 때 읽습니다. Java·JPA·SQL·DB 명명·보안·설정 규칙과 SPEC/POLICY도 적용하며 Slack 전송·승인/실행과 구분합니다. |
| 저장 분석→승인 대기·고정 액션·V4 | [Task 4a](docs/development-planning/15-task-4a-approval.md): 당시 등록 대상/근거 재검증·고정 snapshot/hash·PENDING_APPROVAL/이력/알림 의도 원자 인계·현재 차단 사유·기본 비활성·재시작/동시성/롤백·안전 배치 조회를 확인·구현·검토할 때 읽습니다. Java·JPA·SQL·DB 명명·보안·SPEC/POLICY도 적용하며 Slack·사람의 승인/실행과 구분합니다. |
| Slack 전송·알림 상태·V5 | [Task 4b](docs/development-planning/16-task-4b-slack.md): 고정 전송 본문·선점/발송 허가·전역 간격·429 제한 재시도·UNKNOWN 복구·안전 렌더/조회·연결 검사·권한/테스트를 확인·구현·검토할 때 읽습니다. AI/승인 대기 워커와 독립이며 승인 결정·외부 실행과 구분합니다. Java·JPA·SQL·DB 명명·보안·설정·SPEC/POLICY도 적용합니다. |
| 무료 폴백·운영 Slack 활성화 | [운영 Slack](docs/development-planning/23-operational-slack.md): 명시적 fallback-only·실제 AI와 상호 배제·선점/복구 사유 우선·비용 예약/외부 호출 0·기존 백로그·Slack override·실제 수신/중복/재시작/중단 검증을 확인·구현·검토할 때 읽습니다. 3c/4b·Java/JPA/SQL·보안·설정·SPEC/POLICY도 적용합니다. |
| 수집·Slack 설정의 재배포·CI 인계 | [배포 인계](docs/development-planning/24-deployment-sync.md): 호스트 전용 수집 비밀 보존·운영 CI 필수 검사·불변 이미지/설정 복구·앱별 잠금·Slack 모드 고정 진입점과 실제/대역 검증 범위를 확인·변경할 때 읽습니다. 22/23 기록과 보안·설정·스크립트 규칙도 적용합니다. |
| 제한 운영 AI·정상 Slack·모드 전환/복구 | [운영 AI](docs/development-planning/25-operational-ai.md): 고정 모델/비용·별도 비밀·승인 대기 구성만 활성화·명시 모드·이전 모드/불변 이미지 복구·검증과 실제 적용 범위를 확인·변경할 때 읽습니다. 14/15/16/23/24 기록과 보안·설정·스크립트 규칙도 적용합니다. |
| 사람의 승인·반려·멱등 결정·V6 | [Task 5a](docs/development-planning/17-task-5a-decisions.md): 별도 운영자 역할/출처 범위·엄격 결정 입력·원본문 HMAC/키 회전·완료 replay·상태/액션/감사 원자 저장·보관/경합/권한 테스트를 확인·구현·검토할 때 읽습니다. 외부 실행기/Task 5b~5c와 구분하며 Java·JPA·SQL·DB 명명·보안·설정·SPEC/POLICY도 적용합니다. |
| 승인된 GitHub 이슈 생성·불변 대상·실행 의도/복구·V7 | [Task 5b·5c](docs/development-planning/26-task-5bc-execution.md): 새 v2 binding/해시·v1 실행 제외·영구 등록·승인 원자 인계·단일 허가/UTC 상한·UNKNOWN·안전 조회·마이그레이션/권한/테스트를 확인·구현·검토할 때 읽습니다. 15/17 기록·Java/JPA/SQL·DB 명명·보안·설정·SPEC/POLICY도 적용하며 실제 운영 활성화와 구분합니다. |
| 운영 GitHub 연결·사람의 승인/이슈 실행·bind/issues 전환/복구 | [운영 GitHub](docs/development-planning/27-operational-github.md): 고정 저장소 ID·전용 키/미주입·여섯 플래그와 결속·기존 off 모드 호환·V7/최소 권한·공개 제안에 대한 사람의 승인·단일 실행/UNKNOWN의 준비와 실제 적용 범위를 확인·변경할 때 읽습니다. 17/19/20/21/22/24/25/26 기록과 보안·설정·스크립트·SQL·DB 명명·SPEC/POLICY도 적용합니다. |
| Entity·Repository·JPQL·영속성 테스트 | Java + [JPA](docs/development-planning/rules/jpaRules.md) + [SQL](docs/development-planning/rules/sqlRules.md) + [DB 명명](docs/development-planning/rules/databaseNamingRules.md). 실제 매핑·통합 테스트·Flyway 관리 명령은 [Task 2a 저장 구현](docs/development-planning/08-task-2a-persistence.md)도 읽습니다. |
| DB 설계·직접 SQL·마이그레이션 | SQL + DB 명명. 실제 Mac mini DB 접근·적용·검증·변경/복구 시 [DB 운영 기록](docs/development-planning/07-mac-mini-database.md)도 읽습니다. |
| 운영 DB·TLS·백업/복원 | [운영 DB 1단계](docs/development-planning/20-production-database.md): 전용 prod 자원·비밀/개인키·TLS·V1~V6·최소 권한·수동 dump·호스트 밖 복사·격리 복원과 실제 적용/미검증 범위를 확인합니다. SQL·DB 명명·보안·설정·스크립트 규칙과 07/08/19 기록도 함께 적용합니다. |
| 실제 앱 배포·운영 읽기 전용 확인·앱 재시작 | [앱 실제 배포](docs/development-planning/21-app-deployment.md): 최종 이미지/JAR·운영 비밀·격리 양성 HTTP·loopback 배포·기능 4개 off·앱만 재시작·운영 DB/기존 서비스 보존·정리와 미실행 범위를 확인합니다. 19/20 기록과 보안·설정·스크립트 규칙도 적용합니다. |
| 사다리 운영 수집 연결·키 등록/회전/폐기·라우트·비공개 HTTPS | [운영 수집 연결](docs/development-planning/22-sadari-live-intake.md): 출처 범위·전용 키/허용 라우트·잠금/버전 조건부 수동 회전과 긴급 중단·Serve prefix와 하위 경로의 인증·기존 WAR 보존/5개 entry 인계·수동 Compose override·실제 검증/복구와 CI 미통합 한계를 확인합니다. 18/19/20/21 기록과 보안·설정·스크립트 규칙도 적용합니다. |
| 인증·권한·API·DB·파일·외부 연동·에이전트 도구·배포 | 해당 규칙 + [보안](docs/development-planning/rules/securityRules.md), 검토 경계는 [SECURITY.md](SECURITY.md) |
| YAML·환경 변수·배포 | [설정·배포](docs/development-planning/rules/deploymentRules.md) + [배포 아키텍처 가이드](docs/development-planning/05-deployment-architecture.md): 사다리와 같은 Mac mini·Docker·CI/CD·공개/비공개 접근 구조를 설계·구현·검토할 때 읽습니다. Java 21 이미지·앱 Compose·prod/DB TLS·health·운영 스키마 준비·시작/복구를 변경·검증할 때는 [앱 배포 준비](docs/development-planning/19-app-deployment.md)도 읽습니다. 파일 준비와 실제 운영 적용을 구분합니다. |
| PowerShell·셸·Gradle | [스크립트](docs/development-planning/rules/scriptRules.md) |
| AI 역할 분리·독립 검증·CI·실행 증거 | [AI 개발 지침](docs/development-planning/04-ai-development.md)의 인계·승인 기준과 [검증 실행 가이드](docs/development-planning/12-ai-verification.md)의 CI·증거 양식을 읽습니다. CI 작성과 GitHub 실제 실행·병합 차단 설정은 구분합니다. |
| 기획·설계·README·완료 보고 | [문서·보고](docs/development-planning/rules/reportRules.md) |

## 실행과 완료 기준

- Java는 공백 4칸·이어쓰기 8칸·120자 기준, 설정·Gradle은 공백 2칸입니다. .editorconfig와 .gitattributes를 따릅니다.
- 프로젝트 루트에서 Windows는 .\gradlew.bat :apps:server:test, macOS/Linux는 ./gradlew :apps:server:test를 사용합니다. 빌드·의존성 변경은 build도 실행합니다.
- 순수 문서 변경은 링크·내용·UTF-8·공백을 확인합니다. 실행한 검사와 미실행 검사를 구분해서 보고합니다.
- 기존 사용자 변경을 보존하고 요청과 관련된 파일만 수정합니다. 실제 실행 방법·설정·구조가 바뀌면 README와 관련 문서도 함께 고칩니다.
- 비밀값은 환경 변수 또는 Git에서 제외한 비밀 설정으로 관리합니다. 도구 출력이나 문서에 비밀을 복사하지 않습니다.
- 승인에는 검증 대상 SHA(미커밋이면 변경 파일의 해시 포함), 실제 명령·종료 코드·로그/보고서와 미실행 범위가 필요합니다. 기본 build는 integrationTest를 포함하지 않습니다. 필수 검사를 실행하지 못하면 검증 대기로 남기고 전체 APPROVE를 내리지 않습니다. 검증 후 변경하면 관련 검사를 다시 수행합니다.

## Code Review Rules

- 다른 사용자 데이터 접근, 외부 입력·모델 출력의 실행 권한 승격, 비밀 노출, 중복 과금·상태 변경, 무제한 재시도와 데이터 손실 경로를 우선 확인합니다.
- 실패·권한·상태 전환의 실제 호출 흐름과 검증 근거를 읽습니다. 문서에 적힌 통제나 테스트 이름만으로 구현·안전성을 단정하지 않습니다.
- 기능이 없는 상태를 기능 취약점으로 보고하지 않고, 확인한 코드 위치·발생 조건·영향과 미확인 가정을 구분합니다.
