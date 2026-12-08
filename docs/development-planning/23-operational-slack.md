# 무료 폴백과 운영 Slack 알림

아래는 최초 무료 폴백 활성화 당시의 기록입니다. 이후 제한 AI·승인 대기 구성·정상 Slack으로 전환한 현재 운영과 모드별 복구는 [25 운영 AI](25-operational-ai.md)를 따릅니다.

기준일: 2026년 12월 8일 KST. 사다리 운영 오류를 유료 AI 호출 없이 Slack으로 알리는 명시적 폴백 모드를 배포했습니다. 기존 합성 대기 대표 2개와 실제 사다리 수집기로 보낸 새 합성 대표 1개를 채널에서 확인했습니다. 같은 오류의 새 발생은 횟수만 집계하고 추가 알림을 만들지 않았으며, 이지스만 재시작한 뒤에도 완료 알림을 재발송하지 않았습니다. 검증용 합성 오류와 자연 발생한 운영 장애는 구분합니다.

후속 재배포는 [24 배포 인계](24-deployment-sync.md)의 Slack 모드 고정 진입점과 불변 이미지/설정 복구를 사용합니다. 아래의 수동 명령과 CI 미통합 표기는 최초 활성화 단계의 기록이며 원격 CI 실행이나 신규 배포 증거로 확대하지 않습니다.

## 처리와 통제

`사다리 오류 → 인증/마스킹/멱등성/600초 중복 판정 → RECEIVED 대표 작업 → AI_DISABLED 폴백 → Slack 알림`을 사용합니다. 분석 작업의 기존 선점·출처·보관 기한·실행 UUID/버전 fencing을 유지하고, 시도/비용 예약과 컨텍스트 토큰 계산·LLM 생성 전에 안전한 폴백을 확정합니다. 신규 대표는 `FALLBACK_COMPLETED`, 액션은 없음이며 분석 결과·상태 이력·알림 의도를 기존 트랜잭션에서 함께 저장합니다. 저장 실패를 성공으로 표시하지 않습니다.

`DUPLICATED`와 동일 전송 replay에는 새 분석 작업·알림을 만들지 않습니다. 활성 600초 구간의 대표가 이미 폴백 종료여도 새 중복은 횟수만 누적합니다. 쿨다운 만료 뒤 다른 발생 ID의 새 대표에는 별도 알림이 생길 수 있습니다. 첫 전송 본문/해시 고정 뒤 중복 횟수가 바뀌어도 같은 Slack 본문을 재사용하므로 표시 횟수는 전송 준비 시점 기준입니다.

유료 AI 기능과 폴백 전용 기능은 함께 활성화할 수 없습니다. 폴백 전용은 API 키·액션 대상이 필요 없으며 `AI_DISABLED`를 모델 오류나 진단 결과로 표시하지 않습니다. 심각도·신뢰도·원인 가설·승인 액션을 만들어내지 않습니다. 이후 AI를 켜더라도 이미 종료한 폴백 사건을 자동 재분석하지 않습니다.

폴백 전용에 사용하지 않는 AI 키가 설정돼 있더라도 활성 모드의 키 형식과 모델/대상 식별자에 알려진 키가 복제됐는지 검사합니다. 잘못된 설정은 값 없는 고정 오류로 거절하며 비밀을 `Snapshot`이나 provenance에 옮기지 않습니다. provenance의 provider/model은 구성 당시 설정값이며 외부 호출의 증명이 아닙니다. 실제 폴백 경로는 `kind=FALLBACK`, `AI_DISABLED`와 시도/사용량 기록으로 구분합니다.

이 모드는 기존 `RUNNING` 작업의 불명확한 외부 호출을 무료 실패로 바꾸는 수단이 아닙니다. 재시작 복구의 `LLM_RESULT_UNKNOWN`과 출처 해제 `SOURCE_DISABLED`가 우선하며, 과거 예약/비용은 보수적으로 유지합니다. 신규 폴백 작업에는 시도 행·월/일 예산 행·비용 예약이 생기지 않지만, 전역 직렬화 gate 행의 버전/시각은 선점·해제에 따라 바뀝니다.

Slack 전달은 [Task 4b](16-task-4b-slack.md)의 전역 동시 1개·최소 간격·429 제한 재시도·UNKNOWN 자동 재발송 금지·마스킹/고정 본문 기준을 그대로 따릅니다. 실패가 접수나 폴백 저장을 되돌리지 않으며 사람의 승인·외부 실행을 허용하지 않습니다.

## 설정과 운영 적용

| 설정 | 기본값·운영 선택 |
| --- | --- |
| `AEGIS_AI_ENABLED` | 기본 false, 이번 운영도 false |
| `AEGIS_AI_FALLBACK_ONLY` | 기본 false, 이 모드를 선택할 때만 true |
| `AEGIS_NOTIFICATION_ENABLED` | 기본 false, 현재 운영 true·실제 Slack 전달 확인 |
| `AEGIS_SLACK_WEBHOOK_URL` | 기존 사용자가 저장한 전용 앱 웹훅. 비밀 파일/환경으로만 주입 |
| `AEGIS_APPROVAL_ENABLED` / `AEGIS_DECISION_ENABLED` | false 유지 |

