# Task 6b — 보관 만료 내용 정리와 재사용 차단

[6a 읽기 전용 점검](29-retention-audit.md) 다음 단계입니다. 독립 JDBC 명령과 V8을 구현하고 운영에 적용했습니다. **현재 운영 DB와 앱은 V8·issues이며 전용 TLS 정리 계정·JAR 롤백 하한·수동 무삭제 점검까지 확인했습니다. 매시간 자동 정리를 등록하고 수동/실제 launchd 최초 실행 각 0건을 확인했습니다. 실제 만료 내용은 삭제하지 않았습니다.** 아래 운영 적용 기록과 격리 구현 검증을 구분합니다.

## 내용 보관과 최소 재사용 차단 정보

마스킹된 업무 내용의 30일 보관 하한과 600초 중복 쿨다운은 서로 다릅니다. 그룹 연결 사건은 그룹 보관 하한, 그룹 없는 V1 사건은 자체 하한을 기준으로 합니다. 기한과 같은 UTC 시각부터 검토하며 쿨다운 만료 자체는 삭제 사유가 아닙니다.

V1~V7을 바꾸지 않고 [V8](../../apps/server/src/main/resources/db/migration/V8__add_retention_replay_guards.sql)을 추가합니다. 업무 테이블은 15개/195컬럼에서 **16개/201컬럼**이 됩니다(Flyway 포함 17개). `TB_TRIAGE_REPLAY_GUARD`는 도메인, SHA-256 식별 해시, 출처 FK, 원래 이벤트 숫자 ID, 생성 UTC만 보존합니다. 원래 이벤트 ID에는 FK를 두지 않아 내용 삭제 뒤에도 남습니다. 발생 ID·운영자·본문·HMAC·결정 사유·진단 데이터는 복사하지 않습니다.

- EVENT: `SHA256("EVENT|" + sourceId + "|" + RTRIM(sourceEventId))`.
- DECISION: `SHA256("DECISION|" + RTRIM(actorId) + "|" + keyHash)`; 출처를 해시에 넣지 않아 운영자/키 전역 범위를 유지합니다.
- 현재 입력의 ASCII 식별자 제약과 구분자 제한을 유지합니다. 기존 `ascii_bin`의 PAD SPACE 비교와 SQL backfill/Java 계산을 맞추기 위해 후행 ASCII 공백만 제거합니다. 도메인별 해시는 전역 unique입니다.
- V8은 기존 이벤트/결정을 모두 backfill합니다. 앱은 새 사건 및 새 결정을 guard와 같은 트랜잭션에 저장합니다. 런타임에는 guard SELECT/INSERT만 부여합니다.

이 정보는 익명 정보가 아닙니다. 재전송으로 과거 사건을 되살리거나 과거 결정 키로 새 액션을 실행하지 못하도록 유지하는 최소 연결 메타데이터이며 **30일 내용 보관의 명시적 예외**입니다. 자동 삭제하지 않습니다. 출처 마스터도 보존하며 연동 해제는 새 수신/실행만 막습니다. 별도 메타데이터 폐기는 계약 변경·영향 검토 뒤 명시적으로 결정합니다.

살아 있는 발생 ID는 기존 HMAC 비교를 먼저 수행하므로 동일 본문 200/replayed, 다른 본문 409를 유지합니다. 내용이 사라지고 EVENT guard만 남으면 본문/발생 시각을 바꿔도 404이며 DB 쓰기가 없습니다. 기존 결정 replay도 먼저 처리하고, 결정 행 없이 DECISION guard만 남은 키는 다른 사건/출처에서도 409입니다. 새 발생 ID/새 결정 키는 정상 계약을 따릅니다.

## 한 묶음 재검증 및 삭제

[RetentionCleanup](../../apps/server/src/database/java/io/aegistriage/database/RetentionCleanup.java)은 Spring·외부 API를 시작하지 않습니다. 인자가 없으면 6a 읽기 전용 보고서입니다. `--kind GROUP --id 1`은 대상 하나의 preview이며 **`--apply --kind GROUP|LEGACY --id N`을 함께 명시해야** 삭제합니다. 전역 삭제·출처 일괄 삭제·자동 재시도는 없습니다.

적용은 READ COMMITTED에서 AI GLOBAL SHARE → 알림 게이트 SHARE → 출처 SHARE → 그룹/이벤트/자식 UPDATE → 실행 게이트 SHARE 순으로 잠급니다. 보존 테이블의 SHARE 잠금은 워커의 WRITE 잠금과 경합하면서 해당 테이블 UPDATE 권한을 요구하지 않습니다. 잠금 뒤 서버 UTC를 읽고 다음을 직접 대상 SQL로 다시 검사합니다. 6a의 제한된 전역 결과를 삭제 승인으로 재사용하지 않습니다.

- 그룹 대표/구성·다른 그룹의 대표 참조·자식 보관 하한·EVENT/DECISION guard의 해시/출처/원래 사건 매핑.
- 분석 WAITING/RUNNING, 시도 RESERVED/UNKNOWN, 알림 PENDING/RUNNING/UNKNOWN, 액션/실행 WAITING/RUNNING/UNKNOWN은 보류.
- lease가 끝났더라도 AI GLOBAL·알림·실행 게이트가 구성 행을 참조하면 보류. 예약/불명확 상태의 비용은 해제하지 않습니다.
- 최대 100개 이벤트, 그룹 포함 총 5,000행. 초과 시 묶음 전체 보류. SQL 10초·InnoDB 잠금 대기 2초·연결/네트워크 제한 및 45초 연결 중단 시도를 적용합니다. 정확한 실시간 종료 보장은 아닙니다.

