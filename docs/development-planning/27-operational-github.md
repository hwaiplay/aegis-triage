# 운영 GitHub 연결과 사람의 승인·이슈 실행 검증

이 문서는 당시 V7 적용/검증 기록을 보존합니다. 이후 현재 V8·guard-aware 앱·암호화 백업/두 격리 복원과 정리 운영 상태는 [30 보관 정리](30-retention-cleanup.md)를 따릅니다.

[Task 5b·5c](26-task-5bc-execution.md)의 구현을 사다리 운영에 연결하는 별도 배포 절차입니다. 제품 기본값은 실행 off입니다. 배포 파일 준비, 격리 검증, 운영 V7 적용, 새 제안 생성, 사람의 승인, 실제 이슈 생성은 각각 증거를 남기며 구분합니다. 기존 [제한 AI·Slack 운영](25-operational-ai.md)의 완료 기록을 새 기능의 운영 검증으로 취급하지 않습니다.

## 고정 대상과 권한

- 출처는 `SADARI`, 서버 결정 actor는 `operator`, 논리 대상은 `sadari-github-issues-v1`입니다. 허용 저장소는 공개 `hwaiplay/sadari`, 불변 숫자 ID는 `1169851604`입니다. 저장소 이름과 ID를 함께 검증하며 다른 저장소로 우회하지 않습니다.
- 실행 종류는 GitHub **Issues에 새 이슈 생성** 하나입니다. 코드·README·PR 수정 권한을 주지 않습니다. 기존 v1 제안은 소급 실행하지 않고, 목적지와 본문이 결속된 새 v2 제안만 사람이 승인할 수 있습니다.
- GitHub Fine-grained PAT는 해당 저장소의 Issues 쓰기에 필요한 범위로 발급합니다. CLI·연결 도구의 자격을 재사용하지 않습니다. 저장소 읽기 성공은 이슈 쓰기 권한의 실증이 아닙니다.
- 운영 실행 허가는 UTC 하루 `1`회입니다. 실패·`UNKNOWN`도 이미 소비한 허가를 되돌리지 않습니다. 불명확한 전송 결과는 자동 재전송하거나 카운터를 초기화하지 않습니다.

## 네 가지 명시 모드

| 모드 | AI / 무료 폴백 | Slack / 제안 구성 | 결정 / 실행 | 목표·비밀 |
| --- | --- | --- | --- | --- |
| `fallback` | false / true | true / false | false / false | 무료 알림, 기존 앱 비밀만 |
| `ai` | true / false | true / true | false / false | `operator-review`, 앱+AI 비밀 |
| `bind` | true / false | true / true | false / false | 새 GitHub v2 제안, 앱+AI 비밀만 |
| `issues` | true / false | true / true | true / true | 같은 불변 대상, 앱+AI+전용 GitHub 비밀 |

새 소스 [bind override](../../deploy/github-bind.compose.yml)는 호스트 `compose.github-bind.yml`, [issues override](../../deploy/github-issues.compose.yml)는 `compose.github-issues.yml`로 인계합니다. 기존 호스트 `compose.app.yml`·`compose.ai-alerts.yml`·`compose.slack-alerts.yml`의 해시는 보존합니다. `bind`와 `ai`는 플래그가 같으므로 목표/저장소/출처/actor/상한까지 확인해 구분합니다. 새 두 모드는 실행 플래그를 포함한 여섯 플래그를 명시해야 합니다.

AI 설정은 기존 OpenAI `gpt-6-luna`, 입력/출력 100만 토큰당 USD 0.10/0.50, 월 USD 10·일 USD 0.01·일 생성 예약 10회를 유지합니다. GitHub 연결 때문에 비용 상한을 늘리지 않습니다. 제공자 계정 전체의 청구 한도를 보장하는 설정은 아닙니다.

```sh
bash ./deploy-slack.sh "$PWD" "$VERIFIED_IMAGE_ID" "$VERIFIED_JAR_SHA256" bind
# 아래 전환은 공개할 고정 제안에 대한 사람의 명시적 승인 이후에만 수행
bash ./deploy-slack.sh "$PWD" "$VERIFIED_IMAGE_ID" "$VERIFIED_JAR_SHA256" issues
```