기본 [앱 Compose](../../compose.app.yml)는 기능 off 기준선으로 보존합니다. 운영에서는 [Slack override](../../deploy/slack-alerts.compose.yml)를 명시적으로 함께 사용합니다. override는 기능 선택만 담고 웹훅 원문·API 키·DB 자격 증명은 포함하지 않습니다. 이지스 호스트의 기존 `secrets/app-prod.env`에 제한 권한 0600으로 Slack 비밀을 주입하며, 원문 URL을 argv·Git·로그·채팅에 출력하지 않습니다. 사다리의 계정·비밀·배포 파일을 복사하지 않습니다.

Mac mini의 이지스 실행 루트에서 검증한 이미지 ID를 `.env.app`에 고정한 뒤 다음 형태로 적용합니다.

```sh
docker compose --env-file .env.app -f compose.app.yml -f compose.slack-alerts.yml config --quiet
docker compose --env-file .env.app -f compose.app.yml -f compose.slack-alerts.yml \
  up -d --no-build --pull never --wait --wait-timeout 120 app
```

적용 전에는 미완료 대표·분석 작업·기존 알림을 식별하고 전송할 범위를 확인합니다. 22 단계에서 만든 합성 이벤트 4개 중 대표 2개·대기 분석 작업 2개를 재대조하고 이번 연결 검증으로 처리했습니다. 검증용 대기열을 지우거나 이미 발송된 알림을 다시 만들지 않았습니다. 추가 알림은 새 합성 대표 1개로 제한했고 같은 지문의 새 발생에는 추가 전송이 없었습니다. 이후 활성화/복구에서도 기존 백로그와 허용 전송 범위를 먼저 확인합니다.

복구는 이지스 앱의 직전 검증 이미지와 기본 Compose로 기능을 끄는 방식입니다. 사다리 앱·MySQL·Redis를 재시작하지 않습니다. 완료한 폴백·분석/알림/감사 행을 지우거나 상태를 되돌리지 않으며, `SENT`를 `PENDING`으로 바꾸지 않습니다. `UNKNOWN`은 채널과 인증된 조회로 먼저 확인하고 자동 재전송하지 않습니다. 새 이미지 기동 실패와 DB DDL 복구는 별개이며 이번 작업에는 스키마 변경이 없습니다.

현재 배포는 수동입니다. 후속 CI 또는 기본 Compose만 적용하는 작업이 override를 빼면 알림이 꺼질 수 있습니다. 사다리 수집의 별도 CI 미통합 한계도 [22 기록](22-sadari-live-intake.md)을 유지합니다. 배포 자동화 통합을 완료한 것으로 보고하지 않습니다.

## 검증과 실행 기록

운영 JAR SHA-256은 `7b27c34a35dc07546ff0311c941fc3a9f7594614bcc605477889f9470a8cfd10`, ARM64 image ID는 `sha256:5ee5c34e9730d7038277c5e410bb476d87ed2dcfba51c33b951220db75f96f15`입니다. 런타임/테스트/config 108파일은 `runtime-manifest.json` SHA-256 `bbb83b68a9ae2614f8c0fc7d257f5e16d10668c9112a3c92fb695b21227e314a`로 고정했습니다. 실제 이지스 앱 컨테이너는 `988c1fb84611fbd1ce174d738745cccd366a0822e0c2e92901b15cb682ac7a46`이며 실행/전달 증거는 아래에서 구분합니다.

