# Mac mini 운영 DB 1단계

확인일: 2026년 12월 7일 UTC

운영 MySQL을 기존 개발/테스트 및 사다리 자원과 분리하고 V1~V6·TLS·최소 권한·수동 백업과 호스트 밖 복사본의 격리 복원을 확인했습니다. 실제 확인 범위와 남은 운영 과제는 아래 검증 기록을 따릅니다. 앱 상시 배포·실제 수집·공개 경로·Task 5b~5c는 이 단계에 포함하지 않습니다. [19 앱 배포 준비](19-app-deployment.md)와 [07 개발/테스트 DB 기록](07-mac-mini-database.md)을 함께 확인합니다.

2026년 12월 8일 이후 이 운영 DB에 연결하는 앱의 실제 적용·검증은 [21 앱 실제 배포](21-app-deployment.md)를 따릅니다. 아래는 12월 7일 운영 DB 단계의 기록이며 앱 배포 결과를 소급 반영하지 않습니다.

## 전용 자원과 비밀

| 대상 | 운영 DB 계약 |
| --- | --- |
| 실행 루트 / Compose | Mac mini `~/aegis-triage`, [compose.prod-db.yml](../../compose.prod-db.yml), 프로젝트 `aegis-triage-prod-infra` |
| 컨테이너 / 네트워크 / 볼륨 | `aegis-triage-mysql-prod` / `aegis-triage-prod-infra` / `aegis-triage-prod-mysql-data` |
| 관리 포트 | `127.0.0.1:13307 → 3306`. 직접 인터넷/Tailnet 게시 없음 |
| 이미지 | `mysql:8.4.11@sha256:85b9bf2e29cf836ecb8c2a15a935d4ba0c606631dff1dd79531a11983c638f2a`, 캐시된 공식 ARM64 이미지. 최신 버전/다른 아키텍처 실행 보장이 아님 |
| DB / 계정 | `aegis_triage_prod`, runtime `aegis_prod`, migrator `aegis_prod_migrator`, 백업 `aegis_prod_backup@127.0.0.1` |
| 문자 / 시각 / 이름 | InnoDB·utf8mb4·`+00:00`·DATETIME(6)·`lower_case_table_names=0` |
| 자원 / 로그 | 메모리 768 MiB·CPU 1·버퍼 풀 128 MiB·최대 연결 40·패킷 1 MiB·mysqlx off·로그 10 MiB × 3 |
| 연결 보호 | `require_secure_transport=ON`, `skip-name-resolve=ON`, 전용 CA/서버 인증서, SAN `aegis-triage-mysql-prod` 및 `127.0.0.1` |

기존 `compose.infra.yml`·13306·개발/테스트 V2는 유지합니다. 운영 DB는 새 볼륨에 V1~V6를 신규 적용하며 기존 DB를 복사하거나 baseline하지 않습니다. 같은 물리 호스트/Docker VM이므로 호스트 장애와 메모리/디스크 경합은 공유합니다.

호스트의 `secrets/production`은 운영자 소유 0700, 비밀/관리 파일은 0600으로 보관하고 Git·이미지·명령 인자·출력에 비밀을 넣지 않습니다. 앱 UID가 읽을 공개 CA 전용 PKCS12만 0444를 허용합니다.

| 파일 | 용도와 전달 범위 |
| --- | --- |
| `mysql-root-password` | 공식 이미지의 최초 초기화. 앱에는 전달하지 않음 |
| `mysql-root-client.cnf` | 전용 MySQL 컨테이너의 로컬 관리/상태 확인 |
| `mysql-backup-client.cnf` | 백업 계정 전용. TCP `127.0.0.1`, VERIFY_IDENTITY, CA `/run/aegis-tls/ca.pem` |
| `ca.pem`, `server-cert.pem` | 전용 CA 공개 인증서와 서버 공개 인증서 |
| `server-key.pem` | 서버 개인키. MySQL 컨테이너만 마운트 |