작업/시도/알림/실행 버전을 올린 뒤 실행 → 상태 이력 → 결정 → 알림 → 액션 → 분석 → 시도 → 작업 → 대표 FK NULL → 이벤트 → 그룹 순서로 **같은 트랜잭션**에서 제거합니다. FK 검사를 끄지 않습니다. SOURCE·TARGET·기간 예산·GLOBAL/알림/실행 게이트·guard·Flyway·백업은 제거/초기화하지 않습니다. 작업 토큰이 늦게 돌아오면 누락/버전을 다시 검사해 저장·외부 호출을 거부합니다. 이미 정산한 시도가 사라진 뒤 늦은 settle은 `Unknown analysis reservation` 정적 오류이며 Spring 경계에서는 `InvalidDataAccessApiUsageException`으로 변환됩니다. 기존 워커의 제한된 DB 재시도는 최대 2회 정산 시도를 허용하지만 새 제공자 호출·과금/환급·결과 확정을 다시 하지 않습니다.

대상이 이미 없으면 `NOOP`, 잠금 경합/보류는 `SKIPPED`, DML 실패 후 rollback 확인은 `ROLLED_BACK`입니다. commit 호출 뒤 통신 오류나 rollback 확인 불가는 `RECHECK_REQUIRED`·비정상 종료로 보고합니다. commit ACK 유실을 rollback 성공으로 표현하지 않으며 명시적 단건 재조회 전 자동 재시도하지 않습니다.

## 별도 자격증명과 실행

| 환경 변수 | 용도 |
| --- | --- |
| `AEGIS_CLEANUP_DB_URL` | 이지스 전용 JDBC 주소. prod는 정확한 `sslMode=VERIFY_IDENTITY` 필수 |
| `AEGIS_CLEANUP_DB_USERNAME` / `AEGIS_CLEANUP_DB_PASSWORD` | 정리 전용 최소 권한 계정. 앱 런타임 계정 DELETE 확대 금지 |
| `AEGIS_CLEANUP_DB_TRUSTSTORE_PASSWORD` | 선택 PKCS12 비밀번호. JDBC Properties로만 전달하고 URL/JVM 옵션에 넣지 않음 |

공개 인증서만 포함한 신뢰 저장소는 소유자·일반 파일·비심볼릭 경로·0444/0644(그룹/다른 사용자 쓰기 금지)·고정 SHA-256을 별도로 검사해 읽기 전용 mount하고 경로/type 등 비밀이 아닌 값만 URL로 지정합니다. 앱/AI/Slack/GitHub 비밀 파일을 관리 컨테이너에 mount하지 않습니다. guard·출처·게이트·예산에는 SELECT만, 업무 10개 테이블에 DELETE, 작업 4개 VERSION_CNT와 대표 FK 컬럼에만 UPDATE를 부여하는 [격리 CI 예시](../../.github/mysql/retention-grants.sql)를 기준으로 운영용 범위를 별도로 검토합니다.

```powershell
.\gradlew.bat :apps:server:retentionCleanup --args="--kind GROUP --id 1" --console=plain
.\gradlew.bat :apps:server:retentionCleanup --args="--apply --kind GROUP --id 1" --console=plain
```

배포 이미지는 Retention 클래스/SQL만 들어 있는 `/app/maintenance.jar`와 변경하지 않은 `/app/mysql-driver.jar`를 포함합니다. Flyway·Spring·새 의존성을 관리 JAR에 합치지 않습니다. 같은 검증 이미지에서 `--entrypoint java -cp /app/maintenance.jar:/app/mysql-driver.jar io.aegistriage.database.RetentionCleanup ...`으로 일회 실행하며 정상 앱 ENTRYPOINT는 유지합니다.

`--scan` 또는 `--scan --kind GROUP --id N`은 기한이 지난 GROUP/LEGACY 숫자 ID를 종류/ID 순으로 최대 10개만 읽습니다. 마지막 커서를 사용하면 오래 보류된 사건을 계속 앞에서 읽는 문제를 피합니다. 끝에 도달하면 RESET하고 다음 주기 처음부터 읽으며 전체 커버리지나 삭제 가능성을 보장하지 않습니다. 각 대상은 단건 apply에서 재검증합니다. 자동 정리는 기본 off이며 백업/이미지 준비 확인과 수동 단건 검증 전 활성화하지 않습니다.

[Mac 래퍼](../../deploy/retention-cleanup.py)와 [기본 off 설정 예시](../../deploy/retention-cleanup.example.json), [Disabled 예약 예시](../../deploy/retention-cleanup.launchd.example.plist)는 저장소 기본 off 예시입니다. 운영 설치·등록 상태는 아래 실제 적용 기록을 따릅니다. 실행 가능한 설정은 소유자 전용 0600으로 관리합니다. 초기 V8 백업의 이름/해시/UTC·17테이블/201컬럼 값은 운영자가 **호스트 밖 파일과 두 격리 복원 검증 후** 채웁니다. 설정 자체가 이 검증의 진위를 증명하지는 않습니다.

