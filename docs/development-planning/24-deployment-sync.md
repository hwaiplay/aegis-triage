# 오류 수집·Slack 설정의 배포 인계

기준일: 2026년 12월 8일 KST. 사다리의 기존 WAR 아티팩트 재사용 빌드 개선을 보존하면서 호스트 수집 설정을 전달하는 CI 파일과 이지스의 무료 폴백·Slack 설정을 유지하는 수동 배포 진입점을 추가했습니다. 같은 운영 이미지의 재배포·제한된 명령 실패 복구를 확인하고 호스트에 두 진입점을 설치했습니다. 애플리케이션 코드·DB 스키마·수집 범위·키와 유료 AI/승인/외부 실행 정책은 변경하지 않았습니다. 원격 CI 실행과 새 CI 이미지의 운영 검증은 아직 완료하지 않았습니다.

## 배포 계약

| 대상 | 적용 방식 |
| --- | --- |
| 사다리 | 기본 Compose의 마지막 `env_file`에 호스트의 `secrets/aegis-collector.env`를 raw로 연결. 일반 실행은 optional이지만 운영 배포 스크립트는 파일·권한·활성값·출처·서비스·환경·HTTPS·키·라우트를 필수 검사 |
| 사다리 CI | 기존 검증 WAR→동일 실행 아티팩트 ID→`ci-runtime` 이미지 게시를 유지. 배포는 `scripts/deploy-app.sh` 한 진입점 사용. PR만 이전 실행 취소, 운영 배포 중 새 push는 진행 중 실행을 취소하지 않음 |
| 이지스 | [deploy-slack.sh](../../deploy/deploy-slack.sh)에 검증된 로컬 image ID와 JAR SHA-256 전달. 기본 Compose와 호스트의 `compose.slack-alerts.yml`을 항상 함께 적용 |
| 이지스 운영 모드 | 실제 AI=false·fallback-only=true·Slack=true·approval/decision=false. 정확한 [Slack override](../../deploy/slack-alerts.compose.yml)와 단일 유효 Slack 비밀 필수 |
| 공통 | 프로젝트별 원자 `mkdir .app-deploy.lock`, 앱만 `--no-deps --no-build --pull never`, 비밀·전체 config·원시 앱 로그 출력 금지 |