CA 서명 개인키와 runtime/migrator의 비밀 설정도 전용 비공개 파일로 분리하며 앱/DB Compose에 불필요하게 마운트하지 않습니다. 앱에는 CA 공개 인증서만 담은 별도 PKCS12와 runtime 설정만 전달합니다. 준비한 `mysql-truststore.p12`는 passwordless PKCS12의 trustedCertEntry 1개이며 PrivateKeyEntry가 없습니다. 앱의 필수 truststore 비밀번호 설정 계약은 유지하며 실제 앱 적용은 별도입니다. CA와 서버 인증서의 만료·SAN·신뢰 지문을 배포 전에 확인하고 교체 시 새 파일 권한과 재시작 후 TLS를 다시 검증합니다.

파일형 Compose secret의 UID/mode가 macOS 바인드 마운트에 적용된다고 가정하지 않습니다. [시작 스크립트](../../deploy/mysql-prod-entrypoint.sh)는 공식 이미지의 root 시작 단계에서 인증서를 1 MiB tmpfs `/run/aegis-tls`로 복사합니다. 디렉터리는 mysql 소유 0700, 개인키는 mysql 소유 0400이며 확인한 이미지의 mysql UID/GID는 999입니다. 이후 공식 entrypoint가 초기화·권한 하향을 담당합니다. 스크립트는 업무 DDL/계정 생성/마이그레이션을 수행하지 않습니다.

## 생성·마이그레이션·권한 확인 순서

Mac mini의 위 실행 루트에서 수행합니다. Docker CLI 경로는 [07 기록](07-mac-mini-database.md)의 호스트 설정을 따릅니다.

1. 정확한 컨테이너/프로젝트/네트워크/볼륨·13307의 부재와 디스크/메모리를 확인합니다. 기존 서비스의 실행 상태·최초 시작 시각·재시작 횟수와 dev/test V2 상태를 기록합니다. 이름 충돌이나 기존 prod 데이터가 있으면 신규 초기화를 중단하고 실물을 확인합니다.
2. 전용 비밀·SAN 인증서와 root 관리 파일을 준비하고 파일 내용은 출력하지 않습니다. 새 MySQL만 시작합니다.

```sh
docker compose -f compose.prod-db.yml config --quiet
docker compose -f compose.prod-db.yml up -d --wait --wait-timeout 180 mysql
docker compose -f compose.prod-db.yml ps
```