| 구분 | 현재 기록 |
| --- | --- |
| 최종 단위·빌드 | Java 21·기존 Wrapper의 `:apps:server:test :apps:server:build --rerun-tasks --no-daemon --console=plain`, exit 0. 기본 144개/20 suite·실패/오류/건너뜀 0. 기본 off·환경 바인딩·실제 Spring OR·모드 충돌·예약/네트워크 0·복구 사유 우선·표시/고정 본문·알려진 키 충돌 거절 확인. `implementation-unit-build.json` |
| 최초 후보 전체 MySQL | 진행 담당이 격리 TLS/V6 환경에서 전체 90개를 실행해 실패/오류/건너뜀 0·exit 0. 알려진 키 충돌 가드를 보완하기 전 후보 결과이며 최종 90개 재실행으로 표시하지 않음. 최종 변경은 설정 검증에 한정하며 worker/저장/Slack 동작은 이 실행 후 변경하지 않음 |
| 최종 관련 MySQL·독립 검증 | 독립 검증자가 새 격리 TLS/V1~V6 스키마에서 기본 전체 144개/20 suite·build와 새 폴백 관련 MySQL 5개/1 suite를 직접 실행해 모두 exit 0·실패/오류/건너뜀 0. 대표/중복·재전송, 원자 폴백, 시도/월·일 예산 0, 출처 해제·만료·불명확 복구·롤백 확인. 같은 최종 JAR에서 모델·대상의 알려진 키 충돌 2개 거절과 키/대상 없는 폴백 수락도 재현. `build/verification/slack-live-review/tests-result.json` |
| 최종 이미지·재시작 독립 QA | 같은 최종 이미지/JAR를 세 번째 새 격리 TLS/V6 스키마에 연결하고 무료 폴백만 켠 상태에서 HTTP 접수 202·replay 200·본문 충돌 409·새 중복 200·원자 폴백/안전 조회·시도/비용 0·600초 고정·같은 이미지 재시작/재처리 0·비밀 비노출의 16개 직접 검사 통과, exit 0. Slack 전송은 이 QA에서 off이며 실제 채널 전달 결과로 세지 않음. `build/verification/slack-live-review/runtime-checks.json` |
| 운영 활성화 전 독립 gate | 최종 런타임/테스트/config 해시·이미지/JAR·override와 기존 운영 무변경·허용 백로그 대표 2개를 재대조해 운영 활성화 전 범위 APPROVE. 실제 Slack 수신은 아래 운영 기록에서 별도 확정. `build/verification/slack-live-review/pre-deploy-checks.json` |
| 실제 배포·기존 대기 처리 | 최종 이미지로 이지스 앱만 적용. 실제 AI=false·fallback-only=true·notification=true·approval/decision=false. 허용한 기존 합성 대표 1/3만 폴백 버전 1·AI_DISABLED·알림 SENT/시도 1로 확정, 작업 완료/시도 0·월/일 비용 0·액션 0을 포함한 7개 검사 통과. `backlog-checks.json` |
| 기존 대기 Slack 수신 | 연결된 Slack 도구로 사용자가 지정한 사다리 채널의 이벤트 1/3 메시지 2개를 직접 확인. KST 2026-12-08 03:17:52/03:17:58, Webhook URL 비노출. `slack-backlog-receipt.json`. 앞선 HTTP 접수 확인과 실제 채널 수신을 구분 |
| 신규 오류 종단·중복 | 실제 실행 중인 사다리의 동일 수집기로 새 합성 대표를 보내 202·이벤트 5의 AI_DISABLED 폴백/SENT·전송 시도 1을 확인. 다른 발생 ID의 같은 오류는 200·이벤트 6 DUPLICATED·그룹 횟수 2이며 추가 알림 없음. 5개 검사 통과, 호스트/사다리의 전용 임시 helper 제거. `live-canary-checks.json` |
| 운영 이지스만 재시작 | 같은 컨테이너/이미지·새 StartedAt, 13개 데이터/DDL 항목과 다른 서비스 5개 보존, 완료 알림 재발송 없음의 5개 검사 통과. 재시작 뒤 Slack 도구의 채널 읽기와 검색으로 이벤트 1/3/5의 총 3개 메시지만 재확인. 새 메시지 KST 2026-12-08 03:21:38. `restart-checks.json`·`slack-final-receipt.json` |
| 최종 DB·정리 | 이벤트 6개(폴백 3·중복 3), 상태 이력 12개, 그룹 3개/각 횟수 2, AI_DISABLED 결과 3개·완료 작업 3개/시도 0, 알림 SENT 3개/각 시도 1. 시도·월/일 비용·액션·결정 행은 0, 전역 예산/Slack gate 각 1·Flyway 6, 운영 출처/키 버전 유지. 격리 QA 서버/네트워크/디렉터리·로컬 터널/일회용 가짜 자격 증명 제거의 4개 검사 통과. 운영 및 직전 복구 자원은 유지. `cleanup-checks.json` |

자체 실행·명령·종료 코드·파일/JAR/이미지 해시는 Git 제외 `build/verification/slack-live/`에 기록합니다. 운영 비밀이나 Slack URL은 증거에 복사하지 않습니다. 실제 전송을 수행하지 않은 단계의 테스트 통과를 채널 도착이나 운영 활성화로 표시하지 않습니다.

첫 단위 실행은 새 설정 테스트의 mock bean을 활성 프로필 적용 전에 등록해 fixture 2개가 실패했습니다. 테스트용 `@Configuration/@Bean`으로 등록 순서만 바로잡고 같은 기대값으로 기본 전체를 다시 통과했습니다. 이후 독립 검토에서 새 폴백 모드의 알려진 키 충돌 검증 누락을 재현해 활성 모드의 검증을 보완하고 기본 전체 144개/빌드를 재실행했습니다. 이전 143개/전체 MySQL 90개와 최종 가드 보완 후보의 증거를 분리하며 미보완 후보를 운영에 배포하지 않습니다.

신규 합성 전송 뒤 첫 읽기 검증의 SQL 컬럼 표기를 실제 V2의 `TRIAGE_EVENT_SN`으로 바로잡았습니다. 기존 발생 ID와 저장한 실행 로그로 검증을 이어갔으며 합성 오류나 Slack을 다시 보내지 않았습니다. 검증 명령 보정과 애플리케이션 결함을 구분합니다.

유료 AI 호출·승인/외부 실행·공개 ingress·CI/CD 통합·장기 가용성·전체 재해복구는 이번 범위가 아닙니다.
