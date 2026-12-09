# 운영 AI 분석과 Slack의 제한 활성화

이 문서는 [무료 폴백 운영](23-operational-slack.md)에서 제한 AI·승인 대기 구성·정상 Slack으로 전환할 당시의 기록입니다. 당시 사람의 승인 결정·외부 실행은 비활성이었습니다. 이후 `issues`의 승인/실행 적용은 [27 기록](27-operational-github.md), 현재 V8·활성화 요약은 [README 현재 상태](../../README.md#현재-구현과-운영)를 따릅니다. 아래 두 모드의 사전/실제 검증과 당시 비활성 범위는 역사 기록으로 보존합니다.

## 두 모드의 경계

| 항목 | `fallback` | `ai` |
| --- | --- | --- |
| AI / fallback-only | false / true | true / false |
| Slack / 승인 대기 구성 / 승인 결정 | true / false / false | true / true / false |
| 호스트 override | `compose.slack-alerts.yml` | `compose.ai-alerts.yml` |
| 비밀 환경 파일 | 기존 `secrets/app-prod.env` | 기존 파일 + 별도 `secrets/ai-prod.env`, 둘 다 raw |
| 정상 결과 | 무료 폴백 안내 | 검증된 분석→고정 액션/해시→`PENDING_APPROVAL`→정상 Slack 알림 |
| 외부 쓰기/실행 | 실행하지 않음 | 실행하지 않음. 액션은 `NOT_REQUESTED`, 결정 API도 off |

AI 모드의 승인 대기 구성은 [Task 4a](15-task-4a-approval.md)의 자동 저장 단계입니다. 사람의 승인·외부 이슈 생성 권한을 켜는 설정이 아닙니다. [Task 4b](16-task-4b-slack.md)의 정상 알림 의도 인계를 위해 필요하며, 모델의 권고를 실행 권한으로 취급하지 않습니다.

AI override는 OpenAI·`gpt-6-luna`·논리 대상 `operator-review`, 입력/출력 USD 0.10/0.50(100만 토큰당), 월 USD 10·일 USD 0.01·일 생성 **예약 10회**로 고정합니다. 입력 4096·출력 1024의 최대 예약액은 시도당 USD 0.00092160이고 10회는 USD 0.009216입니다. 보정 생성과 생성 전 근거 부족도 예약 횟수에 포함되므로 10개 이벤트의 성공을 보장하지 않습니다. UTC 일/월과 미확정 예약 정책은 [Task 3c](14-task-3c-analysis.md)를 따릅니다. 이 DB의 가드는 동일 제공자 계정의 다른 앱 지출·세금·환율·최종 청구를 제한하지 않습니다.

## 호스트 준비와 배포

기존 Java 21 이미지/JAR·운영 TLS DB·비공개 수집 경로·Slack 비밀은 유지합니다. [AI override](../../deploy/ai-alerts.compose.yml)를 호스트의 `compose.ai-alerts.yml`로 인계하고 [배포 진입점](../../deploy/deploy-slack.sh)을 교체합니다. 기본 Compose·무료 override·`secrets/app-prod.env`를 변경하지 않습니다. `!override`와 raw 병합은 설치된 Compose 5.5.1에서 가짜 키로 직접 확인했습니다.

`secrets`는 현재 배포 사용자 소유 0700, `.env.app`·기존 앱 환경 파일·새 `secrets/ai-prod.env`는 0600을 유지합니다. 새 파일은 현재 사용자 소유 일반 파일이고 심볼릭 링크가 아니어야 하며, `AEGIS_OPENAI_API_KEY=`와 공백 없는 가시 ASCII 1~512자의 키로 된 **한 줄만** 허용합니다. 빈 키·공백·CRLF·중복/추가 설정·잘못된 권한/소유자는 거절합니다. 키는 원문 출력·셸 source·명령 인자·Git·일반 로그로 전달하지 않습니다. 기존 앱 환경에 AI 키를 중복 저장하지 않습니다.

배포 전에 기존 `RECEIVED`/분석 작업·`ANALYZED`/승인 대기·미발송 알림·`UNKNOWN`을 조회하고 처리할 범위를 확인합니다. 완료한 폴백/알림을 지우거나 다시 대기 상태로 바꾸지 않습니다. 최초 제한 활성화는 백로그가 없는 기준선에서 수행하고, 새 합성 대표 1개와 동일 지문의 새 발생 1개로 검증합니다. 정상 AI 결과를 얻지 못하면 폴백 도착과 정상 AI 준비 완료를 구분합니다.

Mac mini의 전용 루트에서 검증한 로컬 image ID·JAR SHA-256을 전달합니다.

```sh
bash ./deploy-slack.sh "$PWD" "$VERIFIED_IMAGE_ID" "$VERIFIED_JAR_SHA256" ai
bash ./deploy-slack.sh "$PWD" "$VERIFIED_IMAGE_ID" "$VERIFIED_JAR_SHA256" fallback
```

기존 세 인자 호출은 무료 모드의 재배포에 유지합니다. 현재 앱이 AI 모드이면 모드를 생략한 호출을 거절해 묵시적 무료 전환을 막습니다. AI 재배포도 네 번째 `ai`가 필요합니다. 두 모드는 같은 `.app-deploy.lock`을 사용하며, 실제 앱의 정확한 5개 플래그와 health가 알려진 모드에 일치해야 시작합니다.

## 실패·중단·복구

진입점은 현재와 목표 모드의 정확한 override·필수 비밀·권한을 검사한 뒤 이전 불변 image ID·모드·override·`.env.app`을 `secrets/deployment-backups/slack.*`에 보관합니다. 앱만 `--no-deps --no-build --pull never`로 적용하고 시작/health 실패·INT·TERM에는 이전 override와 image ID로 복구한 뒤 실패 종료합니다. 같은 AI 이미지의 재배포와 AI↔무료 전환 모두 이전 모드로 복구하며, SIGKILL·호스트 장애는 trap 복구 범위 밖입니다.

AI→무료 복구에서는 AI 전용 환경 파일을 컨테이너에 주입하지 않습니다. 파일 자체는 비공개 호스트에 보존하고 기존 앱 비밀을 덮어쓰지 않습니다. 이미 생성된 `PENDING_APPROVAL`·고정 액션·Slack `SENT`·분석·비용 예약·감사는 그대로 보존합니다. 기능 복구가 과거 과금·외부 전송을 취소하거나 DB 이력을 되돌리는 것은 아닙니다.

현재 AI 모드의 키/override가 유실되면 이전 AI 모드로 복구할 수 없으므로 이 진입점은 변경 전에 거절합니다. 긴급 중단은 같은 잠금의 소유 프로세스를 확인한 운영자가 앱을 먼저 중단하고, 검증한 기본+무료 override와 이전 불변 이미지로 수동 복구합니다. 키를 실행 컨테이너에서 추출하거나 다른 서비스 비밀로 대체하지 않습니다. 이 수동 경로는 자동 롤백 성공으로 보고하지 않으며, 앱 중단·무료 재시작·키 미주입·health와 데이터 보존을 직접 확인해야 합니다.

## 검증과 실제 적용 상태

2026년 12월 8일 배포 파일의 사전 검증을 마쳤습니다. 기존 9개 시나리오를 보존하고 모드 전환·AI 재배포·묵시적 하향 전환 거절·키/권한·override·모드별 실패/TERM 복구·비밀 비노출을 검증했습니다. 제품 Java·V1~V6·기존 앱 비밀은 변경하지 않았습니다.

- 최초 Mac 대역 38개는 통과했지만 독립 NUL 입력 검사에서 일부 awk가 NUL을 무시해 키 검사를 통과하는 문제를 찾았습니다. 원본과 가시 ASCII/LF만 남긴 결과를 출력 없이 바이트 대조하도록 보완하고 NUL 회귀 1개를 추가해 39개를 검증했습니다. 이후 실제 Docker CLI의 추가 마지막 개행이 모드 판정을 막는 경계를 발견해 빈 행만 제거하고 실제 개행을 재현하는 회귀를 추가했습니다. 최종 Mac Bash 3.2·Python 3.9의 **11메서드·40시나리오**는 실패/오류/건너뜀 0·exit 0이며, 실제 Docker 출력과의 모드 판정도 확인했습니다.
- 별도 control 검사 8개(공백·TAB·CRLF·NUL·DEL·비ASCII 거절, 512자 허용, 잘못된 모드 거절)와 실제 Compose 5.5.1 검사 10개도 모두 통과했습니다. 고정 비용/플래그·기존 DB/Slack·보안/포트·복구 override의 상대 경로·무료 모드 키 미주입을 확인했습니다. raw 값의 `$$`는 config 직렬화 표현이며, 가짜 키로 **시작하지 않은** 전용 컨테이너 1개를 생성해 실제 환경 원문 일치를 확인한 뒤 제거했습니다. 네트워크/포트/마운트·실제 비밀·운영 컨테이너 시작은 이 검사에 사용하지 않았습니다.
- 동일 앱 이미지의 별도 TLS/MySQL에서 실제 AI→승인 대기 구성을 확인했습니다. 생성 1회·입력 1224/출력 177토큰·계산 지출 USD 0.00021090을 `CONFIRMED` 정산하고 잔여 예약 0을 확인했습니다. `PENDING_APPROVAL` 버전 2·고정 액션 `NOT_REQUESTED` 버전 0·정규 해시·정상/폴백 알림 의도 각각 `PENDING`/전송 0·상태 이력 7개, 중복/근거 부족/마스킹/재시작의 helper 15개 검사와 독립 사후 21개 검사가 모두 통과했습니다. 한 합성 사례의 근거·가설 표현 확인이며 일반 진단 정확도나 제공자 최종 청구를 검증한 결과는 아닙니다.
- 독립 사후 검사에서 기존 6서비스·운영 13테이블 데이터/DDL·보호 설정/플래그가 사전 기준선과 동일하고, 소스/테스트/설정 107파일·helper 불변 및 격리 자원 부재를 직접 확인했습니다. 최종 배포 런타임 3파일 manifest SHA-256은 `621f2751b5ad05ffa0725886d472a33ba86c1f84933f0722138f188baf676770`입니다. 증거는 Git 제외 `build/verification/operational-ai/`의 `runtime-manifest.json`, `native-compose-review.json`, `actual-docker-mode-review.json`, `live-state.json`, `qa-post-review.json`과 기준선 대조 기록입니다.

## 운영 적용과 종단 검증

사용자의 명시적 승인 후 전용 AI 키를 별도 0600 파일로 설치하고, 같은 앱 이미지/JAR에 `ai` 모드를 적용했습니다. 기존 `secrets/app-prod.env`의 DB·Slack 비밀과 수집 출처/키는 유지했습니다. 현재 운영은 **AI=true·fallback-only=false·Slack=true·승인 대기 구성=true·승인 결정=false**, 고정 모델/대상과 월 USD 10·일 USD 0.01·일 생성 예약 10회입니다.

- 첫 배포 시도는 Docker 출력의 추가 개행 때문에 모드 사전 판정에서 실패했습니다. 앱/이미지/모드 교체 전에 종료했고 기존 6서비스·운영 13테이블·보호 설정은 변경하지 않았습니다. 빈 행만 제거한 최종 진입점을 실제 CLI·Mac 전체/Compose로 다시 검증한 뒤 두 번째 적용이 exit 0으로 성공했습니다. 자동 맹목 재시도를 하지 않았으며, 최종 진입점 SHA-256 `b1155e888569c47efc971a53e48aa56cf9742ceede1b7dd65feece6f048546f0`을 호스트에 0700으로 설치하고 이전 파일을 비공개 백업에 보존했습니다.
- 운영 이미지 `sha256:5ee5c34e9730d7038277c5e410bb476d87ed2dcfba51c33b951220db75f96f15`·JAR SHA-256 `7b27c34a35dc07546ff0311c941fc3a9f7594614bcc605477889f9470a8cfd10`은 그대로입니다. 실제 사다리 WAR의 동일 수집기를 별도 JVM에서 호출해 **가상 예외** 대표 1개를 전송했습니다. 실제 Servlet 장애나 사용자 요청 오류를 유발한 검사는 아닙니다.
- 대표 이벤트 9는 `PENDING_APPROVAL` 버전 2·AI 분석 5·고정 액션 1의 `NOT_REQUESTED` 버전 0으로 확정됐습니다. `APPROVAL_REQUEST` 알림은 `SENT`·전송 시도 1입니다. 다른 발생 ID의 이벤트 10은 `DUPLICATED` 버전 1·그룹 횟수 2이며 기존 600초 만료 시각을 연장하지 않았습니다. 추가 AI 작업/생성과 알림은 0, 사람의 승인/결정·외부 이슈 생성/실행도 0입니다.
- 운영 생성 1회·보정 0회, 입력 1172·출력 192토큰의 사용량으로 계산한 USD 0.00021320을 `CONFIRMED` 정산했습니다. 일/월 각각 예약 횟수 1·잔여 예약 0·확인 지출 USD 0.00021320이며 둘을 합산하지 않습니다. 제공자 최종 청구 대조는 미실행입니다.
- 연결된 Slack 도구로 `#sadari-전체`의 이벤트 9 메시지 [1개](https://sadari-zhk1100.slack.com/archives/C0BKUEFJ2DD/p1796733150138569)를 직접 확인했습니다(2026-12-08 21:32:30 KST). 이벤트 10의 별도 메시지는 없고 이지스 앱만 재시작한 뒤에도 같은 메시지 식별자 1개를 유지했습니다. 소유한 호스트/사다리 컨테이너의 공개 검증 helper만 정리하고 업무 기록·키는 보존했습니다.

최종 운영 조회는 이벤트 10개(기존 폴백 4·승인 대기 1·중복 5), 완료 작업/분석 각 5개(폴백 4·AI 1), 그룹 5개·발생 합계 10, 상태 이력 21개, `SENT` 알림 5개, `NOT_REQUESTED` 액션 1개·결정 0개입니다. 기존 완료 업무 행은 보존했고 출처는 활성 1개·키 버전 1/출처 버전 0을 유지합니다. 실행·조회 증거는 Git 제외 `build/verification/operational-ai/`의 `production-deploy-result-v2.json`, `installed-entrypoint.json`, `canary-state.json`, `final-checks.json`, `production-final-counts.json`, `slack-first-receipt.json`, `slack-final-receipt.json`에 보관합니다.

최종 독립 실운영 검증은 **43개 검사 모두 통과·exit 0**, 판정은 `APPROVE_LIMITED_PRODUCTION_AI_SLACK_CANARY`입니다. 인증된 이벤트 9/10의 안전 DTO·보안 헤더, 실제 Slack 1개·중복/재시작 무추가, 사용량/비용과 위 통계를 직접 대조했습니다. 대상 외 5서비스·운영 13테이블 DDL/기존 업무 행·원래 비밀/라우트/포트 보존, 새 키/override 0600·진입점과 백업 디렉터리 0700, health·HTTP 상세 로그 off·결정 off·잠금/helper 부재도 확인했습니다. 근거는 같은 증거 디렉터리의 `postproduction-review.json`, `production-final-independent.json`, 설정 대조 기록, `slack-independent-receipt.json`, `safe-production-views-independent.json`입니다.

이번 결과는 운영 수신 경로와 실제 WAR 수집기의 가상 입력에 대한 단일 종단 검증입니다. 자연 발생 장애·Servlet 오류 유발·다양한 사례/장기 진단 품질·전체 Gradle test/build·전체 MySQL 통합·새 원격 CI는 실행하지 않았습니다. 사람의 승인 결정은 off이고 외부 실행기는 미구현이며, 공개 경로는 활성화하지 않았습니다.