모드 생략은 기존 무료 배포에만 허용합니다. 기존 ai/bind/issues에서 생략하면 거절합니다. 기존 ai/fallback의 실행 환경 변수가 없더라도, GitHub 키·실행 결속·결정 역할 설정이 없는 정확한 구형 off 구성에 한해 off로 판정합니다. 이는 검증한 기존/새 이미지의 실행 기본 off와 함께 사용하는 호환 규칙이며 임의의 미래 이미지 기본값을 신뢰한다는 뜻은 아닙니다. 숨은 실행 true·중복 플래그·목표 변경·직접 실행 토큰·설정 주입 환경은 알려진 모드로 인정하지 않습니다.

## 비밀과 배포 복구

`secrets/github-prod.env`는 배포 사용자 소유의 일반 파일 0600이며 `AEGIS_GITHUB_TOKEN=github_pat_...` 한 줄만 허용합니다. 가시 ASCII의 허용 접두사/문자·길이를 검사하고 CRLF·NUL·공백·중복/추가 설정·심볼릭 링크·잘못된 소유자/권한은 거절합니다. 이 형식 검사가 토큰 권한/만료 검증을 대신하지 않습니다. 부모 `secrets`는 같은 사용자 소유 0700입니다. AI 전용 파일도 기존 한 줄·권한 검사를 유지합니다.

기존 앱 비밀 파일에는 AI/GitHub 키, `AEGIS_EXECUTION_*`, `AEGIS_DECISION_*`, Spring 설정 주입·JVM 옵션(`JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS`, `_JAVA_OPTIONS`)을 넣지 않습니다. `AEGIS_EXECUTION_TOKEN` 직접 별칭도 금지합니다. `bind`에는 GitHub 비밀 파일을 주입하지 않으며, 실제 Docker 환경 확인은 두 토큰 이름의 값 존재 여부만 판정하고 원문은 출력하지 않습니다. 토큰은 명령 인자·셸 source·일반 로그·Git·문서에 기록하지 않습니다.

[배포 진입점](../../deploy/deploy-slack.sh)은 기존 `.app-deploy.lock`을 공유합니다. 정확한 현재/목표 override·필요한 비밀·health·불변 image ID/JAR SHA를 먼저 검사하고 이전 모드/override/`.env.app`/image ID를 비공개 백업합니다. 앱만 `--no-deps --no-build --pull never`로 바꾸며 시작·health 실패나 INT/TERM 시 이전 모드와 이미지로 복구합니다. 현재 issues에서 빠져나갈 때도 이전 모드 복구에 필요한 GitHub 비밀이 있어야 자동 전환합니다. SIGKILL·호스트 장애는 trap 범위 밖이며 운영자가 확인합니다. 기능을 끄더라도 이미 생성한 공개 이슈·감사·비용·DB 기록을 되돌리지는 않습니다.

## V7 적용과 승인 전 운영 검증 순서