3. root 관리 연결로 **새 운영 스키마와 전용 계정만** 생성합니다. runtime/migrator는 TLS를 요구하고, migrator는 자기 스키마의 필요한 DDL/DML만 허용합니다. runtime 권한은 [runtime-grants.sql](../../.github/mysql/runtime-grants.sql)의 테이블/컬럼 허용 목록을 운영 DB/계정명으로만 치환해 검토한 후 적용합니다. 백업 계정은 `aegis_triage_prod.*`의 SELECT만 허용하고 TLS를 요구합니다. 다른 프로젝트/개발/테스트 계정이나 비밀번호를 재사용하지 않습니다.
4. [19 기록의 TLS 관리 연결](19-app-deployment.md#운영-db-준비-순서)로 `:apps:server:dbMigrate`, `:apps:server:dbValidate`를 별도 실행합니다. 서버에는 root/migrator/Flyway 자동 실행을 넣지 않습니다. V1~V6 파일 변경·기존 DB baseline·DDL 전체 롤백 가정은 금지합니다.
5. Flyway V1~V6 success·validate, 업무 12테이블/165컬럼·별도 이력 1테이블, 실제 DDL·FK·인덱스·CHECK를 대조합니다. 초기 seed는 전역 AI 예산/알림 gate 각 1행이고 나머지 업무 테이블은 0행이어야 합니다. 운영과 같은 권한을 부여한 격리 복원 DB의 합성 데이터로 runtime 허용 DML과 DDL/DELETE·이력/고정 제안 변경·다른 DB 접근 거부를 확인합니다. 운영 DB에는 실제 출처나 합성 이벤트를 등록하지 않습니다.
6. TCP TLS 암호군과 올바른 SAN 연결, 잘못된 호스트/CA 및 비TLS TCP 거부, 서버 TLS 개인키 권한, loopback 게시·네트워크·볼륨·자원/로그 제한과 재시작 후 보존을 실제로 확인합니다. root의 로컬 Unix socket 관리는 TLS TCP 우회로 간주하지 않으며 앱은 VERIFY_IDENTITY를 유지합니다.
7. 아래 수동 백업·호스트 밖 복사·격리 복원을 확인하고 기존 서비스의 상태/시작 시각과 dev/test V2가 유지되는지 대조합니다. 필수 검사가 남으면 운영 DB 준비 완료로 판정하지 않습니다.

## 수동 백업과 격리 복원

운영자 계정으로 다음을 직접 실행합니다. 스케줄러·자동 보관/삭제 정책은 만들지 않았습니다.

```sh
bash deploy/backup-prod-db.sh
```

[백업 스크립트](../../deploy/backup-prod-db.sh)는 고정된 운영 컨테이너의 Compose 프로젝트/서비스/실행 상태를 확인합니다. checkout 밖의 `~/aegis-triage-backups/production`만 사용하고 소유자·심볼릭 링크·실제 경로를 검사합니다. 디렉터리 0700·dump 0600, 임시 파일은 같은 전용 루트에 생성하고 실패/중단 시 자신이 만든 임시 파일만 제거합니다. 성공한 비어 있지 않은 dump만 새 UTC 시각/PID 파일명으로 공개하고 기존 파일을 덮어쓰지 않습니다.

백업은 같은 컨테이너의 `mysqldump`로 VERIFY_IDENTITY TCP를 사용합니다. `--single-transaction --quick --no-tablespaces --set-gtid-purged=OFF --skip-triggers --skip-lock-tables --skip-routines --skip-events --default-character-set=utf8mb4 --hex-blob`을 고정합니다. 파이프 압축을 두지 않아 dump 실패가 다른 명령 성공으로 가려지지 않습니다. 일관된 백업을 위해 dump 중 스키마 DDL을 실행하지 않습니다.

이 백업 계약은 **1단계 적용 당시 V1~V6의 기본 테이블 12개와 Flyway 이력**에 한정합니다. 현재 view/trigger/routine/event가 없음을 관리 권한으로 별도 확인합니다. SELECT 전용 백업 계정의 제한된 메타데이터 가시성으로 이 부재를 자동 증명한다고 주장하지 않습니다. 그런 객체를 추가하기 전에 백업 옵션·권한·복원 검증도 함께 바꿉니다. DB 사용자/비밀/인증서/호스트 설정은 이 SQL dump에 포함되지 않으므로 별도 복구 수단이 필요합니다.

dump는 **평문이며 마스킹된 업무 내용·분석·감사도 포함할 수 있는 제한 데이터**입니다. 이번 절차는 암호화 백업이나 재해복구 완료를 뜻하지 않습니다. 호스트 밖 운영자 전용 디렉터리로 복사한 뒤 ACL과 SHA-256을 확인하고 그 복사본으로 격리 복원합니다. 보관 주기/기간·암호화/키 복구·RPO/RTO는 별도 확정 전입니다. 업무 30일 보관을 백업 자동 삭제 주기로 전용하지 않습니다.

복원은 전용 일회용 MySQL·볼륨·네트워크에서 같은 고정 이미지를 사용합니다. 운영 DB/볼륨을 덮어쓰지 않습니다. 별도 관리 연결로 빈 `aegis_triage_prod`에 dump를 입력하고 원본과 DDL·테이블별 행 수·Flyway V1~V6/체크섬·FK/CHECK·한글/이모지/UTC 합성 왕복을 대조합니다. 복구한 runtime 권한도 별도로 확인합니다. 실제 호스트 밖 파일을 복원 입력으로 사용해야 하며, 검증 뒤 자신의 격리 자원과 합성 데이터만 정리합니다.

## 앱 연결과 중단·복구 경계

[앱 Compose](../../compose.app.yml)는 운영 외부 네트워크 `aegis-triage-prod-infra`를 사용하고 [환경 예시](../../deploy/app-prod.env.example)는 `aegis-triage-mysql-prod:3306/aegis_triage_prod`를 가리킵니다. 실제 앱을 기동한 결과가 아니며 후속 기능 4개는 계속 false입니다. root/backup/migrator 비밀과 DB 볼륨·개인키는 앱에 전달하지 않습니다. 공개 수신·사다리 수집·AI 과금·Slack 발송·사람의 결정/외부 실행 활성화는 별도 단계입니다.

DB 시작/검증 실패 시 전용 prod MySQL만 중단하고 로그·실제 메타데이터·Flyway 이력을 확인합니다. 기존 개발/테스트·사다리 DB를 재시작하거나 `down -v`·전역 prune·볼륨 초기화를 수행하지 않습니다. DDL 부분 실패는 전진 복구를 준비하며 앱 이미지 교체로 취소됐다고 보지 않습니다. DB 복원은 별도 격리 검증 후 복구 대상/중단 범위를 확정해 수행합니다.

## 검증 기록

기준 HEAD는 `931c160031ceaa24586db41cfc7a34d5a3148bd8`이며 미커밋 변경 파일의 SHA-256 manifest로 최종 대상을 식별합니다. Java·Gradle 빌드 정의·V1~V6 SQL은 변경하지 않았습니다. 실제 실행은 다음 범위입니다.

| 검사 | 실제 결과와 근거 |
| --- | --- |
| 환경/자원 분리 | ARM64 Mac mini 16 GiB·Docker VM 약 7.75 GiB/CPU 8·디스크 여유 약 145 GiB, 정확한 새 자원명/13307 미사용 확인 후 전용 자원 생성. loopback만 게시·전용 볼륨/네트워크·로그/자원 제한 확인. `preflight.txt`, 독립 `read-production.json` |
| 신규 마이그레이션 | `:apps:server:dbMigrate :apps:server:dbValidate` exit 0. V1~V6 모두 SQL/success·업무 12개/165컬럼·Flyway 이력 6행. 기본 seed 2행 외 업무 0행, view/trigger/routine/event 0개. `migration.log`, `production-checks.json`, `schema-metadata.txt` |
| 최소 권한/비밀 | 독립 검증자가 재시작 후 운영 읽기 전용 39개 검사 통과. runtime의 테이블/컬럼 허용 목록을 기준 SQL과 대조, 스키마/전역 추가 권한 부재와 별도 SSL 계정 확인. 호스트/마운트/tmpfs 권한, DB 컨테이너의 CA 개인키 부재와 공개 인증서만 있는 truststore 확인. `read-production.json`, `host-file-modes.txt`, `truststore-public-only.txt` |
| TLS 실패 경계 | runtime/backup의 VERIFY_IDENTITY 성공. 비TLS TCP는 MySQL 1045, 잘못된 DNS 호스트/CA는 클라이언트 2026으로 거부. `production-checks.json`, `tls-negative-*.txt` |
| 실제 백업/호스트 밖 보관 | 수동 스크립트 exit 0·44,871바이트. 원격 파일 0600, Windows `secrets/production-backups`의 비상속 운영자 전용 ACL, 양쪽 SHA-256 일치. 독립 `offhost-evidence.json` |
| 호스트 밖 복사본 복원 | 그 Windows 복사본을 새 격리 컨테이너/볼륨·network none에 복원. 운영의 13개 전체 테이블 CHECKSUM·전체 SHOW CREATE TABLE(FK/인덱스/CHECK 포함)·메타데이터와 일치. 운영 DB를 복원 대상으로 사용하지 않음. 진행 `restore-checks.json` |
| 격리 합성 계약 | 운영과 동일한 권한의 복원 DB에서 독립 27개 검사 통과. 실제 커밋·다른 연결에서 한글/이모지/UTC 마이크로초·롤백·제약·DDL/DELETE/이력/고정본/다른 DB 접근 거부·백업 SELECT/쓰기 거부 확인. 이후 합성 데이터를 백업 계정으로 dump→두 번째 격리 스키마에 복원해 13개 DDL/데이터 CHECKSUM·한글/UTC 값 일치. 독립 `restore-checks.json`, `restore-roundtrip.json` |
| 재시작 보존 | **신규 prod DB만** 재시작. 같은 컨테이너 ID의 새 시작 시각, 13개 전체 데이터/DDL 보존·새 TLS 연결·mysql UID 999/개인키 0400·잘못된 CA 거부 확인. `restart-checks.json` |
| 기존 자원 보존 | 사다리 앱/MySQL/Redis와 기존 이지스 개발/테스트 MySQL의 ID·시작 시각·재시작 횟수·실행 상태 유지. dev/test는 V2 그대로. `preservation.json`, 독립 `read-production.json` |

백업 SHA-256은 `84898c45902dd5f89e036ed9ee975259f6928ea262f8e2eb6403f36e63964b63`입니다. 첫 운영 DB에는 seed만 있으므로 비어 있지 않은 사건 데이터의 왕복은 위 격리 합성 검사로 별도 확인했습니다. 모든 권한 거부/합성 쓰기는 복원 전용 환경에서 수행했고 운영 실제 출처·이벤트는 생성하지 않았습니다.

독립 검증자의 실제 macOS 검사에서 BSD `chmod`가 `chmod 0700 -- 경로`를 거부하는 문제를 발견했습니다. 전용 루트 안으로 확인한 절대 경로를 `chmod 0700 경로`로 전달하도록 수정한 후 실제 dump 전에 새 파일을 반영했습니다. 최종 백업 스크립트 SHA-256은 `f23b88003a6666d7439d82308f2857be07c093b633e9687d21add7208a51c0e4`입니다. macOS mock 10개가 통과했고 성공·공백/한글 경로·0700/0600·부분 실패/빈 dump/잘못된 컨테이너/TERM·심볼릭 링크·추가 인자·최종 파일 충돌/보존을 확인했습니다. Bash 구문 검사도 통과했습니다. 로그는 독립 `script-checks.json`에 있습니다.

검증 뒤 소유한 격리 복원 컨테이너/볼륨·임시 SQL/TLS/관리 자격 파일·검증용 SSH 터널을 정리했습니다. mock 작업 디렉터리도 소유 범위만 정리했습니다. 운영 DB/볼륨/네트워크·제한된 운영 비밀·실제 백업/호스트 밖 복사본은 보존했습니다. 최종 운영 데이터 CHECKSUM은 초기 seed 2행/이력 6행 상태를 유지하고 기존 자원의 기준선도 일치했습니다. 정리 근거는 진행 `state.json`의 complete/temporary_resources_removed와 독립 `mock-cleanup.json`입니다.

진행 증거와 최종 `implementation-manifest.json`은 `build/verification/production-db/`, 독립 증거는 `build/verification/production-db-review/`에 보관합니다. 위 Flyway 관리 명령 외 이번 작업에서 기본 test/build·integrationTest를 다시 실행하지 않았으며 이전 19 기록의 테스트 통과를 이번 재실행으로 세지 않습니다. 기본 build는 integrationTest를 포함하지 않습니다. 실제 앱 배포·공개 경로·사다리 실수집·OpenAI 과금·Slack 발송·push·자동 백업/보관/삭제·백업 암호화·호스트/비밀을 포함한 재해복구·지속 부하/호스트 장애 복구는 수행하지 않았습니다.