래퍼는 현재 건강한 앱의 이미지 ID, 이미지 안 앱/관리/JDBC JAR의 실제 해시, guard-aware 앱 JAR allowlist, 초기 V8 백업 manifest/파일, 48시간 이내 Mac 암호화 백업 성공/정상 쌍을 확인합니다. 이 지속 조건은 **Mac 백업의 신선도**만 보장하며 Windows PC의 다음 수신까지 자동 확인하지 않습니다. 호스트 밖 주기 점검은 별도로 유지합니다. 앱 배포 잠금으로 deploy/backup과 상호 배제하고 잠금을 잡은 안에서 백업을 호출하지 않습니다.

일회 컨테이너는 고정 검증 이미지·전용 DB 환경 파일 1개·공개 PKCS12 읽기 전용 mount 1개만 사용합니다. 앱/AI/GitHub 비밀·Docker 소켓·호스트 포트는 전달하지 않으며 UID10001·읽기 전용·cap-drop·256MiB/0.5CPU/64PID 상한을 둡니다. 전체 120초를 제한하고 timeout 뒤 난수 이름/전용 라벨의 자기 컨테이너만 제거를 시도합니다. 제거 성공은 DB rollback을 증명하지 않습니다.

각 apply **호출 전** 0600 원자 상태 파일에 `RECHECK_REQUIRED`와 대상/기존 커서를 남깁니다. DELETED/SKIPPED/NOOP를 확인한 경우만 커서를 전진시킵니다. 프로세스 종료·timeout·불명확 응답은 표시를 유지해 다음 예약도 중단합니다. 운영자가 대상/guard/원장 및 커밋 결과를 확인한 뒤 상태 파일을 명시적으로 정리해야 하며 래퍼가 이 표시를 자동 해제하지 않습니다.

## 배포·복원·롤백 경계

1. V8 backfill 및 16테이블/201컬럼·guard 매핑을 검증합니다. 새 guard-aware 앱과 런타임 guard SELECT/INSERT 권한을 함께 적용합니다. 이전 V7 앱이 동작하는 동안 실제 정리를 허용하지 않습니다.
2. V8 적용 직후 age 암호화 백업·호스트 밖 수신·격리 복원을 검증합니다. 백업 복원기는 V7(16테이블 포함 Flyway/195컬럼)과 V8(17/201)만 정확히 지원하며 DDL/FK/댓글/Flyway·행/체크섬 대조를 완화하지 않습니다. `backup --force`는 명시적 수동 백업의 23시간 대기만 건너뜁니다. 시간 역행·용량·암호화 사전 검사·앱/백업 잠금·덮어쓰기 금지는 그대로이며 예약 작업은 force를 쓰지 않습니다.
3. 호스트 `secrets/retention-guard-jars.txt`를 owner 0600·비심볼릭 파일로 준비해 검증한 실제 guard-aware 앱 JAR SHA-256만 등록합니다. 파일이 있으면 deploy-slack은 대상과 복구 이미지의 실제 JAR 해시를 검사하고 배포 전 및 rollback 때 미등록 이미지를 거부합니다. Git SHA나 이미지 라벨로 대신하지 않습니다. 파일이 없을 때 기존 배포 동작은 유지합니다.
4. 격리 MySQL에서 실제 삭제·재적용 NOOP·과거 발생/결정 키 재사용 차단을 검증하고, 운영에서는 V8 백업/두 격리 복원·최소 권한 native TLS 연결·후보 점검·미만료 대상 SKIPPED/무변경을 확인한 뒤 자동 정리를 검토합니다. 만료 후보가 없는 운영에 검증용 삭제 대상을 만들지 않으며 격리 양성 삭제/재전송 검증을 운영 삭제 증거로 보고하지 않습니다. 실제 삭제 뒤 구버전 V7 앱으로 단순 rollback하면 재사용 차단을 우회할 수 있어 금지합니다. 백업은 자동 삭제하지 않습니다.

## 검증 상태

2026년 12월 9일 교정 소스 `4cfe6b84d19a8527f2dc2f1c9f78233179377512`의 독립 검증에서 **기본 155개·영향 MySQL 11개**, build·maintenance 패키징·V1~V8 validate를 통과했습니다. 실패·오류·건너뜀은 0입니다. MySQL 11개에는 동시 승인·결정 커밋 후 알림의 현재 상태 조회·늦은 정산 회귀가 포함됩니다. SOURCE 뒤 detach+locking find의 현재 읽기를 유지하고 불필요한 추가 refresh를 제거했습니다.

변경 없는 정리 MySQL 14개와 채워진 V7→V8 승격 1개는 최초 독립 검사에서 통과했습니다. 그 최초 검사는 전체 26개 중 상태 영속 회귀 2건이 실패한 결과이며 전체 통과로 합산하지 않습니다. 위 교정본의 11개 재검증과 원래 검사 증거를 구분합니다.