1. 운영 V6의 앱/DB·다른 5서비스·업무 행/DDL·개인 비밀/라우트/포트·활성 작업을 읽기 전용 기준선으로 기록합니다. 기존 v1 승인 대기와 완료 알림은 변경하지 않습니다.
2. 비공개 최종 백업을 호스트 밖에 복사하고 ACL을 확인합니다. 격리 DB에 복원한 뒤 V7·최소 권한·새 이미지 시작과 **V7에서 기존 이미지의 기능 off 호환**을 검증합니다. Flyway clean/repair·FK 해제·운영 DB 복원·볼륨 삭제·prune은 사용하지 않습니다.
3. 같은 앱 배포 잠금의 소유자를 확인하고 작업이 진행 중이면 기다립니다. 이지스 앱만 중단한 유지보수 구간에 최종 백업·V7 migrate/validate·최소 권한을 적용합니다. 먼저 기존 이미지로 V7 health를 확인해 앱 복구 기준을 만든 뒤 새 이미지를 `bind`로 전환합니다. 다른 서비스와 사다리 WAR/수집기는 바꾸지 않습니다.
4. 새 합성 발생 한 건으로 v2 `PENDING_APPROVAL`, 고정 제목/본문/hash, Slack 전달을 확인합니다. AI 추가 생성·중복 이슈가 생기지 않도록 단계/발생 ID를 고정하고 결과를 보존합니다.
5. 결정 off 음성 검사는 존재하지 않는 유효 long ID `9223372036854775807`와 빈 JSON으로 수행합니다. 인증된 경로의 `403`을 확인하되 실제 승인 대기 건에 유효한 승인 본문을 보내지 않습니다. 설정 실수로 결정이 켜져도 이 검사는 업무 감사/결정을 만들 수 없어야 합니다.
6. 사용자에게 **공개 저장소·고정 제목과 본문 전체·이벤트 ID/버전·액션 ID·제안 hash**를 보여주고 명시적 승인을 기다립니다. 그 전에는 issues 모드·실제 승인 API·이슈 생성 테스트를 실행하지 않습니다.
7. 승인받은 정확한 제안만 issues 전환 후 결정 API로 승인합니다. 실행 결과·이슈 URL·허가 1회·재전송/재시작 무추가·다른 서비스 보존을 확인합니다. 실패/UNKNOWN이면 자동 재시도하지 않고 안전 조회/수동 확인으로 넘깁니다.

## 준비 및 검증 기록

2026년 12월 9일 배포 스크립트 사전 검증을 실행했습니다. Mac Bash 3.2·Python 3.9에서 `bash -n`과 대역 **18메서드·99시나리오**, 추가 제어 문자/최대 길이/잘못된 모드 검사 8개를 모두 통과했습니다(exit 0, 실패·오류·건너뜀 0). 기존 40개 시나리오를 보존하고 네 모드 전환·이전 모드/이미지 복구·TERM·잘못된 GitHub 키/권한/소유자/링크·결속 변경·숨은 실행/별칭·알 수 없는 실행 설정·공유 잠금 검사를 추가했습니다. 마지막 JVM 회귀는 `_JAVA_OPTIONS`를 통한 직접 시스템 속성 주입도 차단합니다.

실제 Compose 5.5.1의 가짜 키 병합 검사 18개도 모두 통과했습니다. 두 새 모드의 여섯 플래그·고정 대상/비용·bind의 두 토큰 이름 미주입·issues 전용 키·기존 DB/Slack/보안/포트·백업 override의 상대 경로를 확인했습니다. raw 환경 값은 네트워크/포트/마운트 없는 **시작하지 않은** 전용 컨테이너 1개에서 확인한 뒤 제거했습니다. 실제 비밀을 쓰거나 운영 앱/DB를 변경한 검사는 아닙니다. 별도 가짜 Compose fixture도 제거했습니다.

추가로 실제 Docker의 필터 템플릿을 가짜 설정의 미시작 컨테이너에서 직접 실행했습니다. 기존 ai/fallback의 실행 변수 누락·여섯 플래그의 네 모드·알 수 없는 실행/GitHub/결정 설정·토큰 별칭/설정 주입·bind의 숨은 키·issues의 키 누락·저장소 변경 등 16개를 모두 통과했습니다. 컨테이너 16개는 각각 네트워크/포트/마운트 없이 생성만 하고 제거했습니다. 실제 비밀이나 실행 중인 운영 컨테이너는 사용하지 않았습니다.

실행 helper와 파일별 SHA-256은 Git 제외 `build/verification/github-mode-self/`의 `native-self.py`, `staged-files.json`, `remote-selftest.py`, `native-compose-selftest.json`, `docker-self.py`, `actual-docker-selftest.json`에 기록합니다. 이 결과는 구현 담당의 검증이며 독립 승인과 구분합니다. 기존 Java/Gradle/V1~V7은 변경하지 않았으며, 제품 기본 155개·MySQL 105개/build의 기존 승인 범위를 이번 배포 스크립트 검증으로 대체하지 않습니다. 광범위한 제품 검사는 재실행하지 않았습니다.

