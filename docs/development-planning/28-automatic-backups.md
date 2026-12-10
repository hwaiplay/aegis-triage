# 암호화 자동 백업·호스트 밖 복사와 격리 복원

이 문서는 당시 V7 적용/검증 기록을 보존합니다. 이후 현재 V8·guard-aware 앱·암호화 백업/두 격리 복원과 정리 운영 상태는 [30 보관 정리](30-retention-cleanup.md)를 따릅니다.

운영 V7의 age 1.4.0 암호화 백업·Windows 운영자 PC 수신·같은 파일의 격리 복원을 실제로 검증하고 양쪽 예약 작업을 등록·실행했습니다. 정책은 [POLICY](../../POLICY.md#운영-db-자동-백업과-복원), 수동 백업의 당시 검증은 [20 기록](20-production-database.md), V7 적용 당시 상태는 [27 기록](27-operational-github.md)을 따릅니다. 아래 최초 실행 당시 기록과 이후 V8의 새 정기 백업·수신·복원 결과를 구분합니다.

## 범위와 한계

- Mac 실행 중 매시간 확인하고 마지막 성공 후 23시간이 지나면 1회 백업합니다. 시작 시에도 확인하며 놓친 날짜별 백업을 재생하지 않습니다. 호스트가 중단된 시간을 포함한 항상 24시간 RPO는 보장하지 않습니다.
- Windows는 운영자 로그인 중 매시간·로그인 시 빠진 암호문을 가져옵니다. PC 중단·로그아웃·네트워크 단절 시 복사가 지연됩니다. 호스트 밖 복구 지점은 **실제로 PC에 수신·검증된 마지막 백업의 시각**입니다. 원격 백업 성공만으로 수신 성공을 기록하지 않습니다.
- 암호문/복호화 SQL 각각 256 MiB, 작업 기한 300초, 암호문 루트는 메타데이터·미완성 암호문까지 합쳐 1 GiB가 상한입니다. 실패 뒤 소유 격리 복원 컨테이너의 제거 시도는 별도 30초로 제한합니다. 새 백업은 최대 256 MiB와 메타데이터 공간을 먼저 예약합니다. dump/복호화는 제한 메모리에서만 처리하며 예약 실행은 평문 SQL 파일을 만들지 않습니다.
- **기존 수동 백업과 새 암호문 모두 자동 삭제하지 않습니다.** 업무 30일 보관을 백업 삭제 정책으로 쓰지 않습니다. 한도 도달 시 중단하고 별도 보관/삭제 결정을 받은 후 정확한 파일만 수동 처리합니다. 자동 가지치기·클라우드·추가 모니터링은 없습니다.
- DB 사용자/권한·비밀·인증서·호스트 설정·age 개인키는 SQL 백업에 포함되지 않습니다. 현재 개인키는 Windows PC 한 곳에만 있고 별도 키 복구 수단은 마련하지 않았습니다. PC/개인키를 잃으면 암호문을 복호화할 수 있으리라 보장하지 않으며 호스트/비밀을 포함한 재해복구 완료로 보고하지 않습니다.

## 파일과 신뢰 경계

[유틸리티](../../deploy/production-backups.py)는 Python 표준 라이브러리만 사용합니다. Mac Python 3.9 이상과 Windows의 기존 Python을 사용합니다. age는 [공식 1.4.0 자산](https://github.com/FiloSottile/age/releases/tag/v1.4.0)의 플랫폼별 파일을 내려받아 공식 API 자산 digest와 SHA-256을 대조한 뒤 전용 경로에 설치합니다. 필요한 도구는 `age`, `age-keygen`뿐이고 기본 PQ 수신자를 지원합니다. 커스텀 암호화/OpenSSL enc는 없습니다.

| 위치 | 내용·권한 |
| --- | --- |
| Mac `~/aegis-triage-backups/encrypted-v1` | 암호문·manifest·상태. 운영자 소유 0700, 파일 0600, 심볼릭 링크 거부 |
| Mac 전용 도구/설정 | 검증한 utility·age·공개 수신자만. age 개인키 미배치, 수신자 파일 0600 |
| Windows `secrets/production-backups/encrypted-v1` | Git 제외·현재 USER 소유·비상속 USER 전용 DACL. 파일별 DACL도 검사 |
| Windows `secrets/backup-keys` | 개인 age 키·공개 수신자·새 SSH 읽기 키·고정 호스트 키·비공개 JSON 설정. USER 전용 보호 |

루트·설정·개인키는 사전 준비합니다. 유틸리티는 기존 권한을 느슨하게 바꾸지 않고 거부합니다. Windows에서 자신이 만든 파일/잠금만 USER 전용 DACL을 부여합니다. 실제 사용자 토큰으로 확인하며 제한된 개발 샌드박스의 권한 실패와 구분합니다. 수동 복원용 기존 SSH 키에 한해 Windows OpenSSH의 USER 소유·보호 DACL과 SYSTEM/Administrators Allow를 허용합니다. 다른 사용자/Users 그룹은 거부하며 기존 키를 복사하거나 ACL을 변경하지 않습니다. 예약용 새 읽기 키·age·설정은 계속 USER 전용입니다.

암호문은 `aegis-prod-<UTC>-<UUID>.sql.age`, manifest는 그 이름에 `.json`을 붙입니다. manifest의 네 필드는 `name`, `size`, `sha256`, `created_utc`입니다. 같은 파일시스템의 hard link로 덮어쓰기 없이 암호문을 공개한 뒤 manifest를 공개합니다. 목록/다운로드는 완성된 쌍의 크기·SHA-256을 검증합니다. 중단으로 manifest 없는 암호문이 남을 수 있으나 평문은 없고 자동 삭제하지 않으며 용량에 포함합니다. SHA-256은 전달 손상 검사로, SSH 호스트 키 고정과 age 인증 복호화를 함께 사용합니다.

## 개인키 추가 보관과 유실 복구 준비 — 미실행

현재 age 개인키는 Windows 운영자 PC 한 곳에만 있습니다. 추가 보관 위치·보호 방식·접근 권한은 아직 정하지 않았고 추가본 보관·복호화 검증도 하지 않았습니다. 아래는 그 단일 PC 유실에 대비한 준비 절차이며, 문서 작성 중 실제 키 열람·해시 계산·복사·새 키 생성·회전이나 운영 설정 변경은 하지 않았습니다.

1. 사용자가 기존 암호화/잠금 USB 또는 기존 비밀번호 관리 금고의 비공개 항목 등 실제 보관 대상을 선택합니다. 같은 PC의 다른 폴더는 PC 유실 대비가 아닙니다. PC를 잃어도 해당 매체/금고와 잠금 복구 수단에 독립적으로 접근할 수 있어야 하며, 잠금 복구 정보는 같은 매체에만 두지 않습니다. 평문 USB 복사를 기본 경로로 삼지 않습니다.
2. 선택한 대상의 보호·소유자/접근 범위를 확인한 뒤 기존 age 개인키의 추가본만 최소 범위로 보관합니다. 새 키 생성은 기존 암호문을 여는 키의 추가 보관을 대신하지 못합니다. 키 원문·비밀 fingerprint·정확한 보관 위치·잠금 정보는 Git·README·채팅·로그에 남기지 않고 Mac에도 개인키를 배치하지 않습니다. 이 절차로 기존 수신자·백업 예약·키를 교체하지 않습니다.
3. 실제 추가본을 사용해 기존 공개 수신자와 일치하는지 확인하고 결과는 일치 여부만 기록합니다. 이어 기존 암호문 한 개의 전체 인증 복호화를 제한 메모리 또는 폐기 sink로 확인합니다. 평문 SQL 파일을 만들거나 콘솔에 내용을 출력하지 않습니다. 파일이 존재하거나 복사됐다는 사실만으로 복구 가능을 판정하지 않습니다.
4. 위 검증 성공 뒤에만 검증 날짜·매체 종류·일치/인증 복호화 결과 등 비밀 없는 완료 기록을 남깁니다. 실제 추가 보관 상태에 맞춰 POLICY와 현재 상태 요약도 그때 정렬합니다. 위치를 선택하거나 이 절차를 작성한 것만으로 추가 보관 완료를 표시하지 않습니다.

PC 유실 시에는 보관한 **기존 키의 추가본**을 신뢰하는 새 Windows PC의 운영자 전용 비공개 경로/ACL로 복구한 뒤, 기존 호스트 밖 암호문의 인증 복호화와 이 문서의 단발 격리 복원 절차로 확인합니다. 기존 키도 검증한 추가본도 없으면 새 키나 공개 수신자만으로 과거 암호문을 복호화할 수 있다고 보장하지 않습니다. 키 유실 복구와 키 노출/침해 대응은 별개입니다. 침해 시 수신자 전환·새 백업·과거 암호문에 필요한 기존 키 보존 범위를 별도로 결정하며 이 준비 문서로 키를 자동 회전·삭제하지 않습니다.

이 준비 절차는 DB 계정/권한·인증서·SSH 접근·호스트 설정의 복구를 포함하지 않습니다. 실제 추가본 검증 전에는 단일 PC 한계를 유지하며, 검증 후에도 전체 재해복구 완료로 확대하지 않습니다.

## 설정과 예약 실행

Mac 비공개 JSON의 경로를 실제 검증한 절대 경로로 채웁니다. `project_root/deploy/backup-prod-db.sh`가 있어야 하며 `deployment_root`는 실제 앱 실행 루트입니다.

```json
{
  "encrypted_root": "/Users/OPERATOR/aegis-triage-backups/encrypted-v1",
  "recipient_file": "/Users/OPERATOR/aegis-triage-backup-tools/recipients.txt",
  "age": "/Users/OPERATOR/aegis-triage-backup-tools/age",
  "project_root": "/Users/OPERATOR/aegis-triage",
  "deployment_root": "/Users/OPERATOR/aegis-triage"
}
```

```sh
/usr/bin/python3 /ABSOLUTE/VERIFIED/production-backups.py backup --config /ABSOLUTE/PRIVATE/backup-config.json
```

도구 버전·수신자·실제 사전 암호화 성공을 확인한 후 `.app-deploy.lock`을 공유하여 배포/DDL 유지보수와 겹치지 않습니다. 잠금이 있으면 실패하며 소유자를 확인하기 전 강제 제거하지 않습니다. 이 잠금 아래에서도 기존 무인자 수동 백업은 계속 실행할 수 있습니다. 새 `--stdout`만 Python의 제한된 파이프에 사용하고 기존 무인자 호출의 경로·권한·dump 옵션은 유지합니다. dump 실패/빈 출력·age 실패는 완료로 기록하지 않으며 SQL/자식 stderr를 로그에 복사하지 않습니다.

[launchd 예시](../../deploy/automatic-backup.plist.example)의 경로를 채워 운영자 LaunchAgent로 등록합니다. 실제 Docker Desktop CLI 경로 `/Applications/Docker.app/Contents/Resources/bin`을 PATH에 포함합니다. plist/실행 파일/설정 해시를 기록한 뒤 `launchctl bootstrap gui/$(id -u) ...`로 등록하고 `launchctl print gui/$(id -u)/io.aegistriage.encrypted-backup`으로 확인합니다. 중단은 정확한 같은 label/plist의 `bootout`만 사용합니다. RunAtLoad·3600초 간격의 실제 실행은 별도 검증합니다.

Windows 비공개 JSON입니다. 일반 수신에는 **새 읽기 전용 SSH 키만** 쓰고 개발용 키를 반복 예약에 쓰지 않습니다.

```json
{
  "encrypted_root": "C:/PRIVATE/secrets/production-backups/encrypted-v1",
  "age": "C:/PRIVATE/backup-tools/age.exe",
  "identity_file": "C:/PRIVATE/secrets/backup-keys/identity.txt",
  "ssh": "C:/Windows/System32/OpenSSH/ssh.exe",
  "ssh_host": "OPERATOR@PRIVATE_HOST",
  "ssh_identity": "C:/PRIVATE/secrets/backup-keys/reader-key",
  "known_hosts": "C:/PRIVATE/secrets/backup-keys/known_hosts",
  "restore_ssh_identity": "C:/PRIVATE/EXPLICIT_EXISTING_DEV_KEY",
  "docker": "/Applications/Docker.app/Contents/Resources/bin/docker"
}
```

`identity_file`, `restore_ssh_identity`, `docker`는 수동 복원에만 필요합니다. SSH는 BatchMode·IdentitiesOnly·StrictHostKeyChecking·전용 known_hosts, 연결 제한 15초/1회·keepalive 15초/2회를 사용합니다. 대화형 비밀번호·호스트 키 자동 수락으로 전환하지 않습니다.

```powershell
& 'C:/EXISTING/Python/python.exe' 'C:/PRIVATE/secrets/backup-tools/maintenance-v1/production-backups.py' pull --config 'C:/PRIVATE/pull-config.json'
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File 'C:/PRIVATE/secrets/backup-tools/maintenance-v1/register-backup-pull.ps1' -Pythonw 'C:/EXISTING/Python/pythonw.exe' -Config 'C:/PRIVATE/pull-config.json'
```

[등록 스크립트](../../deploy/register-backup-pull.ps1)는 `AegisTriageEncryptedBackupPull` 기존 작업을 덮어쓰지 않습니다. 현재 USER의 Interactive/Limited·로그인+매시간·StartWhenAvailable·IgnoreNew·실행 상한 10분을 사용하며 비밀번호를 저장하지 않고 pythonw로 창을 띄우지 않습니다. 실제 사용자 세션에서 조회·실행·LastTaskResult를 확인합니다. 중단은 정확한 전용 작업의 `Disable-ScheduledTask`만 사용합니다.

실제 Windows 기본 실행 정책은 `Restricted`여서 PS1 직접 실행이 제한됐습니다. 해시를 대조한 고정 등록 PS1을 위 한 번의 하위 PowerShell 프로세스에서 `RemoteSigned`로 실행했습니다. 영속 실행 정책은 바꾸지 않았고 다섯 정책 범위는 모두 `Undefined`, 기본 유효 정책은 계속 `Restricted`입니다. 예약은 변경 가능한 Git checkout이 아닌 `secrets/backup-tools/maintenance-v1`의 고정 utility/PS1을 사용합니다. 반복 실행은 pythonw이며 자식 PowerShell/SSH에도 `CREATE_NO_WINDOW`를 적용합니다.

Mac `authorized_keys`는 기존 행을 보존하고 새 읽기 키 한 행만 추가합니다. 아래 가상 키·경로를 바꾸고 경로를 안전하게 인용하여 검증한 소유 utility와 고정 root를 결속합니다.

```text
restrict,command="/usr/bin/python3 -I /ABSOLUTE/VERIFIED/production-backups.py serve --root /ABSOLUTE/ENCRYPTED_ROOT" ssh-ed25519 SYNTHETIC_PUBLIC_READER_KEY aegis-backup-reader
```

`restrict`로 forwarding·PTY·user rc를 금지합니다. SSH_ORIGINAL_COMMAND는 정확히 `list` 또는 `get <엄격한 암호문 이름>`만 허용하며 셸·SCP·임의 경로·쓰기·삭제·비밀 읽기는 거부합니다. Windows SSH 서버는 만들지 않습니다.

## 단발 격리 복원

실제 호스트 밖 복사본을 선택하여 age의 **전체 인증 복호화 성공 후에만** 평문 SQL을 SSH stdin으로 보냅니다. 개인키는 Windows에만 남으며 잘못된 키·변조·절단·빈 결과는 SSH 복원을 시작하지 않습니다.

```powershell
& 'C:/EXISTING/Python/python.exe' ./deploy/production-backups.py restore --config 'C:/PRIVATE/pull-config.json' --artifact 'aegis-prod-YYYYMMDDTHHMMSSZ-UUID.sql.age' --expectation 'C:/PRIVATE/v7-schema-expectation.json'
```

신뢰하는 읽기 전용 V7을 utf8mb4로 읽어 비공개 expectation JSON을 만듭니다. 필드는 `schema="aegis_triage_prod"`, `schema_version=7`, `business_columns=195`, `tables={16개 이름:전체 SHOW CREATE TABLE}`, `flyway=[{version,checksum,success}, V1~V7 순]`, `mysql_image=<고정 digest>`, `captured_at`입니다. 한글 주석이 `?`로 치환된 DDL을 정답으로 쓰지 않습니다.

이미지 `mysql:8.4.11@sha256:85b9bf2e29cf836ecb8c2a15a935d4ba0c606631dff1dd79531a11983c638f2a`의 기존 캐시만 사용합니다. 새 무작위 이름/소유 label·`--network none`·포트 없음·운영 볼륨/비밀 없음·일회용 tmpfs 512 MiB·메모리 768 MiB·CPU 1·PID 256으로 복원합니다. 이 격리 컨테이너의 Unix socket root만 비밀번호 없이 사용하며 운영 자격 증명을 전달하지 않습니다. 공간 부족/MySQL import 실패를 성공 처리하지 않습니다.

같은 암호문을 두 새 컨테이너에 순서대로 복원합니다. 각 복원의 업무 15테이블/195컬럼·Flyway 포함 16테이블·V1~V7/체크섬/success·전체 DDL(FK/CHECK/인덱스/한글 주석)을 canonical과 비교합니다. 테이블 옵션 행의 `AUTO_INCREMENT=N`만 canonical 비교에서 제외하고 컬럼 속성·주석은 보존합니다. 두 복원 사이는 **전체 DDL·테이블별 행 수·CHECKSUM TABLE 결과를 그대로** 비교합니다. 쓰기가 계속되는 실운영 데이터 체크섬을 과거 dump와 같다고 요구하지 않습니다.

성공·실패·TERM 모두 소유 label을 확인한 뒤 해당 격리 컨테이너와 그 익명 볼륨만 제거합니다. 작업 제한 후에도 제거만 별도 30초 안에 시도합니다. SSH 단절·SIGKILL·호스트 장애로 제거를 확인하지 못하면 무작위 이름/label을 직접 확인합니다. 운영 복원·운영 DDL/FK 해제·앱 중단/재시작·전역 prune·AI/Slack/GitHub 호출은 없습니다.

## 상태와 검증

`backup-status.json`, `pull-status.json`, `restore-status.json`은 원문 없는 결과·확인 시각·마지막 성공과 안전한 파일 식별자만 저장합니다. `CURRENT` 확인은 실제 수신 성공 시각을 갱신하지 않습니다. 실패는 이전 `last_success`를 보존하므로 `result`, `checked_at`, 백업 `created_utc`, 수신 `latest_backup_utc`를 함께 확인합니다. 오래된 SUCCESS는 현재 동작의 증거가 아닙니다. 시계 역행·잠금·권한/키/용량/전송 실패를 우회하지 않습니다.

격리 복원의 MySQL 준비 대기는 서버 미준비를 뜻하는 `PROCESS_FAILED`만 최대 60회 재확인합니다. 각 시도와 1초 대기 전에 전체 잔여 기한을 확인하고 `TIMEOUT`·`INTERRUPTED`·출력/입출력 제한 오류는 즉시 전파합니다. 이후 준비가 성공할 수 있어도 SQL import를 시작하지 않으며 소유 컨테이너의 정리 시도는 유지합니다. 이 중단 처리 교정은 2026년 12월 10일 KST 소스 `3cd88de`의 검증 후 Mac 배포용·정리용 고정 복사본과 Windows 수신용 고정 복사본 총 3곳에 반영했습니다. 적용 utility SHA-256은 `dce53203e6645e8e846ec5dab12e1f1ed02d3eee142a1c75798831ad8687087c`이며 원본과 기존 백업을 보존했습니다. [30 교정 배포 기록](30-retention-cleanup.md)을 따르며, 이 재배포에서 새 강제 백업이나 격리 복원을 실행한 것은 아닙니다.

```sh
bash -n deploy/backup-prod-db.sh
bash deploy/test-backup-prod-db.sh
python3 deploy/test-production-backups.py
```

[기존 수동 경계 검사](../../deploy/test-backup-prod-db.sh)를 추적 파일로 옮겼습니다. [Python 검사](../../deploy/test-production-backups.py)는 완성본/해시·변조/절단·강제 명령·링크·권한·충돌·잠금·용량/시간·실패 상태·수신/재전송·키 실패·두 격리 복원/실패 정리를 합성 대역으로 확인합니다. [Verify](../../.github/workflows/verify.yml)의 기존 배포 검사에 추가했습니다. CI 작성과 원격 실행, 대역과 native age/MySQL/스케줄러 실행은 구분합니다. Java/Gradle/V1~V7은 바꾸지 않습니다.

## 실제 적용·독립 검증 — 2026년 12월 9일 UTC

검증·설치한 utility SHA-256은 `cfeaa82ec358840b6ebeb1bfdf7cf1c3b562da0514f15a68b1b8e4d92aa2763a`입니다. 실제 실행은 검증한 고정 복사본을 사용하며 이 문서 후속 변경은 utility·앱·스키마를 바꾸지 않습니다. Mac/Windows의 공식 age·공개 수신자/개인키 분리·개인 권한·새 SSH 읽기 키의 고정 강제 명령을 확인했습니다. 기존 무인자 수동 백업과 과거 파일을 보존했습니다. 개인키를 Mac에 배치하지 않았으며 평문 SQL 파일도 생성하지 않았습니다.

| 검사 | 실제 결과·증거 |
| --- | --- |
| 암호화 백업 | `2026-12-09T04:00:17Z` 암호문 1개·91,739바이트. 암호문/manifest 완성 쌍과 SUCCESS 확인. `ops-backup.json` |
| 호스트 밖 수신 | 전용 읽기 SSH 키로 같은 암호문을 실제 Windows PC에 수신, SHA-256·USER 전용 ACL 확인. 이후 CURRENT 재확인에서 실제 수신 `last_success`를 연장하지 않음. `ops-pull.json` |
| 실제 격리 복원 | 수신한 암호문을 Windows에서 인증 복호화한 뒤 새 MySQL 8.4.11 컨테이너 2개에 순차 복원. Flyway 포함 16테이블/업무 195컬럼·V1~V7/체크섬/success·전체 DDL/한글/FK/CHECK·두 복원의 행 수/데이터 체크섬 일치. 소유 격리 컨테이너/잠금 제거 확인. `ops-restore.json` |
| 잘못된 키·변조·절단 | 실제 native age가 세 경우를 모두 거부했고 SSH 호출·성공 영수증이 없음을 독립 sentinel로 확인. 평문 SQL 파일 생성 없음. 독립 `actual-data-review.json` |
| Mac 예약 | LaunchAgent 등록과 실제 실행 exit 0. NOT_DUE 판정으로 추가 백업을 만들지 않고 최초 성공 시각 유지. `ops-schedule-mac.json` |
| Windows 예약 | 전용 Interactive/Limited 작업의 매시간/로그인 trigger·정확한 고정 action·IgnoreNew·10분 상한 확인. 등록 후 실제 실행 LastTaskResult 0, CURRENT·실제 수신 시각 유지. `ops-schedule-windows.json` |
| 최종 읽기 전용 감사 | 두 예약의 exit 0·암호문 1개·Mac NOT_DUE/Windows CURRENT·기존 8개 서비스와 운영 설정/DB 기록 횟수 보존 확인. 앱/DB 재시작·AI/Slack/GitHub 호출 없음. `ops-audit.json`, 독립 `final-schedules-review.json` |

암호문의 SHA-256은 `1dc005f8bb46646681fbecf8b0f20bb07b5fca6a9444efb68270738dedc79a93`입니다. 진행 증거의 기준 디렉터리는 Git 제외 `build/verification/automatic-backups/`, 독립 증거는 `build/verification/automatic-backups-review/`입니다. 최종 독립 판정은 `APPROVE_COMPLETED_AUTOMATIC_ENCRYPTED_BACKUP_AND_ISOLATED_RESTORE`이며 `FINAL_OPERATIONAL_REVIEW.json`에 기록했습니다. 평문 데이터/개인키를 이 증거나 문서에 복사하지 않았습니다.

**위 V7 최초 검증 당시에는 실제 24시간이 지난 뒤의 다음 백업 실행을 아직 관찰하지 않았습니다.** 당시 결과는 즉시 백업 1개·실제 수신/복원·예약 등록과 초기 실행 검증입니다. 이후 V8의 새 정기 백업·수신·복원은 아래 후속 기록을 따릅니다. PC 로그인/가동·네트워크 조건에 따른 수신 지연, 개인키 단일 PC 보관, 전체 재해복구의 미완료 한계는 유지합니다. 자동 삭제·용량 상한 상향·새 모니터링을 추가하지 않았고 이번 문서 변경에서 Java/Gradle 제품 테스트는 재실행하지 않았습니다.

## 후속 정기 실행 관찰 안내 — 2026년 12월 10일 KST

위 V7 초기 적용과 최초 예약 검증 기록은 당시 결과로 보존합니다. V8 적용 뒤 초기 NOT_DUE/CURRENT·기존 3쌍 관찰과 이후 새 파일 검증은 [30 보관 정리](30-retention-cleanup.md)의 후속 기록을 따릅니다. 2026년 12월 10일 17:31:14 KST 새 정기 백업이 생성됐고, 18:13:52 KST Windows의 실제 자동 수신 SUCCESS/copied=1을 확인했습니다. Mac/PC 암호문·manifest 총 4쌍의 크기·해시·개인 권한과 일치를 확인했으며 새 백업이나 pull을 수동 실행하지 않았습니다. 특정 Windows trigger 이벤트의 귀속까지 증명한 것은 아닙니다.

그 새 호스트 밖 파일 `aegis-prod-20261210T083114Z-032bbdf4f3554a3889e27b78c1cb9c5f.sql.age`를 대상으로 기존 고정 utility의 restore CLI를 한 번 명시적으로 실행했습니다. 내부 두 격리 MySQL의 V8·17테이블/업무 201컬럼·Flyway/전체 DDL 및 두 복원의 행 수·체크섬 일치, 기존 8개 서비스와 암호문 4쌍 보존·소유 임시 컨테이너/잠금 제거를 확인했습니다. 개인키는 Windows에 두고 평문 SQL은 제한 메모리와 SSH stdin으로만 전달했으며 평문 파일·운영 복원·운영 앱 재시작은 없었습니다. 세부 실행/독립 검증과 남은 한계는 30 기록을 따릅니다.