사다리의 optional 파일은 미연동 환경의 기본 off를 위한 설정입니다. 운영 CI에서는 파일이 없거나 비활성·잘못된 범위이면 기존 앱/설정을 변경하기 전에 실패합니다. 키 파일은 CI가 생성·덮어쓰기·아티팩트 업로드하지 않습니다. [Docker env_file 문서](https://docs.docker.com/reference/compose-file/container-spec/#env_file)의 마지막 파일 우선·raw 처리와 `required: false`의 누락 허용을 구분합니다. [GitHub 동시 실행 문서](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency)의 조건부 취소를 적용하며, 대기 실행의 모든 순서를 보장하는 큐로 설명하지 않습니다.

## 이지스 수동 배포

실행 위치는 Mac mini의 전용 이지스 루트입니다. Bash 3.2 이상·Docker Compose·기존 운영 TLS/최소 권한 DB·현재 정상 Slack 배포가 필요합니다. `secrets` 0700, `secrets/app-prod.env`와 `.env.app` 0600을 유지합니다. 비밀 파일은 출력하거나 source하지 않습니다.

1. 배포 후보의 호환성·테스트·JAR SHA-256과 로컬 immutable image ID를 독립 검증합니다. hash 일치는 기능 호환성을 대신하지 않습니다. 무료 폴백 미지원 구버전이나 수집기 없는 사다리 이미지를 일반 복구 후보로 선택하지 않습니다.
2. 검증한 `compose.app.yml`, `deploy/deploy-slack.sh`, `deploy/slack-alerts.compose.yml`을 호스트에 인계합니다. 마지막 파일의 호스트 이름은 **`compose.slack-alerts.yml`**입니다. 기존 호스트 비밀·신뢰 파일·전용 네트워크는 유지합니다.
3. 미완료 분석·알림과 `UNKNOWN`을 확인합니다. 배포가 기존 작업을 처리할 수 있으므로 백로그 처리 범위는 [운영 Slack](23-operational-slack.md)을 따릅니다. 완료 행을 지우거나 재발송 상태로 바꾸지 않습니다.
4. 아래처럼 배포하고 실제 이미지·health·5개 플래그·안전한 API·키/설정 해시·알림/DB·다른 서비스를 대조합니다.

```sh
cd "$AEGIS_DEPLOY_ROOT"
bash ./deploy-slack.sh "$PWD" "$VERIFIED_IMAGE_ID" "$VERIFIED_JAR_SHA256"
```

이미지는 `sha256:`와 64자리 hex의 로컬 ID만 허용하고 자동 pull/build하지 않습니다. 별도 네트워크·비밀 없는 단발 컨테이너로 JAR hash를 확인합니다. 후보 config가 유효하고 현재 Slack 배포가 정상인 경우만 `.env.app`을 후보 ID로 바꿉니다. 이 스크립트는 최초 설치나 기능 off→on 활성화 도구가 아닙니다.

## 사다리 CI·수동 인계

사다리의 `scripts/deploy-app.sh DEPLOY_ROOT BUNDLE_DIR IMAGE_REF`는 기존 `.env`, Compose, 앱 비밀, Firebase 파일이 모두 있는 정상 수집 배포를 대상으로 합니다. 운영 CI가 만든 제한 권한 bundle에는 새 `.env`·Compose·앱 비밀·Firebase만 포함하고 수집 키·인프라 비밀·업로드는 넣지 않습니다. CI는 SHA 태그 이미지를 먼저 pull하고 로컬 immutable ID로 고정하며, 검증용 로컬 ID 입력은 pull을 생략합니다. 이미지에 수집 클래스가 있는지도 설치 전에 확인합니다.

호스트 `secrets/aegis-collector.env`는 literal raw 환경 형식의 전용 수집 설정으로 유지합니다. URL·키·라우트를 셸로 평가하지 않고 값 없는 오류로 실패합니다. 원본 키는 별도 CI Secret으로 복제하지 않습니다. 정확한 설정명과 한도는 사다리의 `docs/github-actions-deployment.md` 및 `docs/operations/aegis-collector.md`를 기준으로 합니다.

기존 수동 override와 `.env.aegis-collector`는 과거 복구 자료로 보존할 수 있습니다. 새 기본 Compose 배포에는 이 이미지 선택 override를 다시 겹치지 않습니다. 이전 `AEGIS_SADARI_IMAGE`가 새 검증 이미지를 덮어쓰는 것을 방지합니다. CI를 수정한 로컬 파일이 존재한다는 사실과 GitHub에 반영되어 실제 배포한 결과는 다릅니다.

## 실패·중단·복구

두 진입점은 현재 앱의 **`.Image` 불변 ID**를 기록하며 가변 `.Config.Image` 태그만으로 복구하지 않습니다. 후보 pull/해시/구성 검사 실패는 현재 파일과 앱을 보존합니다. 설정 설치 또는 컨테이너 교체를 시작한 뒤 실패·INT·TERM이면 제한 권한 백업과 이전 ID로 복구하고 health를 재검사한 뒤 실패 종료합니다. 성공으로 바꿔 보고하지 않습니다.

사다리는 덮어쓰는 네 파일을 `secrets/deployment-backups/app.*`에 보관합니다. 초기 수동 배포의 기본 Compose에 수집 파일이 없던 경우도 복구할 수 있도록 백업에 작은 raw collector override를 추가합니다. 이지스는 `.env.app`과 이전 image ID를 `secrets/deployment-backups/slack.*`에 보관하고 동일 Slack 모드를 유지합니다. 기존 앱 환경·비밀·TLS·DB·완료 기록을 롤백하지 않습니다. 긴급 기능 off는 [23 기록](23-operational-slack.md)의 별도 중단 절차입니다.

복구 실패는 `ROLLBACK FAILED`로 보고하며 운영자가 앱과 전용 백업을 확인해야 합니다. SIGKILL·호스트 장애에는 trap 복구를 보장하지 않습니다. 남은 `.app-deploy.lock`은 자동 탈취하지 않고 진행 중 프로세스와 실제 앱 상태를 먼저 확인합니다. 백업에는 비밀이 있을 수 있으므로 0700/0600을 유지하고 일반 로그/아티팩트/Git에 복사하지 않습니다. 자동 백업 정리·DB DDL rollback·전역 prune·DB 재시작은 포함하지 않습니다.

## 검증 범위

`python3 deploy/test-deploy-slack.py`와 사다리의 `python3 scripts/test-deploy-app.py`는 임시 디렉터리·가짜 키·Docker/curl 대역으로 정상·누락/잘못된 설정·중복 키·잠금·이미지/config 실패·기동/health 실패·첫 수동 base 복구·TERM 중단을 확인합니다. CI 검증 작업에서도 해당 스크립트를 실행하도록 연결합니다. Windows의 Git Bash는 Unix 권한/설치 부분만 대역 처리하므로 실제 Mac 권한·Compose 병합 검증과 구분합니다.

Mac mini의 Bash 3.2.57·Python 3.9.6에서 두 테스트를 직접 실행해 **8개 메서드·22개 시나리오, 실패/오류/건너뜀 0·exit 0**을 확인했습니다. 이 실행은 Docker/curl 대역만 사용하며 Unix 권한·설치 명령은 네이티브입니다. 독립 검증자는 실제 Compose 5.5.1에서 가짜 비밀만 사용해 다음 네 가지 구성을 확인했습니다. 컨테이너를 시작하거나 운영 파일을 변경한 검사는 아닙니다.

| 실제 Compose 검사 | 결과 |
| --- | --- |
| optional 수집 파일 누락 | 일반 실행의 기본 off 유지 |
| 마지막 raw 수집 파일 | 앞선 값보다 우선하며 `$` 등 값을 보간하지 않음 |
| 초기 수동 base의 복구 override | 수집 활성값·이전 불변 이미지 유지 |
| 이지스 base+Slack override | 5개 플래그·raw 비밀·loopback 바인딩 유지 |

최초 Mac 네이티브 실행에서는 임시 경로 `/var`가 실제 `/private/var`를 가리켜 fixture가 운영 경로 검사를 통과하지 못했습니다. 두 fixture의 임시 루트만 `.resolve()`로 정규화하고 공백 경로에서도 같은 기대값으로 재실행했습니다. 운영 스크립트의 물리 경로 검사는 완화하지 않았습니다. 독립 검토에서는 새 워크플로 단계 삽입으로 체크아웃의 `with`가 `run` 단계에 붙은 문제도 발견했습니다. `persist-credentials: false`를 체크아웃 바로 아래로 복구한 뒤 두 워크플로의 30개 단계에서 `uses/run` 구분·`with` 위치·체크아웃 인증정보 비저장을 다시 확인했습니다. 독립 검증은 Bash 블록 16개와 공식 액션 입력도 대조했습니다. 이전 실패와 최종 성공 증거를 구분해 보관합니다.

## 같은 이미지의 운영 재배포·복구 기록

독립 검증의 배포 전 gate는 아래 5개 런타임 파일의 fingerprint `6ad2d314f766a029d05be6dce9534c2a4ad2ef7223b2f29ae5eb9f26cdb5f208`와 기존 호환 이미지에 한정해 승인했습니다. 이후 진행 담당이 사다리·이지스 각각 정상 적용과 복구를 실행했습니다. 이 승인을 새 CI 빌드 이미지나 원격 CI 성공으로 확대하지 않습니다.

- 이지스: `deploy-slack.sh`, `compose.app.yml`, `compose.slack-alerts.yml`
- 사다리: `deploy-app.sh`, `docker-compose.yml`

실제 실행은 다음 인자 구조를 사용했습니다. `RELEASE`는 검증 파일만 인계한 전용 릴리스이며, `PRIVATE_BUNDLE`은 호스트에서 기존 사다리 네 파일과 검증 Compose로 만든 제한 권한 디렉터리입니다. 비밀 원문을 로컬 증거나 명령 인자에 넣지 않았습니다.

```sh
/bin/bash "$RELEASE/sadari/deploy-app.sh" "$SADARI_ROOT" "$PRIVATE_BUNDLE" "$VERIFIED_SADARI_IMAGE_ID"
/bin/bash "$RELEASE/aegis/deploy-slack.sh" "$AEGIS_ROOT" "$VERIFIED_AEGIS_IMAGE_ID" "$VERIFIED_JAR_SHA256"
```

| 실행 단계·증거 | 실제 결과 |
| --- | --- |
| `live-sadari-rollback` | 실제 같은 이미지의 첫 `compose up` 성공 직후 한 번만 wrapper가 17을 반환. 스크립트가 이전 설정/불변 ID·수집 기능을 복구하고 검증한 뒤 예상대로 1 종료 |
| `live-sadari-apply` | 같은 검증 이미지로 정상 적용·HTTP/수집 확인, 0 종료 |
| `live-aegis-rollback` | 실제 같은 이미지의 첫 `compose up` 성공 직후 같은 제한 실패 주입. 이전 설정/불변 ID·Slack 모드 복구 확인 후 예상대로 1 종료 |
| `live-aegis-apply` | 같은 검증 이미지로 정상 적용·health/Slack 모드 확인, 0 종료 |

네 단계의 운영 검증 명령은 모두 예상 종료 코드·복구 문구와 후속 보존 검사를 확인해 성공했습니다. 앱에 실제 장애를 만들거나 잘못된 이미지를 배포한 검사가 아니며, 시작 실패·health 실패·TERM 경계는 앞선 대역 테스트의 결과입니다. 실제 DB·사용자 오류·새 Slack 전송을 유발해 복구를 검사하지 않았습니다.

사다리 image ID `sha256:b63aaf5108c6950fa47f03f33fbd9b27e3fb35124d56b4e0ca6aba26dae4573a`, 이지스 image ID `sha256:5ee5c34e9730d7038277c5e410bb476d87ed2dcfba51c33b951220db75f96f15`와 이지스 JAR SHA-256 `7b27c34a35dc07546ff0311c941fc3a9f7594614bcc605477889f9470a8cfd10`을 유지했습니다. 새 CI 이미지로 교체한 결과가 아닙니다.

각 단계에서 운영 DB 13개 데이터/DDL 항목·완료 알림 3개·기존 HTTP·대상 외 서비스 4개·앱 환경/포트/마운트·전용 비밀/키 파일 해시를 대조했습니다. 사다리 수집 활성과 이지스 실제 AI=false·fallback-only=true·Slack=true·approval/decision=false를 유지했습니다. Slack 채널의 기존 이벤트 5/3/1 메시지 3개만 재확인했으며 새 메시지는 없었습니다. 의도한 사다리 기본 Compose·`.env`의 불변 이미지 고정을 제외한 보호 설정을 보존했습니다.

마지막으로 호스트의 이지스 `deploy-slack.sh`와 사다리 `scripts/deploy-app.sh`를 검증본과 일치하게 설치했습니다. 백업 디렉터리 0700·파일 0600을 확인했으며 소유한 잠금·일회용 bundle·실패 주입 wrapper를 제거했습니다. 운영 앱·비밀·이전 복구 자원은 유지했습니다.

진행 담당의 증거는 Git 제외 `build/verification/deployment-sync/`의 `native-tests.json/log`, `staged-files.json`, 네 `live-*-checks.json`, `production-final.json`, `installed-entrypoints.log`, `slack-after.json`입니다. 독립 자료는 `build/verification/deployment-sync-review/`의 `compose-qa.json`, `workflow-checks.json`, `predeploy-gate.json` 등에 남깁니다. 배포 후 독립 검증자는 읽기 전용 검사 12개로 전체 13개 데이터/DDL·같은 이미지/JAR/WAR·기존 HTTP·인증/관리 경계·전용 키/비밀·환경/격리·기능 플래그·완료 알림·다른 서비스·진입점/백업/잠금 정리를 재확인했습니다. `post-live-checks.json`의 `APPROVE`는 같은 이미지의 운영 적용/복구와 그 후속 조건에 한정하며 원격 CI와 새 CI 이미지는 여전히 검증 대기입니다.

GitHub 원격 CI·GHCR 게시·master push와 새 CI 이미지의 운영 검증은 아직 수행 결과로 확정하지 않았습니다. 새 유료 AI·외부 실행·공개 ingress·전체 화면·장기 가용성 검증도 포함하지 않습니다.