최종 독립 검증도 동일한 **18메서드·99시나리오 + 제어 검사 8개 + Compose 18개 + 실제 Docker 16개**를 통과했습니다(exit 0). `_JAVA_OPTIONS` 보완 전 승인은 최종 파일 해시의 승인으로 대체했습니다. 근거는 Git 제외 `build/verification/operational-github-review/`의 `runtime-authorized.json`, `runtime-native-review.json`, `runtime-docker-review.json`입니다. 이 승인은 배포 파일/문서의 검증이며 운영 변경 권한과 실제 실행 결과는 별도입니다.

## 실제 완료한 사전 준비

운영 V6의 13개 테이블(Flyway 포함)에 대한 72,371바이트 백업을 호스트 0600 파일과 호스트 밖 비공개 복사본으로 보존하고 SHA-256 일치를 확인했습니다. 백업 중 출처 DB는 변경되지 않았으며 앱도 중단하지 않았습니다. 비공개 보관과 원본 유지 근거는 `build/verification/operational-github-read/backup.json`에 있습니다. 이 백업은 이후 유지보수 직전 최종 백업을 대신하지 않습니다.

승인된 기존 JAR SHA-256 `f9651eb8c8503819c1051fe164a699dcfb04b04d9df9101a56ae23293caea015`로 새 불변 이미지 `sha256:603d073fcec665d34b031434fef13dd87e63cc64474c3e2f95cc4e92b2eef4db`를 준비했습니다. 이미지 준비는 운영 앱 교체 완료를 뜻하지 않습니다. 준비 단계와 공개 파일 해시는 Git 제외 `build/verification/operational-github/state.json`에 기록합니다.

격리 복원 비교에서는 원본 메타데이터 조회 클라이언트가 한글 DDL 주석을 `?`로 바꾸어 전송한 차이를 발견했습니다. 테이블 목록·데이터 체크섬·Flyway 이력·업무 컬럼은 일치했고, DDL 차이는 기존 문자셋의 치환 결과와 정확히 일치했습니다. 원래 백업/영수증은 유지하고 `utf8mb4`로 다시 읽은 원본 스키마 증거를 별도 부록으로 결속했습니다. 비교에서 DDL을 제외하거나 운영 스키마/데이터를 수정한 해결은 아닙니다. 근거는 `operational-github-review/restore-transport-diagnosis.json`과 `operational-github-read/backup-utf8-schema.json`이며, 두 경로의 기준 디렉터리는 `build/verification/`입니다.

## 승인 전 운영 V7·bind 적용 기록

2026년 12월 9일(KST), 비공개 운영 수신 경로를 유지한 채 아래 범위까지 적용했습니다. 당시 단계는 `awaiting-human`이었으며 `issues` 활성화·실제 승인 API 호출·GitHub 이슈 생성은 아직 수행하지 않았습니다.

