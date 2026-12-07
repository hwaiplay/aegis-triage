# Mac mini 전용 DB 운영과 검증

이 문서는 기존 **개발/테스트 MySQL과 V2**의 역사 기록입니다. 이후 별도 운영 MySQL·V1~V6·TLS·백업/복원 준비와 실제 적용 상태는 [20 운영 DB 1단계](20-production-database.md)를 따릅니다. 아래의 운영 DB 미생성/백업 미수행 문구는 각 검증 당시 범위입니다.

확인일: 2026년 12월 6일. 물리 DB 생성에 이어 Task 2a의 Entity/Repository·Spring/JPA 저장 검증과 Flyway 기준선 편입을 완료했습니다. 구현·명령·검증 결과는 [Task 2a 저장 구현](08-task-2a-persistence.md)을 따릅니다. 현재 Task 2b 접수/조회·Task 2c V2 지문 집계까지 검증했습니다. 아래 V1 수치는 당시 기록이며 최신 변경은 마지막 V2 절을 따릅니다.

이 문서의 영구 개발/테스트 DB 적용 기준은 V2입니다. 이후 애플리케이션의 V3 분석/비용 스키마와 일회용 격리 검증은 [Task 3c](14-task-3c-analysis.md)를 따릅니다. 임시 스키마의 테스트 성공을 기존 두 DB에 V3·새 권한을 적용한 것으로 기록하지 않습니다.

## 생성한 자원

