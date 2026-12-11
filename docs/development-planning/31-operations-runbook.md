# 운영 점검·장애 대응과 서버 복구 준비

2026년 12월 11일 기준 운영자의 진입점입니다. 현재 운영은 **V8·issues**이며 AI·Slack·승인 대기 구성·승인 결정·승인 후 실행이 활성화되어 있고 무료 폴백 전용 모드는 비활성입니다. 제품 기본 off와 구분합니다. 실제 이미지/JAR·권한·백업/복원·관찰 증거는 [30 운영 기록](30-retention-cleanup.md), 상태/API 계약은 [SPEC](../../SPEC.md), 안전 기준은 [POLICY](../../POLICY.md)를 따릅니다.

확인 대상은 Mac mini `~/aegis-triage`의 `aegis-triage-app` 프로젝트/app 서비스와 전용 `aegis-triage-mysql-prod`입니다. 업무 포트는 `127.0.0.1:18080`, 비공개 Tailnet 수집 경로는 [22 기록](22-sadari-live-intake.md)을 따릅니다. 다른 프로젝트의 서비스·DB를 복구 대상으로 삼지 않습니다.

핵심 기능·허용 연동·정기 백업/PC 수신·두 격리 복원까지 1차 MVP를 검증했습니다. 실제 만료 내용 삭제·지속 부하·공개 배포/CD·전체 서버 재해복구는 미검증이며 **RPO/RTO 목표를 확정하거나 준수 여부를 검증하지 않았습니다.** age 개인키는 Windows PC 한 곳에만 있고 추가 보관 위치는 선택 대기입니다.