- 격리 복원에서 원본 UTF-8 스키마/체크섬 일치를 확인하고 V7 migrate/validate를 통과했습니다. V7의 업무 15개 테이블·195개 컬럼(Flyway 포함 16테이블)에서 기존 이미지와 새 이미지 모두 health·인증 조회 200·미인증 401·결정 off 403을 확인했고 DB는 변경되지 않았습니다. 기존 이미지에는 실행기가 없고 새 JAR의 실행 기본값은 off입니다. 격리 QA는 유료 호출 0이며 소유한 앱/DB/네트워크를 정리했습니다. 근거는 `qa-result.json`, `qa-migrate-validate.log`입니다.
- 운영 유지보수에서는 이지스 앱만 중단하고 0600 최종 백업과 호스트 밖 비공개 복사본의 동일 SHA-256·개인 ACL을 확인했습니다. V7 migrate/validate는 exit 0, 업무 15개 테이블·195개 컬럼이며 원래 업무 12개 테이블의 체크섬을 보존했습니다. V7에서 기존 이미지의 health를 먼저 확인한 뒤 새 이미지로 전환했습니다. 근거는 `state.json`의 `final-backup`, `maintenance-final-metadata.json`, `production-v7-migrate-validate.log`입니다.
- 승인 전 bind의 새 이미지/JAR는 위 준비 기록과 동일했습니다. `bind`의 AI/Slack/제안 구성은 true, 무료 폴백/사람의 결정/외부 실행은 false이고 health가 정상입니다. GitHub PAT는 배포 사용자 소유 0600 비공개 호스트 파일에 보관하지만 실행 컨테이너에는 `AEGIS_GITHUB_TOKEN`·`AEGIS_EXECUTION_TOKEN` 어느 이름으로도 주입하지 않았습니다. 토큰 설치가 실행 허가는 아닙니다. 기존 앱 비밀·호스트 기본/AI/무료 Compose·수집 경로와 대상 외 5서비스를 보존했습니다.
- 이번 운영 검증은 **직접 합성 웹훅**으로 수행했습니다. 사다리 WAR 송신기를 호출하거나 실제 사용자 장애를 유발한 검사가 아닙니다. 이벤트 11은 AI 분석 6·분석 버전 1, `PENDING_APPROVAL` 이벤트 버전 2, 새 v2 액션 2·액션 버전 0·`NOT_REQUESTED`로 확정했습니다. 알림 6은 `APPROVAL_REQUEST`·`SENT`·시도 1이며 다른 발생 ID의 이벤트 12는 `DUPLICATED`·그룹 횟수 2로 연결됐습니다. 이벤트 12에는 분석/액션/알림을 추가하지 않았습니다. 기존 이벤트 9/v1 제안은 유지했습니다.
- 독립 조회에서 이 합성 대표의 AI 생성 시도 1개가 `CONFIRMED`, 모델 `gpt-6-luna`, 입력 1,273·출력 192토큰, 앱 설정 단가에 따른 저장 비용 USD 0.00022330임을 확인했습니다. 이는 앱의 사용량/비용 기록이며 제공자 최종 청구 대조가 아닙니다. 사람의 결정·외부 실행·실행 허가 소비는 모두 0입니다. 근거는 `build/verification/operational-github-review/post-live-read.json`입니다.

승인 전 공개 대상은 `hwaiplay/sadari` Issues이고, 고정 승인 대기 대상은 이벤트 11/기대 버전 2·분석 버전 1·액션 2입니다. 고정 제목/본문·불변 대상·액션 hash와 별도 preview hash를 `public-issue-preview.json`에 보존했습니다. 이 문서가 사람의 승인을 대신하지 않습니다. 사용자에게 정확한 공개 본문을 보여주고 명시적 승인을 받기 전까지 bind·결정/실행 off 상태를 유지했습니다.

검증용 helper는 실제 환경에 맞춰 SQL 클라이언트의 UTF-8 메타데이터 전송, 격리 앱용 내부 네트워크와 loopback 관리 포트, 호스트 경로, 백업 라벨 검사를 보완했습니다. 각 실패에서는 원인을 확인하고 소유 자원을 정리하거나 기존 앱을 복구한 뒤 검증했습니다. 백업 라벨 사전 검사 실패는 V7/백업 실행 전 안전 중단한 기록을 유지하며, 재시도를 자동 실행하지 않았습니다. FK 해제·운영 복원·Flyway repair·임의 업무 행 삭제로 통과시키지 않았습니다. 관련 근거는 `net-probe-result.json`, `maintenance-safe-abort.json`, `maintenance-retry-proof.json`과 독립 helper 승인 기록입니다.

별도 경로를 명시하지 않은 위 JSON/로그는 Git 제외 `build/verification/operational-github/`에 있습니다. 공개 경로·자연 발생 장애의 장기 품질·실제 GitHub 쓰기·사람의 결정/외부 실행·제공자 최종 청구는 위 승인 전 검증 범위 밖이었습니다. 기존 제품 Java/Gradle/V1~V7 파일은 변경하지 않았고 광범위한 Gradle 제품 테스트도 다시 실행하지 않았습니다.