최종 소스 `0e94943f3530ce73e7be6cb8b49f493f52dc8cba`의 [Verify #22](https://github.com/hwaiplay/aegis-triage/actions/runs/48255787713)는 18개 단계를 모두 통과했습니다. 실제 다운로드한 산출물의 JUnit XML을 독립 확인해 기본 **155개·MySQL 133개**, 실패·오류·건너뜀 0과 검증 대상/체크아웃 SHA 일치를 확인했습니다. 이후 운영 적용은 이 소스의 native 검증 이미지를 사용하며 문서 수정과 애플리케이션 코드 변경을 구분합니다.

Docker 컨텍스트는 `**` 뒤 정확한 Dockerfile·앱/관리/JDBC JAR·health 파일 5개만 예외로 둡니다. 디렉터리 예외는 하위 내용을 다시 포함하므로 허용하지 않습니다. [정적 입력 검사](../../deploy/test-docker-context.py)와 별도로 Mac의 native Docker에서 합성 금지 파일 **6개가 모두 제외됨**을 확인했고, 원래 Dockerfile로 이미지를 빌드해 앱/관리/JDBC JAR 3개의 실제 해시가 검증 산출물과 일치함을 확인했습니다. 기존 컨테이너 8개는 그대로였습니다. 이 검사는 앱 시작·DB 접근·비밀 mount 없이 수행했으며 **운영 V8 적용·내용 삭제·예약 활성화 검증은 아닙니다.**

테스트는 정상 그룹/레거시·preview 무변경·NOOP·경계/상한·진행/UNKNOWN/게이트/대표/guard·실제 FK 오류 rollback·commit ACK 유실·잠금 대기·최소 권한·재전송 부활 차단·V7→V8 backfill을 포함합니다. 테스트 정리는 자신이 만든 출처의 guard와 실제 INSERT한 기간 예산 ID만 migrator로 정리하며 운영 정리 계약과 구분합니다.

근거: [MySQL READ COMMITTED 현재 읽기](https://dev.mysql.com/doc/refman/8.4/en/innodb-transaction-isolation-levels.html), [잠금 읽기와 권한](https://dev.mysql.com/doc/refman/8.4/en/innodb-locking-reads.html), [즉시 FK 제약](https://dev.mysql.com/doc/refman/8.4/en/ansi-diff-foreign-keys.html).

## 실제 운영 적용 — 2026년 12월 9일

소스 `0e94943`의 검증된 native 이미지 `sha256:fc8c81930780ae1a232e6917cee0359bb0ef3036b23ef3e6727513cf2b96e8c0`을 사용했습니다. 기존 `issues` 모드 여섯 플래그와 전용 비밀을 보존했고 이지스 앱만 새 이미지로 교체했습니다. 다른 서비스 7개는 그대로였습니다. 새 합성 오류·승인 요청·AI/Slack/GitHub 검증 호출을 보내지 않았습니다.

| 단계 | 실제 결과 | 비공개 실행 증거 |
| --- | --- | --- |
| 도구 갱신·V7 보존 | V7/V8 엄격 복원 지원 도구와 실제 ROOT 배포 진입점을 교체. 추가 V7 암호화 백업을 PC에 수신하고 기존 도구 원본/암호문 보존 | `recover-p1.json` |
| V8 적용·권한 | Flyway 8개 성공·업무 16테이블/201컬럼·기존 DDL 보존. 앱 런타임 guard 권한은 SELECT/INSERT 두 개. 선행 작업/UNKNOWN/게이트 등 12개 점검 수 모두 0 | `migrate-v8.json` |
| 앱 교체·guard 보완 | 새 이미지 healthy·issues 유지. EVENT guard 12개·DECISION guard 1개, 기존 이벤트/결정의 누락·매핑 불일치 0 | `deploy-guarded-app.json`, `catchup-guards.json` |
| V8 백업·호스트 밖 복원 | 새 V8 암호문/manifest를 PC에 수신하고 같은 파일을 새 격리 MySQL 두 개에 순차 복원. 전체 DDL/한글/FK/CHECK·Flyway/체크섬·17테이블/201컬럼 및 두 복원의 행/데이터 체크섬 일치. 기존 암호문 2개와 V7 canonical 보존 | `verify-v8-backup.json` |
| 전용 정리·수동 검증 | TLS 필수 계정의 SELECT 17테이블·DELETE 10테이블·UPDATE 5컬럼만 허용, schema/global 권한 0. guard-aware JAR floor 설치. native TLS scan 0건·미만료 그룹 apply는 SKIPPED/NOT_EXPIRED, 전 17테이블 체크섬/기존 8서비스/기존 설정 무변경 | `prepare-cleanup-role.json` |
| 자동 정리·실제 최초 실행 | enabled=true·매시간 3,600초·RunAtLoad=false로 LaunchAgent 등록. wrapper 수동 최초 실행과 실제 launchd kickstart 실행 모두 SUCCESS/checked_targets=0. launchd runs≥1·종료 0·새 상태 파일과 17테이블 체크섬 보존 확인 | `activate-cleanup.json` |

독립 검증 담당이 별도 읽기 전용 SSH 감사로 V8/guard 매핑·TLS 최소 권한/floor·launchd 최초 0건·백업 3쌍·기존 8컨테이너/여섯 플래그 보존과 남은 소유 잠금/격리 복원 컨테이너 없음을 재확인했습니다. 근거는 Git 제외 `build/verification/retention-operations-review/final-readonly-audit.json`이며 위 운영 실행 담당의 영수증과 구분합니다.

실행 증거는 Git 제외 `build/verification/retention-operations/`의 운영자 전용 파일로 관리합니다. 초기 도구 검사와 공개 코드 파일의 ACL 분류 오류는 안전 중단·실제 상태 확인 후 새 해시의 단계로 보완했습니다. 실패 marker와 원본을 보존했으며 완료한 백업/마이그레이션을 반복 실행하지 않았습니다. 비밀값·이벤트 본문·개인 age 키를 이 문서나 공개 실행 결과에 복사하지 않았습니다.

운영의 고정 도구는 `tools/retention-v1/` 아래 두 스크립트이며, 설정/전용 env/상태 파일/JAR floor는 `secrets/`의 owner 0600 파일입니다. `io.aegis.retention-cleanup` LaunchAgent는 이 고정 도구와 설정만 실행합니다. 초기 검증 뒤 자연스러운 다음 1시간 주기는 아직 관찰하지 않았습니다. Mac과 PC에는 기존 V7 두 개와 새 V8 한 개의 암호문/manifest **총 3쌍**을 보존합니다. 기존 백업 예약의 간격/무강제 실행과 Windows 읽기 전용 수신 권한은 유지했습니다.

자동 정리를 중단하려면 운영자가 `launchctl bootout gui/501/io.aegis.retention-cleanup`으로 해당 예약만 해제하고 전용 설정의 enabled를 false로 원자 변경합니다. `RECHECK_REQUIRED`가 남으면 예약 재등록이나 상태 삭제로 우회하지 않고 대상 커밋/guard/원장을 확인합니다. floor를 제거해 구버전 앱으로 돌아가지 않습니다.

**운영 만료 내용의 실제 삭제는 아직 0건입니다.** 현재 만료 후보가 없어 정상 삭제/재적용/과거 키 차단의 양성 증거는 격리 MySQL/CI 테스트에 있습니다. 운영 복원·구버전 앱 복귀·운영 승인/이슈 생성 검증도 이번 단계에 포함하지 않습니다. 백업은 자동 삭제하지 않으며 개인 age 키는 Windows PC에만 둡니다.

## 후속 정기 실행 관찰 — 2026년 12월 10일 KST

Mac 관찰 시각은 **2026-12-10 00:08:50 KST (`2026-12-09T15:08:50Z`)**, Windows 독립 관찰 시각은 **00:10:34 KST (`2026-12-09T15:10:34Z`)**입니다. 운영 코드·DB·예약 설정을 바꾸거나 작업을 수동 재실행하지 않고 등록 작업의 상태와 기존 백업을 읽기 전용으로 확인했습니다. 위 `0e94943` 소스/`022d457` 운영 기록과 최초 kickstart 검증은 당시 결과로 보존합니다.

| 관찰 대상 | 확인 결과 |
| --- | --- |
| 정기 정리 | launchd runs=6·마지막 종료 0. 최초 kickstart 검증 이후 후속 실행을 포함한 누적 6회이며 최근 상태는 SUCCESS/checked_targets=0. 상태 시각 `2026-12-09T14:30:35Z`(12월 9일 23:30:35 KST) |
| Mac 백업 예약 | runs=12·마지막 종료 0·NOT_DUE. 상태 시각 `2026-12-09T15:08:31Z`(12월 10일 00:08:31 KST), 마지막 실제 백업 성공 `2026-12-09T09:20:23Z`(12월 9일 18:20:23 KST) 유지 |
| 기존 파일·앱 | 암호문/manifest 3쌍과 해시 확인. 이지스 앱은 기존 `fc8c819…` 이미지로 healthy 유지 |
| Windows 예약의 후속 실행 | 시간별/로그인 예약 구성·enabled/Ready. 최근 실행 `2026-12-09T14:13:19Z`(12월 9일 23:13:19 KST)의 종료 0. 다음 예정 `2026-12-09T15:13:18Z`(12월 10일 00:13:18 KST) |
| Windows 기존 파일 수신 확인 | CURRENT·copied=0·3쌍. 상태 시각 `2026-12-09T14:13:27Z`(12월 9일 23:13:27 KST), 실제 수신 last_success는 `2026-12-09T09:20:47Z`(18:20:47 KST) 유지. 세 암호문의 크기/해시/형식·개인 ACL 및 Mac manifest와의 일치 확인 |

누적 runs와 최근 종료/상태 파일을 확인한 결과이며 실행별 이력이 없으므로 중간의 모든 실행이 성공했다고 단정하지 않습니다. Windows 스케줄러 이벤트 로그를 이용할 수 없어 최근 후속 실행을 특정 시간별/로그인 trigger에 귀속하지 않습니다. 이번 관찰 중 작업·pull·restore의 수동 실행이나 kickstart는 하지 않았습니다.

관찰 당시 마지막 실제 V8 백업 이후 약 5시간 48분이 지나 23시간 대기 기준에 아직 이르지 않았습니다. 기준 도달 시각은 2026-12-10 17:20:23 KST(`2026-12-10T08:20:23Z`)이며 그 이후의 정기 점검에서 새 백업 생성 여부를 확인해야 합니다. 정확한 작업 실행 시각은 보장하지 않습니다. NOT_DUE는 정상 간격 방어의 결과이며 다음 새 백업 생성이나 새 파일 자동 수신을 증명하지 않습니다. 정기 정리의 최근 후보도 0건이므로 운영 만료 내용의 실제 삭제는 여전히 관찰하지 않았습니다. 근거는 Git 제외 `build/verification/operational-observation/mac-observation.json`과 독립 검증 담당의 `build/verification/operational-observation-review/windows-observation.json`입니다.

## 교정본 재배포와 후속 점검 — 2026년 12월 10일 KST

소스 `3cd88de2d5ad6c53e69dc5923cf15cba3f4db712`의 독립 검증과 [Verify #24](https://github.com/hwaiplay/aegis-triage/actions/runs/48347579519) 성공 후 Mac mini의 이지스 앱을 교체했습니다. 이번 교정은 신규 AI 제안의 안전한 텍스트 검증, 기존 제안의 조회·반려/승인 차단 경계, 외부 HTTP 제한 본문 처리 공통화와 격리 복원 준비 대기의 중단 전파입니다. 새 기능·스키마·운영 모드를 추가하지 않았습니다.

| 적용·확인 항목 | 실제 결과 |
| --- | --- |
| 소스 검증 | 로컬 독립 실행의 기본 테스트 163개·실제 MySQL 통합 테스트 136개 및 build 성공. 원격 Verify #24도 18개 단계 모두 성공. 격리 복원 중단 경계와 세 외부 제공자의 제한 본문 처리 회귀 포함. 로컬 세부 증거는 `build/verification/project-fixes-review/FINAL_REVIEW.json` |
| native 이미지 | ARM64 이미지 `sha256:1052bb9bfdbba0c09ddacb1eff1e3e0f34e05e60805a2061bfb79cb8899a9c6c`. 앱 JAR SHA-256 `5496446afb8b8f6396576b095a0c07d1b98a37035adb855a777ed4e6b3dd3d90`, 관리/JDBC JAR는 이전과 동일. 허용 컨텍스트 5개 파일과 제어용 `.dockerignore`만 전달했고 금지 파일 6개 제외·이미지 안 3개 JAR 일치 확인 |
| 앱·운영 보존 | 기존 `deploy-slack.sh`의 명시적 `issues` 진입점으로 앱만 교체, healthy 확인. 기존 여섯 플래그·비밀·다른 서비스 7개 보존. 배포 전후 Flyway 포함 17테이블의 전체 DDL·행 수·데이터 체크섬 동일, V8 유지 |
| 고정 도구 3곳 | `production-backups.py`를 Mac `deploy/`·`tools/retention-v1/` 및 Windows `secrets/backup-tools/maintenance-v1/`에 원자 교체. utility SHA-256 `dce53203e6645e8e846ec5dab12e1f1ed02d3eee142a1c75798831ad8687087c`, 소유자 전용 권한·기존 원본/암호문 보존 |
| 정리 핀·복구 하한 | 정리 설정의 이미지 ID와 앱 JAR 핀만 새 값으로 갱신, 관리/JDBC·기존 V8 복구점·전용 정리 권한 보존. guard JAR floor에 새 앱 해시를 추가하고 기존 guard-aware 앱 해시를 유지. floor 제거·V7 복귀 없음 |
| 예약 복원 | Mac 정리/백업 두 agent를 idle 상태에서 잠시 해제하고 기존 plist 그대로 복원. Windows 수신 task는 고정 도구 교체 때만 잠시 중단한 뒤 즉시 복원. 신규 kickstart·수동 pull·강제 백업·내용 정리는 하지 않음 |

새 합성 장애·실제 AI/Slack/GitHub 테스트 호출·사람의 승인 요청을 보내지 않았습니다. 기존 entrypoint의 이미지 복구 계약과 별개로 도구·설정·floor·앱 환경 원본은 운영자 전용 이력에 보존했으며, 결과가 불명확하면 자동 재실행하지 않고 소유 상태와 실제 앱/원장을 먼저 확인합니다. 배포 실행 증거는 Git 제외 `build/verification/fix-release/deployment/`의 `inventory.json`, `native.json`, `prepare.json`, `deploy.json`, `resume.json`입니다. 비밀값과 비밀 파일의 fingerprint는 공개 보고에 포함하지 않았습니다.

배포 담당과 별도인 검증자가 **2026-12-10 01:31 KST**에 읽기 전용으로 다시 확인했습니다. 독립 영수증은 Git 제외 `build/verification/fix-release-review/post-readonly-audit.json`이며 판정은 `PASS_INDEPENDENT_READ_ONLY_RELEASE_AUDIT`입니다.

| 후속 점검 | 확인 결과 |
| --- | --- |
| 앱·권한·원장 | 이미지 안 JAR 3개·V8·17테이블 DDL/행 수/체크섬 보존, guard 누락/매핑 불일치 0. 무인증 조회 401·운영자 조회 200·업무 포트의 관리 경로 404. 미처리/진행/UNKNOWN/게이트 등 12개 점검 수 모두 0 |
| 기존 외부 처리·비용 | 기존 AI 시도 CONFIRMED 2건·Slack SENT 6건·GitHub 실행 SUCCEEDED 1건 보존. 앱 DB의 월 사용액 원장 `$0.00043650`·예약액 0 유지. 제공자 계정 Billing의 총액이나 새 외부 호출의 검증 결과가 아님 |
| 정리 예약 | 재등록 전 runs=7·최근 종료 0을 확인했고, 재등록 후 runs=0·아직 새 종료 코드는 없음. 과거 SUCCESS/checked_targets=0 상태는 보존되었으며 교정본의 다음 자연 주기 성공으로 보고하지 않음 |
| Mac 백업 예약 | 원래 RunAtLoad에 따른 재등록 후 실행 runs=1·종료 0/NOT_DUE. 마지막 실제 백업 성공은 `2026-12-09T09:20:23Z`, 기존 암호문/manifest 3쌍 유지 |
| Windows 수신 예약 | enabled/Ready·최근 종료 0·IgnoreNew·10분 상한 유지. 최근 `2026-12-09T16:13Z` 수신 확인은 CURRENT/copied=0·기존 3쌍이며 실제 수신 last_success `2026-12-09T09:20:47Z` 보존. 수동 task 실행/pull 없음 |

이번 재배포는 새 23시간 백업 주기나 만료 내용 삭제의 양성 검증을 추가하지 않습니다. 다음 새 백업이 가능한 기준 시각은 위 17:20:23 KST이며, 이후 정상 예약에서 생성된 새 파일과 Windows의 실제 수신 시각을 구분해 확인해야 합니다. 정리의 48시간 조건은 Mac 백업 신선도만 검사하므로 PC의 연속 수신 보장으로 해석하지 않습니다. 개인 age 키의 단일 PC 보관과 전체 재해복구 미완료 한계도 유지합니다.

## 새 정기 백업·PC 수신·두 격리 복원 — 2026년 12월 10일 KST

위 01:31 KST 재배포 직후의 runs=0·NOT_DUE·기존 3쌍은 당시 기록으로 보존합니다. 이후 원래 예약의 자연 실행에서 새 암호문 생성과 Windows의 실제 수신을 확인하고, 그 파일의 격리 복원만 별도 수동 검증했습니다. 새 백업·pull·정리의 수동 실행이나 예약 변경으로 주기 성공을 만들지 않았습니다.

| 관찰·검증 | 실제 결과 |
| --- | --- |
| 교정본 정기 정리 | 18:14 KST 읽기 전용 관찰에서 재등록 후 runs=16·최근 종료 0·SUCCESS/checked_targets=0. 관찰 시점의 최근 상태이며 중간 모든 실행의 성공이나 실제 만료 삭제를 증명하지 않음 |
| Mac 새 정기 백업 | 17:31:14 KST(`2026-12-10T08:31:14Z`) SUCCESS. 이전 백업 이후 23시간 기준을 지난 정기 실행에서 생성. 백업 agent runs=17·최근 종료 0 |
| Windows 실제 수신 | 18:13:52 KST(`2026-12-10T09:13:52Z`) SUCCESS/copied=1·last_success 갱신. 최근 task 실행 18:13:19 KST·종료 0. Mac/PC 완성 쌍 4개 일치·기존 3쌍 보존, 암호문별 크기/SHA-256·개인 권한 확인. 특정 scheduler trigger 이벤트 귀속은 미확인 |
| 새 파일 식별 | `aegis-prod-20261210T083114Z-032bbdf4f3554a3889e27b78c1cb9c5f.sql.age`, 95,463바이트, SHA-256 `60c5bfc01ea11ebc0f4c311aba4bc6da8c7e97888ab75e6966a42588c5c52632` |
| 새 파일 격리 복원 | 고정 utility `dce53203…`의 restore CLI 1회가 새 MySQL 8.4.11 두 개에 순차 복원. 새 파일의 상태는 18:26:31 KST fresh SUCCESS, 보존 검사까지 포함한 실행 wrapper는 18:26:58 KST 종료 0. 기존 private V8 canonical과 Flyway V1~V8/체크섬/success·17테이블/업무 201컬럼·전체 DDL/한글/FK/CHECK/인덱스 일치, 두 복원의 전체 DDL·행 수·데이터 체크섬 일치 |
| 보존·격리 | 기존 8개 서비스의 ID/이미지/시작 시각/재시작/상태·복원용 설정/키/canonical·암호문 4쌍 보존. 소유 격리 복원 컨테이너 0·PC 백업 잠금 0. network none·포트/운영 볼륨/운영 비밀 없음·tmpfs 512 MiB·메모리 768 MiB/CPU 1/PID 256 경계 유지 |

정기 생성/수신의 읽기 전용 관찰 증거는 Git 제외 `build/verification/natural-backup-review/after-pc-cycle/observation.json`, 새 파일의 실제 복원 영수증은 `build/verification/natural-backup-restore/restore.json`입니다. 실행 대상은 문서 커밋 `5d952db` 당시의 변경 없는 고정 utility이며 새 제품 코드·스키마·프로필·권한은 추가하지 않았습니다. 개인 age 키는 Windows에 남았고 전체 인증 복호화 성공 뒤에만 제한 메모리의 평문 SQL을 SSH stdin으로 격리 DB에 전달했습니다. 평문 SQL 파일·운영 복원·운영 앱 재시작·새 AI/Slack/GitHub 호출은 없었습니다. 복원 데이터가 현재 실운영 데이터와 같다고 요구하지 않고 같은 백업의 두 복원을 비교했습니다.

별도 검증자가 추가 복원 없이 18:28:07 KST 읽기 전용 사후 감사를 수행해 새 파일의 fresh SUCCESS·V8/17테이블/201컬럼·두 복원 일치 증거·4쌍/개인 입력/기존 8서비스 보존·소유 컨테이너/잠금 0을 재확인했습니다. 독립 판정은 `APPROVE_EXACT_NATURAL_BACKUP_ISOLATED_RESTORE_RESULT`이며 영수증은 Git 제외 `build/verification/natural-backup-restore-review/post-readonly.json`입니다. 업무 데이터 snapshot hash나 비밀 파일 fingerprint는 공개하지 않았습니다.

핵심 기능·허용 운영 연동과 정기 백업/PC 수신/호스트 밖 두 격리 복원까지의 **1차 MVP 검증 범위는 완료**했습니다. 실제 만료 내용 삭제·지속 부하·공개 배포/CD·계정/비밀/호스트 설정을 포함한 전체 재해복구는 미검증입니다. 매 주기 성공·호스트 중단 중의 항상 24시간 RPO·PC의 연속 수신을 보장하지 않으며 개인키 단일 PC 보관과 백업 자동 삭제 금지 기준은 유지합니다.

## 한국어 생성 앱 배포 — 2026년 12월 11일

소스 `7f73658d04c2032c72f005c7436395cef11e400c`의 `triage-v2-ko` 앱을 기존 V8·`issues`에 적용했습니다. 독립 로컬 기본 164개·build·통합 테스트 컴파일과 [Verify #31](https://github.com/hwaiplay/aegis-triage/actions/runs/48755596125)의 기본 164개·MySQL 136개·build·마이그레이션이 모두 통과했습니다. 한국어 지시·영어 호환·이전 snapshot 복구의 구현/검증은 [14 기록](14-task-3c-analysis.md#한국어-생성-지시--2026년-12월-11일)을 따릅니다.

| 적용·보존 | 실제 결과 |
| --- | --- |
| 불변 이미지/JAR | ARM64 이미지 `sha256:80540f0fefc00eafdfd85b6e4bc3b3351c4ffd21cb20551b186ae34977a8336a`, 앱 JAR `3c5f2050a620f18fb2e52f45b908f3f86a3946d62120772eb1dbd30350aa2295`. 이미지 안 앱/관리/JDBC JAR를 직접 대조했고 관리/JDBC는 이전 값 보존 |
| 앱과 DB | 기존 명시적 `issues` 진입점으로 앱만 교체해 healthy 확인. 여섯 플래그·다른 서비스 7개·V8/Flyway 포함 17테이블/업무 201컬럼·배포 전후 DDL/행 수/데이터 체크섬 보존, guard 누락/매핑 불일치 0 |
| 복구 하한·정리 핀 | 기존 guard-aware floor 2개를 보존하고 새 앱 해시를 추가해 3개. 정리 설정은 `image_id`·`app_jar_sha256` 두 키만 갱신하고 원본 보존 |
| 기존 예약 | idle 상태에서 잠시 해제한 Mac 정리/백업의 원본 plist 2개 복원. 재등록 직후 정리 runs=0·아직 종료 코드 없음, 백업 runs=1·종료 0/NOT_DUE. 수동 kickstart·강제 백업·새 백업 생성·내용 삭제 없음 |

최초 준비는 호스트 기본 Compose의 원시 해시가 저장소와 달라 변경 전에 안전 중단했습니다. 저장소에 추가된 실행 기본 off 한 줄이 과거 호스트 기본본에는 없었고, `issues` override의 실행 true는 유지되었습니다. 읽기 전용 대조로 확인한 정확한 과거 기본본을 별도 해시로 고정한 뒤 재개했으며, 호스트 Compose를 덮어쓰거나 비교 조건을 제거하지 않았습니다. 앱·정리 설정·floor 원본도 보존했습니다.

독립 읽기 전용 배포 점검은 `APPROVE_APP_ROLLOUT_RESULT`로 위 이미지/JAR·DB/다른 서비스·floor/정리 핀·예약 복원·잠금 부재를 확인했습니다. 근거는 Git 제외 `build/verification/korean-review/POST_ROLLOUT_READONLY_REVIEW.json`이며 실행 영수증은 `build/verification/korean-deployment/`의 `deploy.json`, `resume.json`입니다. 이 배포 점검 자체의 제공자 호출은 0입니다. 이후 별도로 허용한 [한국어 실제 AI/Slack 1사례](31-operations-runbook.md#7-한국어-생성과-실제-slack--2026년-12월-11일)는 신규 대표 1건이며 승인 API·GitHub 실행은 하지 않았습니다.

기존 백업/개인키·48시간 신선도 조건·만료 삭제 미관찰·전체 DR 미검증 한계는 유지합니다. 이번 예약 재등록과 NOT_DUE를 새 정기 백업·PC 수신·두 격리 복원의 성공으로 보고하지 않습니다.