다음은 12월 10일 별도 검증 담당의 읽기 전용 관찰 시점 결과이며 실시간 상태판이 아닙니다. 이후 한국어 앱 배포와 새 합성 사례는 [7절](#7-한국어-생성과-실제-slack--2026년-12월-11일)을 따릅니다.

| 관찰 시각(KST) | 확인 결과 |
| --- | --- |
| 18:49 | 앱 healthy·다른 7서비스 보존. 정리 runs=17·최근 종료 0/SUCCESS·후보 0건, 백업 runs=18·최근 종료 0/NOT_DUE. 실제 백업 성공 17:31:14·PC 실제 수신 18:13:52·완성 쌍 4개 유지 |
| 18:50:34 | 자동 대기/진행/UNKNOWN/게이트 등 12개 점검 수 모두 0, 사람을 기다리는 `PENDING_APPROVAL` 1건. 기존 AI 확인 시도 2건·Slack SENT 6건·GitHub SUCCEEDED 1건 유지. 앱 DB의 월 지출 `$0.00043650`·예약액 0이며 제공자 계정 Billing 총액은 조회하지 않음 |

증거는 Git 제외 `build/verification/operations-handover-review/observation.json`과 `pipeline-counts.json`입니다. 새 웹훅/외부 호출·추가 복원·개인키 원문/비밀 해시 조회 없이 관찰한 결과이며, 실제 두 격리 복원의 증거는 30 기록에 따로 연결되어 있습니다.

## 1. 먼저 읽기 전용으로 확인

오류가 나면 확인 시각(UTC)·대상 이벤트/작업 ID·현재 상태/버전·비밀 없는 오류 코드를 먼저 기록합니다. 아래 정상 기준과 최근 실행 증거를 대조하며 점검을 위해 새 장애·유료 호출·Slack 전송·승인 요청을 만들지 않습니다. 전체 환경/컨테이너 설정·원문 로그·키 값은 출력하지 않습니다.

| 확인 대상 | 정상 판정과 확인할 값 | 이상 시 첫 행동·상세 절차 |
| --- | --- | --- |
| 앱·DB·접근 | 검증 이미지·healthy, 내부 readiness/liveness 200. 무인증 업무 조회 401·운영자 범위 조회 200·업무 포트 관리 경로 404. prod TLS 신원 검증 유지 | 이미지/설정·DB 연결·인증 경계를 구분해 재조회. [19 health](19-app-deployment.md), [20 DB](20-production-database.md), [21 앱](21-app-deployment.md) |
| 수집 | 등록 출처/환경·키 버전·허용 라우트·Tailnet 경로가 일치. 같은 전송의 replay와 새 발생의 지문 중복을 구분 | 기존 사건과 송신기 범위부터 확인. 네트워크 문제를 키 재발급으로 해결하지 않음. [22 수집](22-sadari-live-intake.md), [24 배포 인계](24-deployment-sync.md) |
| 자동 작업·승인 대기 | 분석/알림/실행의 대기·진행·lease·결과를 각각 확인. `PENDING_APPROVAL`은 사람을 기다리는 정상 상태이며 자동 작업의 정체와 다름 | 예상 처리 기한과 현재 버전/선점·게이트를 재조회. 완료 행·대기 상태를 직접 고치지 않음. [3c](14-task-3c-analysis.md), [4b](16-task-4b-slack.md), [실행](26-task-5bc-execution.md) |
| Mac 백업 | 예약의 최근 실행/종료와 `backup-status.json`의 result·checked_at·last_success, 완성된 암호문/manifest를 함께 확인. 23시간 전 NOT_DUE는 정상일 수 있음 | 오래된 SUCCESS를 현재 성공으로 보지 않고 시계·잠금·권한·공간 확인. [28 백업](28-automatic-backups.md) |
| PC 수신 | `pull-status.json`의 실제 last_success·latest_backup_utc와 Mac/PC 완성 쌍의 크기/해시·개인 ACL 확인. CURRENT/copied=0은 실제 수신 시각을 갱신하지 않음 | PC 로그인/가동·연결·정확한 수신 예약 상태 확인. Mac 성공만으로 호스트 밖 복구 지점을 갱신하지 않음. [28 수신](28-automatic-backups.md) |
| 보관 정리 | 예약의 최근 종료·상태와 checked_targets를 확인. 후보 0건도 유효한 실행 결과 | `RECHECK_REQUIRED`면 해당 정리를 보류하고 대상 커밋/guard/원장부터 대조. 상태 삭제로 우회하지 않음. [30 정리](30-retention-cleanup.md) |

정리의 **48시간** 조건은 Mac 백업 신선도에 대한 실행 허용 조건이며 PC의 연속 수신이나 RPO 보장이 아닙니다. 암호문/복호화 SQL 각 **256 MiB**, 암호문 루트 **1 GiB** 한도에 걸리면 중단하고 별도 보관/정확한 수동 처리 범위를 정합니다. 기존 수동/자동 백업을 자동 삭제하거나 업무 30일 정책으로 지우지 않습니다.

## 2. 증상별로 멈추고 재조회

| 증상 | 안전한 첫 대응 | 원문 |
| --- | --- | --- |
| 접수 401, 조회/결정 401·403 | 키 원문 대신 출처 활성/범위·설정 존재/권한·운영자 역할을 확인. 인증을 끄거나 다른 서비스 자격으로 우회하지 않음 | [22](22-sadari-live-intake.md), [5a](17-task-5a-decisions.md) |
| AI 예산 소진·429·타임아웃·출력 검증 실패 | 저장한 폴백 사유와 일/월 예약·정산 상태 확인. 비용 상한을 올리거나 완료한 폴백을 재분석하지 않음. 앱 DB 비용은 제공자 전체 Billing과 별개 | [25 운영 AI](25-operational-ai.md), [3c](14-task-3c-analysis.md) |
| Slack 실패·UNKNOWN·메시지 미확인 | 이벤트/분석 저장과 알림 상태를 분리해 조회. 전송 표식·실제 채널 결과를 확인하고 같은 본문을 수동 재발송하지 않음. 허용된 자동 429 재시도와 운영자 재전송을 혼동하지 않음 | [4b](16-task-4b-slack.md), [POLICY](../../POLICY.md#slack-실패-격리) |
| 승인/반려 409·실행 FAILED/UNKNOWN | 최신 이벤트/분석/액션 버전·고정 대상/본문·기존 결정 영수증·외부 결과를 재조회. 승인 상태를 되돌리거나 실행 허가를 초기화하지 않음 | [5a](17-task-5a-decisions.md), [26 실행](26-task-5bc-execution.md), [27 운영](27-operational-github.md) |
| 정리/백업 잠금·시간 초과·불명확 중단 | 소유 프로세스·잠금·자기 임시 자원과 실제 결과부터 확인. 남은 잠금을 자동 탈취하거나 전역 prune하지 않음 | [24 잠금/복구](24-deployment-sync.md), [28](28-automatic-backups.md), [30](30-retention-cleanup.md) |
| DB/TLS·앱 시작 실패 | 정확한 DB·SAN/신뢰 파일·이미지/프로필·필수 설정을 확인. TLS를 낮추거나 DB 초기화/기존 서비스 재시작으로 통과시키지 않음 | [20](20-production-database.md), [21](21-app-deployment.md) |

**UNKNOWN은 미처리라는 뜻이 아닙니다.** 실제 외부 결과와 원장을 확인하기 전에는 새 AI 호출·Slack 재발송·GitHub 재실행·예약 환급·허가 카운터 초기화를 하지 않습니다. 자동 재처리나 결과 확정 수단이 없는 경로는 보류하고 별도 복구 변경으로 검토합니다.

새 제안은 조회한 **공개 저장소·고정 제목/본문 전체·이벤트/분석 버전·액션 ID/해시**를 사람이 확인하고 명시적으로 승인한 뒤에만 승인 API를 호출합니다. Slack 열람/링크 클릭·이전 합성 이슈의 승인은 후속 제안의 승인이 아닙니다. `ACTION_REVIEW_ONLY`는 조회/반려 대상으로 두고 승인 우회나 원본 제안 수정을 하지 않습니다. 승인과 실행 완료도 별도로 확인합니다. 정확한 요청 계약은 [SPEC](../../SPEC.md#64-승인과-반려)과 [27 승인 절차](27-operational-github.md)를 따릅니다.

## 3. 앱만 복구할 때

앱 교체가 필요하면 먼저 현재 작업/UNKNOWN·이미지/모드·보호 설정·다른 서비스를 기록하고 [24 배포 계약](24-deployment-sync.md)과 [27 명시 모드](27-operational-github.md)를 따릅니다. 현재 issues의 재배포는 해당 모드를 명시하는 기존 `deploy-slack.sh` 진입점을 사용합니다. 기본 Compose만으로 덮어쓰지 않습니다.

- 복구 후보는 실제 검증한 **불변 이미지/JAR**이며 V8 guard-aware JAR floor를 통과해야 합니다. floor를 지우거나 V7 앱으로 단순 복귀하지 않습니다.
- 현재 앱 이미지와 정리 설정의 이미지/앱·관리·JDBC JAR 핀을 함께 대조하고 정리·백업 예약 및 `.app-deploy.lock`의 경합을 피합니다. 정확한 갱신/원본 보존은 [30 교정 배포 기록](30-retention-cleanup.md)을 따릅니다.
- 진입점의 복구 실패·호스트 단절은 실제 앱/설정부터 재조회합니다. 앱 이미지 복구는 DB DDL·비용·알림·GitHub 이슈를 취소하지 않습니다. `down -v`·DB 초기화·전역 prune·완료 기록 삭제는 복구 절차가 아닙니다.

Git 제외 `build/verification/`의 과거 helper·닫힌 단계·완료 marker는 실행 증거입니다. 이를 다시 실행해 복구하지 않고 현재 대상/원본/잠금 상태에 맞는 검토된 변경으로 진행합니다.

## 4. 서버 상실에 대비해 확보할 것 — 전체 복구 미검증

| 복구 자원 | 현재 확인 범위·남은 준비 |
| --- | --- |
| 암호문·manifest·V8 canonical | PC 수신한 새 정기 파일의 두 격리 복원을 검증. 기존 파일도 보존. 사용할 복구 지점·파일 무결성·canonical 버전은 사고 시 다시 확인. [28](28-automatic-backups.md), [30](30-retention-cleanup.md) |
| age 개인키 | Windows 단일 PC, 추가 보관 위치 미정·추가본 검증 미실행. 새 키는 과거 암호문 복구를 대신하지 못함. [추가 보관 준비](28-automatic-backups.md#개인키-추가-보관과-유실-복구-준비--미실행) |
| 실행 이미지·Compose·진입점·floor·정리 핀 | 검증된 현재/호환 복구본과 일치 여부 필요. 새 호스트에서의 회수·재구축은 미검증. [19](19-app-deployment.md), [24](24-deployment-sync.md), [30](30-retention-cleanup.md) |
| DB 계정/권한·비밀 | SQL 백업에 계정 비밀·권한 복구가 포함되지 않음. runtime/migrator/backup/cleanup 분리와 최소 권한을 별도로 준비. [20](20-production-database.md), [30](30-retention-cleanup.md) |
| TLS CA·서버 개인키·SAN·신뢰 저장소 | SQL 백업 밖 자원. 비공개 회수 또는 별도 재발급과 새 호스트 신원 검증 필요. [20](20-production-database.md) |
| 수집/조회/HMAC·AI/Slack/GitHub 비밀 | SQL만으로 원문 비밀을 되살릴 수 없음. 출처/키 버전·보관 HMAC·고정 저장소/권한과 개별 자격의 회수/재발급 계획 필요. [22](22-sadari-live-intake.md), [25](25-operational-ai.md), [27](27-operational-github.md) |
| 호스트 접근·SSH/Tailnet·Docker·예약 | 호스트 접근과 키/권한·전용 자원·각 예약을 별도로 재구성해야 함. 다른 프로젝트 자원 재사용이나 기존 설정 초기화로 대체하지 않음. [20](20-production-database.md), [22](22-sadari-live-intake.md), [28](28-automatic-backups.md) |

서버 복구 시의 다음 순서는 **미실행 준비안**입니다. 현재 복원 CLI는 임시 tmpfs 컨테이너의 검증용이며 운영 DB 복원 도구가 아닙니다.

1. 사고 범위와 살아 있는 자원·실제 PC 수신 복구 지점을 확인하고 원본을 보존합니다. 호스트/개인키/계정/비밀 등 누락 자원이 있으면 복구 가능 여부부터 확정합니다.
2. 수집 경로를 닫고 AI·fallback-only·Slack·승인 대기 구성·승인 결정·외부 실행 **여섯 플래그를 모두 off**로 둔 격리 준비 환경을 검토합니다. 기본 Compose의 5개 enabled=false만 믿지 않고 fallback-only의 유효값까지 별도 확인해야 합니다. 이는 향후 검증할 구성 조건이며 기존 배포 진입점에 `off` 모드가 있다는 뜻이 아닙니다. 현재 운영 플래그를 바꾸거나 새 호스트를 곧바로 issues로 기동하지 않습니다.
3. 선택한 호스트 밖 파일을 기존 절차로 인증 복호화·격리 검증한 뒤, 빈 전용 운영 DB/TLS/계정·권한과 정확한 복원 대상/방법을 별도 검토·승인합니다. 기존 운영 DB를 덮어쓰는 명령을 이 준비안에서 실행하지 않습니다.
4. 승인된 DB 복구와 스키마/권한 확인 뒤에도 수집·후속 기능은 off로 유지하고 앱 health·인증된 읽기만 확인합니다.
5. **백업 뒤 이미 발생한 외부 효과와 복구 DB의 차이**를 대조합니다. 손실된 guard·승인/결정·비용 예약/정산·실행 허가·알림/이슈 결과와 진행/UNKNOWN을 확인합니다. 과거 DB로 되감은 뒤 자동 재개하면 중복 과금·재발송·이슈 중복이 생길 수 있으며 격리 복원 성공만으로 이를 방지했다고 보지 않습니다.
6. 사람이 재개 범위와 미확정 건의 보류를 확정한 뒤 수집·명시 모드/각 후속 기능의 재활성화를 별도 검토합니다. 실제 복구 지점·손실 구간과 서비스 재개 소요 시간을 기록하고 별도 확정할 RPO/RTO 목표와 대조합니다.

현재는 위 자원 전체의 회수·새 서버 구축·운영 복원·외부 효과 대조·재활성화를 연습하지 않았습니다. 개인키 추가 보관 선택 대기와 전체 DR 미검증 한계를 유지합니다.

## 5. 분석·알림 품질 기준선과 다음 평가

2026년 12월 10일 19:24 KST 기원 대조에서 현재 접수 12건은 [22 최초 수집](22-sadari-live-intake.md)의 1~4번, [23 폴백](23-operational-slack.md)의 5~6번, [24 CI 수집기](24-deployment-sync.md)의 7~8번, [25 AI](25-operational-ai.md)의 9~10번, [27 GitHub](27-operational-github.md)의 11~12번 합성 검증 순서와 일치했습니다. ID뿐 아니라 공개한 발생 순서·누적 수·상태·등록 UTC 구간을 대조했습니다. 이 접수 범위에서 기원을 확인한 합성 사례(known-synthetic) 12건, 미확인(origin-unverified) 0건, 확인된 자연 장애(verified-natural) 및 사람의 사후 정답을 갖춘 자연 장애 평가 사례는 0건입니다. 새 ID나 SADARI/prod 출처만으로 다음 사례를 자연 장애로 분류하지 않습니다.

기존 결과는 AI 2건·명시적 `AI_DISABLED` 폴백 4건·중복 6건, Slack SENT 6건입니다. 무료 모드의 정상 폴백을 모델 실패로 세거나 합성 검증을 자연 장애의 성능 표본으로 합산하지 않습니다. **자연 장애의 원인 정확도·precision·confidence 교정은 N/A(미평가)**이며 0점이나 100%로 환산하지 않습니다. 근거는 Git 제외 `build/verification/quality-observation-review/initial-counts.json`과 `origin-review.json`입니다. 이번 대조에서 원시 payload·PII·키 원문을 새로 읽거나 외부 호출/운영 쓰기를 하지 않았습니다.

독립 검증 담당은 기준 커밋 `91e20d1`의 관련 9개 클래스 **100개 테스트**를 `:apps:server:test --offline --rerun-tasks`의 클래스 필터로 재실행해 실패/오류/건너뜀 0·종료 0을 확인했습니다(19:26 KST). 깊은 근거 보존·지문/참조 범위·마스킹/권한·보정/폴백·저장 재시도 무재생성·Slack 안전 렌더/고정 재시도 등 기존 계약의 회귀 확인입니다. 실행 명령·새 JUnit 결과와 소스/기존 JAR 보존 근거는 같은 디렉터리의 `selected-regression.json`을 따릅니다. 이번에는 제품/테스트·모델/프롬프트/설정을 바꾸지 않았고 전체 build·MySQL 통합·원격 CI·실모델 품질 평가는 실행하지 않았습니다.

출력의 실제 전달 근거 참조·스키마·마스킹·권한 계약 통과는 **원인 가설의 사실성이나 심각도 적정성의 증명과 다릅니다.** confidence는 검증된 확률이나 승인 권한이 아닙니다. Slack SENT는 제공자의 성공 응답이며 사용자의 열람·가독성·진단 정답을 보장하지 않습니다. 알림의 상태/횟수는 전송 준비 시점에 고정되므로 현재 API 값과 다를 수 있고, 품질 개선을 이유로 과거 고정 본문이나 제안을 다시 쓰거나 재발송하지 않습니다.

다음 자연 사례는 기존 마스킹 자료와 사건 조사 결과를 사람이 대조해 아래 항목만 기록합니다. 확인하지 못한 항목은 N/A와 이유를 남기고 임의 점수·정답을 만들지 않습니다. 평가 때문에 유료 재분석·새 알림·승인/실행을 만들지 않습니다.

| 평가 항목 | 남길 근거·판정 |
| --- | --- |
| 기간·기원 | 평가 시각/대상 기간·사건 식별자·송신기/실제 사고의 확인 근거. 합성/미확인/자연을 분리 |
| 생성 당시 버전 | 코드 SHA·제공자/반환 모델·prompt/schema/evaluation 버전과 호출 설정. 없으면 미확인으로 두고 현재 코드/설정을 과거 생성에 소급하지 않음. 기존 `triage-v1`/schema `1`/`contract-v1` 표식 자체가 진단 벤치마크 완료를 뜻하지 않음 |
| 원인·심각도·근거 | 사람의 사후 원인/영향 판단과 근거 출처, 실제 전달 자료와 가설의 일치·불확실성 표현·심각도 적정성을 각각 확인. 정답이 없으면 정확도 판단 보류 |
| 알림·민감정보 | 사람이 이해한 요약/다음 행동·조회 식별자·폴백/승인 구분과 PII/비밀·멘션/링크 노출 여부. 안전 계약과 실제 가독성 판단을 구분 |
| 중복·폴백·비용 | 발생/지문/분석/알림의 관계·폴백 사유·중복 유료 호출/발송 여부·앱 DB 예약/정산을 확인. 앱 비용과 계정 Billing을 혼동하지 않음 |
| 최종 판단 | 확인 범위·문제·N/A 이유·사람의 검토 결과. 개선에 쓴 사례와 최종 확인 사례를 구분하고 변경이 필요할 때만 해당 경계의 회귀를 검토 |

## 6. 통제 예외의 실제 AI·슬랙 검증

2026년 12월 10일 KST, 사전 정답을 정한 합성 예외 1사례를 대표·새 발생 ID 중복 각 1회로 검증했습니다. 별도 Java 17 JVM에서 실제 배포 WAR의 `CommonExceptionHandler` → `RequestLogFilter` → `AegisCollector`를 거쳤습니다. 실제 정수 0 나눗셈의 `ArithmeticException`을 `IllegalStateException`으로 감쌌으며 스택/원인 체인을 변경하지 않았습니다. 요청·응답은 Servlet proxy이므로 **실제 HTTP/Servlet 컨테이너·사용자 요청·업무 DB 장애를 검증한 것은 아닙니다.** 공개 endpoint나 운영 라우트를 추가하지 않았습니다.

프로브의 전송 비활성 자체검사와 독립 Java 17 검증 후, 교정 앱 소스 `3cd88de`·V8/issues·배포 WAR·공개 설정 핀·자동 작업 0·비용 여유를 확인하고 실행했습니다. 새 자식 JVM에만 외부 JVM 옵션 3개를 비워 제한을 유지했으며 기존 운영 앱/환경은 바꾸지 않았습니다.

| 확인 항목 | 실제 결과 |
| --- | --- |
| 대표 접수 | 이벤트 `13`·`PENDING_APPROVAL` 버전 `2`, `UNHANDLED_EXCEPTION`. 상태 200인 합성 응답을 HTTP 5xx로 저장하지 않음 |
| 중복 접수 | 새 필터 UUID의 이벤트 `14`·`DUPLICATED` 버전 `1`, 그룹 `7`의 대표 `13` 유지·발생 횟수 `2`·그룹 버전 `4` |
| 고정 쿨다운 | 서버 UTC `2026-12-10 11:56:33.599917`부터 `12:06:33.599917`까지. 중복 수신 뒤 만료 시각 불변 |
| AI·비용 | OpenAI `gpt-6-luna`·실제 반환 모델 동일, `triage-v1`/schema `1`/`contract-v1`. 생성 1회·형식 보정 0회·CONFIRMED, 예약 `$0.00092160`·앱 원장 정산액 `$0.00021940`(설정 단가 계산, 제공자 Billing 미대조). 중복의 추가 분석/시도 0 |
| Slack | [이벤트 13의 실제 메시지](https://sadari-zhk1100.slack.com/archives/C0BKUEFJ2DD/p1796903801013149) 20:56:41 KST 도착·같은 메시지 1개. 중복의 별도 알림 0. 본문 횟수 1은 준비 시점 고정값이며 현재 그룹 횟수 2와 구분 |
| 후속 권한 | 이번 실험의 승인 API·GitHub 실행 0. 새 제안은 승인 대기로 유지하고 기존 결정/실행 각 1건은 그대로 확인 |

실제 LLM 전달 `CONTEXT_CN`의 원인 인덱스 `0·1`은 `IllegalStateException`/`ArithmeticException`, 프레임 인덱스 `0~2`는 실제 `divide`/`fail`/호출 프레임이었습니다. 모델은 나눗셈 중 산술 예외와 래핑을 **가설**로 설명하고, 통제 테스트인지 운영 결함인지 근거만으로 확정할 수 없다고 밝혔습니다. 분모 0·실제 사용자 피해·DB/네트워크 장애를 단정하지 않았습니다. 참조가 실제 전달 자료에 있고 해당 가설을 지지함을 확인했으며, 이는 자연 장애 전반의 진단 정확도 증명이 아닙니다. `LOW`/confidence `0.55`는 이 사례의 출력이고 교정된 확률이나 승인 권한이 아닙니다.

모델의 요약·원인·액션 문장은 영어였습니다. 현재 생성 언어 정책은 지정하지 않았으며 한국어 고정 안내와 구분합니다. 이번에는 모델·프롬프트·제품 코드·예산 설정을 변경하지 않았습니다. 자연 장애의 원인 정확도·precision·confidence 교정은 계속 **N/A**입니다.

대표 호출 뒤 검증 helper가 기존 `state.json`에 덮어쓸 수 없는 저장 함수를 사용해 로컬 기록에서 `FileExistsError`/exit 1이 발생했습니다. 이를 전송 실패로 보고 재호출하지 않고, 사전 생성한 attempted marker와 실제 필터 UUID를 읽기 전용으로 회수해 AI·Slack 완료를 확인했습니다. 원본 helper/state/marker를 보존한 채 별도 검토된 후속 경로로 중복 1회만 실행하고 새 영수증에 저장했습니다. **이 Git 제외 helper는 실행 증거이며 다시 실행할 운영 절차가 아닙니다.**

영수증은 Git 제외 `build/verification/controlled-fault/`의 `preparation-v3.json`, `recovered-first-observation.json`, `followup-inspect-1796904116657675100.json`, `slack-first-receipt.json`/`slack-final-receipt.json`입니다. 자기 합성 이벤트/작업의 정제된 결과·전달 근거만 조회했고 다른 이벤트 payload나 전체 설정을 가져오지 않았습니다. 독립 사후 검증은 기존 12건의 상태 건수·컬럼 메타데이터·공개 핀·기존 8컨테이너 보존과 예약 잔액 0을 확인했습니다. 소유 임시 파일 정리도 exit 0, 21:05:37 KST 독립 읽기 전용 점검에서 해당 호스트/컨테이너 경로·프로브 JVM 부재와 앱 healthy·여섯 플래그 보존을 확인했습니다. 근거는 `build/verification/controlled-fault-review/`의 `post-readonly-review.json`, `cleanup-readonly-review.json`, `quality-scope-review.json`입니다. 전체 업무 행/dump 체크섬 무변경이나 제공자 Billing 대조를 검증한 것으로 확대하지 않습니다.

## 7. 한국어 생성과 실제 Slack — 2026년 12월 11일

소스 `7f73658`의 [한국어 앱 배포](30-retention-cleanup.md#한국어-생성-앱-배포--2026년-12월-11일) 후 새 합성 대표 **1건만** 전송했습니다. 별도 Java 17 JVM에서 같은 배포 WAR의 처리기·필터·수집기를 거친 통제 예외이며, 실제 0 나눗셈의 `ArithmeticException`을 `IllegalStateException`으로 감쌌습니다. Servlet proxy를 사용한 합성 사례로 실제 사용자 요청·HTTP/Servlet 컨테이너 장애·자연 장애 평가가 아닙니다. 6절의 12월 10일 영어 결과·중복 검증은 당시 기록으로 보존합니다.

| 확인 항목 | 실제 결과 |
| --- | --- |
| 대표/그룹 | 이벤트 15·`PENDING_APPROVAL` 버전 2·분석 8 버전 1·고정 액션 4 버전 0. 그룹 8·대표 15·발생 횟수 1·그룹 버전 3 |
| 생성 버전·비용 | OpenAI `gpt-6-luna`·반환 모델 동일, `triage-v2-ko`/schema `1`/`contract-v1`. 생성 1회·형식 보정 0회·CONFIRMED, 입력 1,353/출력 287토큰. 예약 USD 0.00092160·앱 정산액 USD 0.00027880 |
| 한국어·식별자 | summary·rootCause·recommendations·액션 title/description 5필드를 직접 읽어 한국어 확인. `ControlledFaultProbe`·`ArithmeticException`·`IllegalStateException`·`divide`/`fail`, `CREATE_ISSUE`·논리 targetRef와 근거 인덱스 유지 |
| 실제 Slack | [이벤트 15 메시지](https://sadari-zhk1100.slack.com/archives/C0BKUEFJ2DD/p1796982979492819)를 연결 도구로 확인. 알림 8·SENT·시도 1, 관찰한 새 메시지 1개·발생 횟수 1. 한국어 요약/원인·불확실성·기술 식별자 표시 확인 |
| 후속 권한 | 이번 승인 API·GitHub 실행 0. 새 제안은 승인 대기이며 기존 결정 1개·외부 실행 1개 유지. Slack 열람은 승인이 아님 |

실제 전달 근거에는 예외 타입 2개와 `divide`/`fail`/호출 프레임 3개가 있고 원인 메시지는 둘 다 빈 문자열입니다. 모델의 0 나눗셈 가설은 주입한 정답과 부합하지만 **분모가 0이라는 값은 전달 근거에서 직접 확인되지 않습니다.** 참조 인덱스 0·1과 프레임 0~2의 유효성, 예외/래핑 관계와 호출 위치를 대조했고, 모델이 호출 맥락·영향 범위를 확정할 수 없다고 명시한 점을 확인했습니다. 근거 참조가 유효하다는 사실을 모든 서술의 사실성 증명으로 확대하지 않습니다. `MEDIUM`·confidence `0.76`은 모델 출력이며 자연 장애 정확도·precision·confidence 교정은 계속 N/A입니다.

최종 실행 담당 읽기 전용 확인에서 이벤트 15개·분석/알림 각 8개·결정/외부 실행 각 1개, 자동 작업/UNKNOWN/게이트 12항목 모두 0이었습니다. UTC 일 원장은 예약 횟수 1·확인 지출 USD 0.00027880, 월은 횟수 4·USD 0.00093470이며 잔여 예약은 모두 0입니다. 일/월 값을 합산하지 않으며 제공자 Billing은 대조하지 않았습니다. 이번에는 중복·재전송·앱 재시작 검증을 수행하지 않았습니다.

소유한 호스트/컨테이너의 임시 프로브 클래스는 제거했고 비공개 실행 영수증·로그·attempted marker는 보존했습니다. 정리 중 제공자 호출은 0이며 원격 증거는 다시 실행할 운영 절차가 아닙니다. 실행 증거는 Git 제외 `build/verification/korean-deployment/`의 `canary-send.json`, `canary-inspect-1796982985340938600.json`, `canary-cleanup.json`, `canary-final-readonly.json`, 채널 직접 관찰은 `build/verification/korean-root/slack-observation.json`입니다.

최종 독립 판정은 `APPROVE_SINGLE_KOREAN_CONTROLLED_CANARY_RESULT`입니다. 별도 읽기 전용 SSH(exit 0)와 Slack 직접 조회로 자기 사건·한국어 5필드·전달 참조·비용/버전·동일 메시지 1개를 확인했습니다. 정리의 임시 클래스 부재는 실행 담당의 최종 영수증을 검토한 근거이며 별도 직접 재조회와 구분합니다. 단일 합성 사례에 한정한 판정은 `build/verification/korean-review/FINAL_KOREAN_CANARY_REVIEW.json`에 보관합니다.