최종 독립 운영 판정은 `APPROVE_COMPLETED_PREHUMAN_ROLLOUT`입니다. 실제 적용 상태·무키 bind·JVM 주입 부재·기존 v1 의미 보존·대상 외 5서비스·결정/실행/허가 0을 재확인했습니다. 근거는 `build/verification/operational-github-review/FINAL_PREHUMAN_REVIEW.json`입니다. 이는 **사람의 승인 전까지 완료한 운영 범위**의 승인으로, 향후 이슈 생성이나 결정 호출에 대한 사용자 승인이 아닙니다. 이 승인 전 시점의 운영 helper 허용 범위도 공개 제안 조회(`preview`)만 남기고 운영 쓰기는 제외했습니다.

## 사람의 승인 후 실제 이슈 1건 생성

사용자가 공개 저장소와 고정 제목/본문을 확인하고 명시적으로 승인한 뒤 `issues`로 전환했습니다. 현재는 AI/Slack/제안 구성/승인 결정/외부 실행이 true, 무료 폴백은 false이며 전용 GitHub PAT를 실행 컨테이너에 주입합니다. 기존 이미지/JAR·비용 상한·UTC 일 실행 상한 1회는 유지합니다. 모든 후속 제안도 각각 사람의 명시적 승인을 받아야 하며 이번 승인을 포괄 실행 권한으로 사용하지 않습니다.

이벤트 11·기대 버전 2·분석 버전 1·액션 2의 승인 API를 호출해 `APPROVED` 이벤트 버전 3·결정 1·액션 버전 1을 저장했습니다. 실행 1은 `SUCCEEDED`/`ISSUE_CREATED` 버전 2로 확정됐고 [사다리 GitHub 이슈 #60](https://github.com/hwaiplay/sadari/issues/60)이 생성됐습니다. GitHub 연결 도구로 저장소 숫자 ID `1169851604`, 승인한 제목/본문과 단일 실행 UUID 표식을 대조했습니다. 대상은 직접 합성한 테스트 사건이며 실제 사용자 장애나 사다리 WAR 송신기 검증으로 확대 해석하지 않습니다.

같은 승인 재전송은 200으로 최초 결정 영수증을 반환했습니다. 이지스 앱만 재시작한 뒤에도 실행 행 1개·UTC 일 허가 소비 1회를 유지했고 추가 이슈를 만들지 않았습니다. 검증 중 신규 수집 증가와 대상 외 서비스 변경도 없었으며 카운터나 완료 상태를 초기화하지 않았습니다. 실행 결과와 재전송/재시작 단계는 `build/verification/operational-github/one-issue-result.json`, `state.json`에 보관합니다. 이 결과는 합성 제안 1건의 승인·실행·중복 방지 검증이며 다양한 장애의 진단 품질·장기 운영·제공자 최종 청구를 보장하지 않습니다.

최종 독립 판정은 `APPROVE_COMPLETED_HUMAN_APPROVED_ISSUE_ROLLOUT`입니다. 이벤트 11의 이력 `RECEIVED` 0 → `ANALYZED` 1 → `PENDING_APPROVAL` 2 → `APPROVED` 3, 현재 액션 2의 `SUCCEEDED` 버전 3·실행 1의 `SUCCEEDED` 버전 2·결정 감사 1개를 대조했습니다. 결정 감사의 당시 액션 버전 1/`WAITING` 영수증은 현재 실행 완료 상태와 별도로 보존합니다. AI 사용량/비용·Slack SENT 시도 1·기존 이벤트 9·대상 외 5서비스·기존 비밀/기본 설정 보존도 확인했습니다. 실행 허가 1회에 활성 lease는 없고 재전송/앱 재시작 후 추가 실행은 없습니다. 근거는 `build/verification/operational-github-review/FINAL_POSTHUMAN_REVIEW.json`이며, 실제 GitHub 쓰기 권한과 정확한 공개 본문도 연결 도구의 독립 조회로 검증했습니다. 운영 helper 허용 단계는 빈 목록으로 닫았습니다.

앞선 배포 커밋 `4e406e0`의 GitHub Actions Verify #15도 성공했습니다. 이번 후속 변경은 실제 결과를 반영한 문서 변경이며 앱·런타임·스키마·운영 helper를 변경하지 않습니다.
