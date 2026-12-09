# Task 6a — 읽기 전용 보관 만료 점검

30일 업무 보관 정책에 따른 **검토 대상과 보류 사유를 조회하는 독립 관리 명령**입니다. 이 명령은 삭제 기능·삭제 승인을 제공하지 않습니다. 정책은 [POLICY](../../POLICY.md#30일-보관과-연동-해제)를 따릅니다. 당시 V7 운영은 [27 기록](27-operational-github.md)에 보존하며, 이후 Task 6b의 V8·실제 제한 정리·백업/복원·매시간 예약은 [30 기록](30-retention-cleanup.md), 현재 활성화 요약은 [README](../../README.md#현재-구현과-운영)를 따릅니다. 백업 자동 삭제는 도입하지 않습니다.

## 구현과 읽기 경계

- [RetentionAudit](../../apps/server/src/database/java/io/aegistriage/database/RetentionAudit.java)는 기존 `database` 소스 세트·MySQL Connector/J·Java 21 JDBC만 사용합니다. Spring 앱을 시작하지 않으며 AI·Slack·GitHub를 호출하지 않습니다. 새 라이브러리·Entity·Repository·Flyway 버전·API·운영 계정은 없습니다.
- [고정 SQL](../../apps/server/src/database/resources/io/aegistriage/database/retention-audit.sql)은 서버 UTC 시각과 조회 상한 두 값만 바인딩하는 SELECT입니다. 진단 JSON·분석 결과·스냅샷·해시·발생/외부 요청 식별자는 읽거나 출력하지 않습니다.
- 독립 연결에서 `REPEATABLE READ`와 `START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY`를 적용하고 rollback합니다. 드라이버의 읽기 전용 전파가 꺼져 있어도 서버 읽기 전용 트랜잭션을 사용합니다. `FOR UPDATE`, `GET_LOCK`, DML·DDL·Flyway 실행은 없습니다.
- 연결 대기 5초·네트워크 15초·문장 10초를 제한하고 연결 후 30초에는 연결 중단을 시도합니다. 드라이버의 중단/정리가 있어 정확히 30초 안에 프로세스가 끝난다는 실시간 보장은 아닙니다. URL로 시간 제한/재연결 설정을 덮어쓰는 옵션·계정/비밀번호·중복 옵션을 거부합니다. 재시도·자동 재연결은 없습니다. 오류는 고정 코드와 비정상 종료로 표시하고 원시 예외·주소·비밀을 출력하지 않습니다.
- 기본 100개, `--limit 1~1000`만 허용합니다. 기한·종류·숫자 ID 순으로 제한+1개를 읽어 `hasMore`를 표시합니다. 반환 행 수는 전역 총계가 아니며 전체 스캔 완료나 삭제 가능성을 보장하지 않습니다. 긴 SELECT도 문장 제한을 적용합니다.

그룹 연결 사건은 `TB_TRIAGE_FINGERPRINT.RETAIN_UNTIL_DT`, 그룹 없는 기존 V1 사건은 자체 `CT_TRIAGE_EVENT.RETAIN_UNTIL_DT`를 기준으로 **기한과 같은 시각부터** 검토합니다. 600초 쿨다운의 `EXPIRES_DT`로 선정하지 않습니다. 상태/버전/기한·30일 기산점은 변경하지 않습니다. 비활성·해제 출처도 원래 보관 기한을 따릅니다.

보고서는 숫자 출처/그룹/대표 이벤트 ID·UTC 기한·이벤트/상태 이력/작업/시도/분석/알림/액션/결정/실행의 구성 행 수와 정적 사유만 포함합니다. 독립 명령의 stdout은 안전한 TSV 보고서이며 앱 업무 로그와 구분합니다. 기간 예산·출처 마스터·불변 실행 대상·전역 게이트·Flyway 이력·백업 파일은 제외 대상으로 표시하고 보존합니다.

## 검토와 보류

사유가 없으면 `REVIEW_CANDIDATE`, 하나라도 있으면 `BLOCKED`입니다. 두 값 모두 삭제 권한을 부여하지 않습니다.

| 보류 사유 | 의미 |
| --- | --- |
| `MISSING_OR_MISMATCHED_REPRESENTATIVE` / `EMPTY_GROUP` | 대표 미연결·다른 그룹 대표·구성 이벤트 없는 그룹 |
| `EXTERNAL_REPRESENTATIVE_REFERENCE` | 다른 그룹이 구성 이벤트를 대표로 참조하거나 그룹 없는 사건을 대표로 참조 |
| `CHILD_RETENTION_AHEAD` | 구성 이벤트·분석/작업/시도/알림/액션/결정/실행의 자체 하한이 그룹보다 뒤 |
| `ANALYSIS_WAITING_OR_RUNNING` | 미완료 분석 작업 |
| `ATTEMPT_RESERVED_OR_UNKNOWN` | 정산 미확정 또는 결과가 불명확한 생성 시도 |
| `NOTIFICATION_PENDING_RUNNING_OR_UNKNOWN` | 대기·발송 중·결과 불명확 알림 |
| `ACTION_WAITING_RUNNING_OR_UNKNOWN` / `EXECUTION_WAITING_RUNNING_OR_UNKNOWN` | 현재 액션/실행의 대기·진행 중·불명확 |
| `ACTIVE_GATE_REFERENCE` | AI GLOBAL·알림·실행 게이트 참조. lease가 지났어도 참조가 남으면 보류 |

결정 감사의 `EXECUTION_STATUS_CD=WAITING`은 당시 승인 스냅샷입니다. 현재 액션·실행이 성공한 뒤 이 과거 값만으로 진행 중이라고 판단하지 않습니다. `UNKNOWN`의 보류 표시는 후속 확인이 필요하다는 뜻이며 무기한 보관 정책을 새로 정한 것이 아닙니다.

조회 뒤 새 접수·정산·결정이 커밋될 수 있습니다. 후속 삭제기는 잠금 안에서 기한/참조를 재검증해야 합니다. 분석/알림과 실행의 전역 게이트 잠금 순서가 다르고 V2 대표 순환 FK·V6/V7 감사/실행 FK가 있으므로 테스트 정리 순서를 운영 정리기로 복사하지 않습니다.

## 실행

프로젝트 루트에서 이지스 전용 DB 주소와 **SELECT 전용 계정**을 비공개 환경에 주입합니다. 디코딩한 DB 경로가 `aegis_triage_prod`이면 접속 전에 정확한 원문 옵션 `sslMode=VERIFY_IDENTITY`를 요구합니다. 인코딩/대소문자 변형으로 대신하거나 `useSSL`·`requireSSL`·`verifyServerCertificate`와 섞으면 거부합니다. 운영 DB TLS 신뢰 설정을 유지하고 테스트의 `sslMode=DISABLED`를 가져오지 않습니다. 제품 런타임 권한은 확대하지 않습니다.

| 환경 변수 | 용도 |
| --- | --- |
| `AEGIS_RETENTION_DB_URL` | 단일 MySQL JDBC 주소·`aegis_triage_prod` 또는 이지스 테스트 DB·운영 TLS 신뢰 설정 |
| `AEGIS_RETENTION_DB_USERNAME` | 읽기 전용 DB 계정 |
| `AEGIS_RETENTION_DB_PASSWORD` | 비공개 비밀번호. CLI 인자 사용 금지 |
| `AEGIS_RETENTION_DB_TRUSTSTORE_PASSWORD` | 선택 PKCS12 비밀번호. Task 6b 공용 JDBC 설정에서 Properties로만 전달하며 URL/JVM 옵션에 넣지 않습니다. |

```powershell
.\gradlew.bat :apps:server:retentionAudit --args="--limit 100" --console=plain
```

macOS/Linux는 `./gradlew`를 사용합니다. `--apply` 등은 설정/접속 전에 거부합니다. `aegis_triage_prod`·`aegis_triage_test[_...]` 외 DB를 거부합니다. 앱의 `local`/`db`/`prod`·OSIV·`ddl-auto: validate`·기능 플래그는 바꾸지 않습니다.

합성 보고서의 주요 값입니다. 실제 출력은 TSV이며 구성 행 수 열도 포함합니다.

```text
RETENTION_AUDIT_V1 auditedAt=2030-02-01T00:00:00Z limit=100 hasMore=false returned=1 partialReview=true deleteAuthorized=false
EXCLUDED SOURCE,TARGET_REGISTRY,PERIOD_BUDGETS,GLOBAL_GATES,FLYWAY,BACKUP_FILES
GROUP 7 1 12 2030-02-01T00:00:00Z BLOCKED ... ATTEMPT_RESERVED_OR_UNKNOWN
```

## 검증과 남은 범위

[MySQL 테스트](../../apps/server/src/integrationTest/java/io/aegistriage/database/RetentionAuditIntegrationTests.java)는 별도 DB의 합성 출처만 생성/정리합니다. 그룹/레거시·정각 마이크로초·600초 경계·대표 관계·자식 하한·진행/UNKNOWN·세 게이트·부분 조회·민감정보 비노출·전후 행/체크섬/버전 보존·서버 쓰기 거부·동시 커밋의 단일 스냅샷을 검증합니다. 감사 실행 중 기간 예산이 변하지 않는지 확인합니다. 테스트 정리는 자신이 실제 INSERT한 DAY/MONTH 예산의 숫자 ID만 추적해 소유 시도 정리 후 제거하며 기존 예산·GLOBAL 행은 삭제하지 않습니다.

```powershell
.\gradlew.bat :apps:server:databaseClasses :apps:server:test build --console=plain
.\gradlew.bat :apps:server:integrationTest --tests io.aegistriage.database.RetentionAuditIntegrationTests --console=plain
.\gradlew.bat :apps:server:integrationTest --console=plain
```

최종 로컬 독립 검증은 `databaseClasses`·기본 테스트 **155개**·`build`와 선택 MySQL 테스트 **33개**(신규 보관 점검 11개 + 기존 분석 회귀 22개)를 `--rerun-tasks`로 실행해 모두 통과했습니다. 실패·오류·건너뜀은 0이며 증거는 Git 제외 `build/verification/retention-audit-qa/review-final-local.json`과 로그입니다. 이는 **로컬 전체 MySQL 통합 실행이 아닙니다.** 전체 MySQL 검사 결과는 해당 커밋 SHA에 연결된 [Verify 실행 기록](https://github.com/hwaiplay/aegis-triage/actions/workflows/verify.yml)을 따릅니다.

초기 검증에서 발견한 테스트 생성 기간 예산의 정리 누락을 소유 ID 추적으로 보완하고 기존 분석 회귀 22개를 함께 재검증했습니다. 운영 TLS 설정은 접속 전 검증을 추가했습니다. 초기 검사 결과를 최종 수정본의 통과 근거로 재사용하지 않습니다.

로컬 격리 DB에서 실제 Gradle `retentionAudit --limit 1` 성공과 `--apply` 거부도 확인했습니다. Spring 앱은 시작하지 않았고 QA 비밀번호가 로그에 없었습니다. 테스트 후 소유 합성 출처와 2030년 테스트 기간 예산의 잔여 행은 모두 0이었습니다. 증거는 Git 제외 `build/verification/retention-audit-review/cli-smoke.json`과 `final-fixture-isolation.json`입니다. 이 CLI 검증은 운영 접속 검증과 구분합니다.

2026년 12월 9일 `04:49:13.521642 UTC`에 SHA-256 `b76d652fdd08b642a0bb7c373da0c0e1d94284e005a173434a8968c03fc5ff26`의 **동일 SQL 파일**을 운영 MySQL의 기존 읽기 전용 계정·READ ONLY 스냅샷에서 실행했습니다. 상한 100개 기준 반환 0개·`hasMore=false`·종료 코드 0이었고 운영 쓰기는 없었습니다. 증거는 Git 제외 `build/verification/retention-audit-qa/production-readonly-audit.json`입니다. 이는 native MySQL SQL 점검이며 **Java CLI를 운영에서 실행·설치한 검증이 아닙니다.** 계정/권한 변경·재시작·삭제는 수행하지 않았고 결과도 삭제 승인이 아닙니다.

타임아웃의 실제 벽시계 경로는 아직 측정하지 않았습니다. 구현·격리 검증·운영 SQL 점검·실제 삭제를 구분하며 자동 정리 완료로 보고하지 않습니다.

근거: [MySQL 8.4 읽기 전용/일관 스냅샷](https://dev.mysql.com/doc/refman/8.4/en/commit.html), [Connector/J 읽기 전용 전파](https://dev.mysql.com/doc/connectors/en/connector-j-connp-props-performance-extensions.html).