| 대상 | 실제 구성 |
| --- | --- |
| 호스트 작업 루트 | Mac mini의 ~/aegis-triage |
| Compose | 루트 compose.infra.yml, 프로젝트 aegis-triage-infra |
| 컨테이너 / 네트워크 / 볼륨 | aegis-triage-mysql / aegis-triage-infra / aegis-triage-mysql-data |
| MySQL | 8.4.11, 사전 캐시된 공식 이미지 다이제스트 고정. 최신 버전이라는 의미는 아님 |
| 이미지 다이제스트 | sha256:85b9bf2e29cf836ecb8c2a15a935d4ba0c606631dff1dd79531a11983c638f2a |
| DB / 런타임 계정 | aegis_triage_dev / aegis_dev, aegis_triage_test / aegis_test |
| 스키마 변경 계정 | aegis_dev_migrator / aegis_test_migrator. 자기 DB 범위의 DDL/DML만 허용 |
| DB 관리 포트 | Mac mini의 127.0.0.1:13306 → 컨테이너 3306 |
| 문자 / 일시 / 이름 | InnoDB, utf8mb4, UTC +00:00, DATETIME(6), lower_case_table_names=0 |
| 자원 / 로그 | 메모리 768 MiB, CPU 1, 버퍼 풀 128 MiB, 연결 40개, 로그 10 MiB × 3 |
| 테이블 명세 | [Google 스프레드시트](https://docs.google.com/spreadsheets/d/1Er3NLF9nEoH5pnN64bS_woVgkbQTWoC7F4RCZgc3LGg/edit) |

사다리의 MySQL·계정·네트워크·볼륨·포트·전역 설정을 변경하지 않았습니다. 기존 사다리 앱/MySQL의 재시작 횟수 0과 기존 기동 시각 유지, 실행 중 상태를 확인했습니다. 새 이미지 내려받기나 기존 MySQL 업그레이드는 하지 않았습니다.

개발/테스트 DB와 계정은 분리했지만 하나의 이지스 MySQL 프로세스와 볼륨을 공유합니다. 운영 DB·애플리케이션 컨테이너·공개 웹훅·CI/CD·Tailnet Serve 경로는 아직 만들지 않았습니다. 운영 배포 전에 운영 DB/계정과 백업·격리 수준을 따로 결정합니다.

## 적용한 테이블과 변경 파일

[적용 SQL](../../apps/server/src/main/resources/db/migration/V1__create_triage_intake_tables.sql)을 양쪽 빈 DB에 같은 내용으로 수동 적용했습니다. 이후 실제 구조를 신규 V1과 대조해 Flyway 12.4.0 버전 1 기준선으로 편입했습니다. 별도 관리 도구만 Flyway를 실행하며 서버 자동 실행은 없습니다. ddl-auto=validate는 그대로이며 JPA가 이 테이블을 생성한 것이 아닙니다.

| 테이블 | 컬럼 수 | 용도 |
| --- | --- | --- |
| TM_TRIAGE_SOURCE | 12 | 출처·키 해시·연동 제어 |
| CT_TRIAGE_EVENT | 17 | 마스킹 완료 이벤트·상태·보관 하한 |
| TH_TRIAGE_EVENT_STATE | 10 | 버전별 상태 전이 감사 |

업무 테이블 3개는 DB당 39개 컬럼, PK 3개·업무 유일 제약 5개·FK 2개·CHECK 12개·일반 조회 인덱스 2개를 확인했습니다. PK/유일 인덱스를 포함한 인덱스는 DB당 10개입니다. MySQL은 DDL의 PK_<테이블> 선언을 메타데이터에서 PRIMARY로 표시합니다. 명명 규칙을 우회하려고 중복 유일키를 추가하지 않습니다.

TRIAGE_FINGERPRINT_SN과 TRIAGE_ACTION_DECISION_SN은 후속 연결용 NULL 컬럼만 존재합니다. 대상 테이블/FK는 Task 2c/5a에서 추가합니다. 나머지 6개 테이블을 먼저 생성하지 않았습니다. 추가 CHECK인 KEY_VERSION·ORIGIN·ACTOR는 이미 설계한 허용값을 강제합니다.

적용 SQL SHA-256: 5b592835fa30073e4c2bb4a26b32444a1f768e3aaf905680799822cd6b333814

이 V1은 적용된 파일이므로 수정·재실행하지 않습니다. 변경은 V2 이후 파일로 추가합니다. MySQL DDL은 전체 자동 롤백되지 않으므로 실패하면 대상 DB의 실제 테이블·컬럼·제약과 파일 해시를 먼저 대조하고 후속 복구 변경을 준비합니다. 기존 테이블을 DROP하거나 데이터/볼륨을 지워 초기화하지 않습니다.

새 격리 DB에서 V1 신규 적용·실제 스키마 대조를 수행한 뒤 기존 개발/테스트 DB를 버전 1 기준선에 편입했습니다. 공식 flyway_schema_history 테이블 1개·10개 컬럼이 각 DB에 추가됐으며 업무 테이블은 여전히 3개입니다. [편입 절차](08-task-2a-persistence.md#flyway-명령과-기존-v1-편입)를 따르고 baseline-on-migrate로 임의의 비어 있지 않은 DB를 자동 승인하지 않습니다.

## 비밀과 권한

랜덤 비밀번호는 Mac mini의 ~/aegis-triage/secrets 아래 운영 계정 전용 파일로 보관했습니다. 디렉터리 0700, 파일 0600이며 Git·README·시트·명령 인자에 비밀번호를 기록하지 않습니다. Compose는 공식 이미지의 MYSQL_ROOT_PASSWORD_FILE과 제한된 client 옵션 파일을 파일 secret으로 주입합니다. [MySQL 공식 이미지](https://hub.docker.com/_/mysql), [Compose secrets](https://docs.docker.com/reference/compose-file/secrets/)

- db-dev.env / db-test.env: AEGIS_DB_URL·AEGIS_DB_USERNAME·AEGIS_DB_PASSWORD의 실행 계정 설정.
- db-dev-migration.env / db-test-migration.env: 별도 스키마 변경 계정 설정.
- root 설정은 컨테이너 초기 관리/상태 확인용입니다. 애플리케이션에 주입하지 않습니다.
- 런타임은 출처·이벤트·지문 그룹 SELECT/INSERT/UPDATE, 상태 이력 SELECT/INSERT만 허용합니다. 이력 UPDATE/DELETE와 DDL은 거부됩니다. 만료 정리 계정/배치는 아직 없습니다.
- 환경 파일을 출력하거나 셸로 무조건 source하지 않습니다. 향후 실행 도구에서 env 파일로 읽고 JDBC URL의 &를 명령으로 재해석하지 않게 합니다.
- 수집 출처 행·실제 Webhook 키·운영자 토큰·사다리 원본 데이터는 등록하지 않았습니다.

## 접근과 상태 확인

Windows에서 Tailnet과 기존 SSH 인증을 이용해 관리하려면 아래 터널을 별도 터미널에서 유지합니다. 로컬 13306을 이미 사용한다면 왼쪽 포트만 바꾸고 클라이언트 접속 포트도 맞춥니다.

```powershell
ssh -i "$env:USERPROFILE\.ssh\sadari_mac_ed25519" -N -L 13306:127.0.0.1:13306 -o ExitOnForwardFailure=yes myhomeserver@100.88.113.1
```

기존 SSH 인증 키는 호스트 접근 수단이며 사다리 DB 계정/비밀번호를 복사한 것이 아닙니다. 호스트 키 검증을 끄지 않습니다. DB는 직접 인터넷/Tailnet에 게시하지 않고 SSH 터널 안에서 접근합니다. 이 명령은 사용 방법이며 이번 작업에서 Windows 포트 포워더를 상시 설치하지 않았습니다.

Mac mini의 전용 작업 루트에서 다음 상태 확인을 사용할 수 있습니다.

```sh
cd ~/aegis-triage
export PATH="/Applications/Docker.app/Contents/Resources/bin:$PATH"
export DOCKER_CLI_PLUGIN_EXTRA_DIRS="/Applications/Docker.app/Contents/Resources/cli-plugins"
docker compose -f compose.infra.yml ps
docker compose -f compose.infra.yml config --quiet
docker exec aegis-triage-mysql mysql --defaults-extra-file=/run/secrets/mysql-root-client.cnf --batch -e "SELECT VERSION(), @@global.time_zone; SHOW TABLES FROM aegis_triage_dev; SHOW TABLES FROM aegis_triage_test;"
```

마지막 명령은 관리자가 수행하는 메타데이터 확인입니다. 실제 앱 연결에는 전용 런타임 계정을 사용합니다. 앱은 기존 local/db 프로필을 유지하며 둘을 동시에 활성화하지 않습니다. 컨테이너 앱 도입 시에는 Docker DNS의 mysql:3306 주소를 별도로 주입하고, 컨테이너 안의 localhost나 관리 터널 주소를 쓰지 않습니다.

## 검증 결과와 남은 작업

2026-12-06 07:33:49 UTC에 테스트 DB의 합성 데이터로 29개 점검을 완료했습니다.

- 두 DB의 스키마·컬럼·키·CHECK 메타데이터 동일, DB당 3개 테이블.
- 실제 커밋 후 조회, 롤백 후 이벤트 부재, 한글·이모지·UTC 마이크로초 왕복.
- 중복 출처/이벤트 ID·잘못된 FK·상태·HTTP 코드·필수 NULL·JSON·버전·처리 주체 거부.
- 최초 이력과 허용된 6개 후속 상태 전이 수용, 종료 상태 되돌리기·NULL 우회·중복 이력 버전 거부.
- 런타임 이력 변경/삭제·DDL 거부, 개발 계정의 테스트 DB 접근 거부, 출처의 참조 중 삭제 거부.
- 검증 후 합성 행 정리, 양쪽 업무 테이블 모두 0행.
- 추가로 두 마이그레이션 계정의 TCP 접속·테이블 조회, Mac mini loopback:13306 연결, 컨테이너 healthy·loopback 게시 확인.

시트는 실제 INFORMATION_SCHEMA 결과를 기반으로 작성했고 Google Sheets 변환 뒤 39개 컬럼을 원본과 대조했습니다. 시트는 생성 시점 스냅샷이며 스키마를 변경하면 SQL 변경 이력과 함께 갱신합니다. 비밀번호나 실제 이벤트 본문을 시트에 추가하지 않습니다.

추가 작업에서 Entity/Repository·Hibernate validate·Spring db 프로필 연결·JPA 실제 커밋/롤백·JSON/UTC 마이크로초 왕복·버전 충돌·이력 권한 검증을 완료했습니다. 기본 테스트 3개·MySQL 통합 테스트 6개와 build가 통과했고 합성 행/임시 DB를 정리했습니다. Task 2a는 완료이며 상세 결과는 [저장 구현 기록](08-task-2a-persistence.md)을 따릅니다. 인증/마스킹·수신/중복/승인 업무 트랜잭션과 동시성·30일 정리·백업/복원·운영 배포는 아직입니다. DB CHECK는 한 이력 행의 허용 전이만 검사하며 후속 상태 전이 서비스의 구현/검증을 대신하지 않습니다.

## Task 2c V2 적용 결과

2026년 12월 6일, 격리 스키마의 V1 신규→V2 적용과 합성 V1 행/이력 보존 승격을 검증한 뒤 aegis_triage_dev·aegis_triage_test에 별도 마이그레이션 계정으로 V2를 적용했습니다. 양쪽 Flyway 이력은 1/BASELINE/success=1, 2/SQL/success=1이며 dbValidate가 통과했습니다. V1 파일/기준선을 수정하거나 재적용하지 않았습니다.

- TB_TRIAGE_FINGERPRINT 12개 컬럼과 복합 FK·활성 조회/보관 인덱스·CHECK를 추가해 업무 테이블은 4개·51개 컬럼입니다. 공식 flyway_schema_history는 별도입니다.
- 신규 V1+V2 스키마와 양쪽 DB의 업무 테이블 4개 SHOW CREATE TABLE을 대조해 AUTO_INCREMENT 현재 순번 외 동일함을 확인했습니다. 적용 전 양쪽 이벤트는 0행이었으며 원본 업무 데이터/사다리 DB는 변경하지 않았습니다.
- 각 앱 계정에 해당 DB의 지문 그룹 SELECT/INSERT/UPDATE만 추가했습니다. 상태 이력 수정/삭제·업무 DELETE·DDL은 계속 금지하며 스키마 변경 계정과 분리합니다.
- 실제 MySQL 통합 테스트 32개·기본 테스트 26개·build가 통과했습니다. 테스트 소유 임시 스키마 2개·권한·SSH 터널은 정리했습니다.
- 기존 Google 스프레드시트는 V1 당시 3개/39개 컬럼 기록입니다. 현재 V2/51개 컬럼의 기준은 [SQL](../../apps/server/src/main/resources/db/migration/V2__add_fingerprint_cooldown_groups.sql)·[Task 2c 기록](10-task-2c-fingerprint.md)입니다.

앱 배포·실제 운영 키/사다리 수집기·공개 경로·AI/Slack/승인·삭제 배치·백업/복원은 진행하지 않았습니다. MySQL DDL 부분 실패 시 실제 메타데이터와 Flyway 이력을 확인해 전진 복구를 준비하며 테이블/볼륨 초기화를 하지 않습니다.
