# Task 4b Slack 알림 전달

Task 3c/4a가 커밋한 알림 의도만 Slack Incoming Webhook으로 전달합니다. 이벤트·분석·고정 액션·승인 상태는
바꾸지 않으며 AI 호출·사람의 승인 API·외부 이슈 생성·사다리 운영 수집·배포를 포함하지 않습니다.
현재 구현의 자체/독립 검증 결과는 마지막 절에서 구분합니다.

## 발송과 복구

- `APPROVAL_REQUEST/PENDING`, `FALLBACK/PENDING`을 ID 키셋으로 최대 10개 조회합니다. 전역 gate →
  출처 → 지문 그룹 → 이벤트 → 알림 순서로 잠그고 활성 출처·대표·유효 보관 기한·분석/액션 연결을 확인합니다.
  해제/만료 후보는 각각 `FAILED/SOURCE_DISABLED`, `FAILED/EVENT_EXPIRED`로 제외해 뒤 후보가 진행하게 합니다.
- 짧은 트랜잭션에서 `RUNNING`, 실행 UUID·lease·버전을 커밋합니다. 첫 전송 전 정제 메시지 문자열과
  SHA-256을 고정 저장하며 재시도/재시작 때 횟수·현재 대상 설정이 바뀌어도 같은 본문을 사용합니다.
  고정본 해시 불일치나 재마스킹으로 내용이 바뀌는 경우 발송하지 않습니다.
- 발송 허가는 별도 트랜잭션에서 실행 UUID/버전/lease·출처·보관 기한을 재확인하고 횟수와
  `SEND_STARTED_DT`를 기록합니다. 외부 HTTP는 트랜잭션과 DB 연결 밖에서 수행합니다.
  허가 커밋 뒤 출처 해제와 실제 전송 사이의 경쟁까지 원격 취소한다고 보장하지 않습니다.
- 후보 처리 시작에 고정한 wall-clock 기한과 단조 경과 시간 중 더 짧은 잔여 예산을 사용합니다.
  DB/렌더/스레드 지연 뒤 새로운 HTTP 기한을 발급하지 않습니다.
- 고정 gate 1행으로 전체 실행기의 동시 발송을 1개로 제한합니다. 결과 정산 이후 최소 1초를 기다리고,
  429의 유효 `Retry-After`는 다른 알림에도 적용합니다. 마지막 3회째 429가 `FAILED`가 되더라도 하한은 유지합니다.

| 결과 | 알림 상태·후속 동작 |
| --- | --- |
| HTTP 200, 엄격 UTF-8 본문을 trim한 결과 `ok` | `SENT`, 확인 시각 저장 |
| HTTP 429, 단일 정수 Retry-After 1~300초, 남은 시도 있음 | `PENDING`, 해당 시각 이후 재선점. 전체 POST 허가 최대 3회 |
| 429 헤더 누락/범위 밖/중복 또는 총 3회 소진, 기타 4xx | `FAILED`, 자동 재시도 없음 |
| 3xx, 5xx, 타임아웃·연결 종료·불명확/잘못된 응답 | `UNKNOWN`, 자동 재발송 없음. 리다이렉트 추적 없음 |
| RUNNING lease 만료/프로세스 소멸 | `UNKNOWN/LEASE_EXPIRED`, 새 POST 허가 없음 |

`UNKNOWN`은 Slack 미도착이 확정됐다는 뜻이 아닙니다. Incoming Webhook은 조회용 메시지 ID를 반환하지
않으므로 운영자가 채널과 인증된 이벤트 조회로 확인해야 합니다. 자동 결과 조회나 수동 재전송 API는 만들지 않습니다.
늦은 응답은 실행 UUID/버전/lease fencing으로 거절합니다. 성공 뒤 저장 실패는 동일 결과 저장만 최대 2회,
50ms 간격으로 재개하고 인터럽트 시 중단합니다. 계속 실패하면 커밋된 선점/허가를 보존하며 lease 만료로 복구합니다.

## 안전한 표시와 HTTP 경계

정상 알림은 정제 요약·심각도/신뢰도(모델 추정 표시)·짧은 원인 가설·서비스/환경·발생 시각·총 횟수·
이벤트/분석/액션 식별자와 버전·현재 대상 차단 표시·인증이 필요한 GET 경로를 포함합니다.
원래 저장 분석/고정 액션을 재검증하며 과거 제안을 현재 설정에 맞춰 덮어쓰지 않습니다.
폴백은 정적인 수동 점검 안내와 원인 코드만 사용하고 추정 심각도/신뢰도·승인 액션을 만들지 않습니다.

Block Kit `plain_text` 한 구역(최대 2900 코드포인트), 전체 UTF-8 JSON 16KiB를 상한으로 둡니다.
발송 전 알려진 AI 키/자기 Webhook URL과 일반 비밀·PII를 재마스킹하고 Unicode를 깨뜨리지 않게 자릅니다.
일반 Slack Webhook URL 패턴도 공통 마스커가 저장 전에 가립니다. 멘션 기호와 임의 외부 주소를 무력화하고
상위 text는 고정 안내/이벤트 ID만 사용하며 unfurl을 끕니다. 스택·직전 로그·프롬프트·전체 액션 인자·버튼은 보내지 않습니다.
운영 조회 주소가 아직 없으므로 상대 `GET /api/v1/triage/events/{id}`를 plain text로 안내하며 웹 UI를 암시하지 않습니다.

Java 21 HttpClient만 사용합니다. 운영 목적지는 HTTPS `hooks.slack.com/services/{3개 안전 경로}`로 고정 검증하며
쿼리·userinfo·fragment·임의 포트/주소·리다이렉트는 허용하지 않습니다. 테스트 생성자만 loopback HTTP를 받습니다.
응답은 EOF까지 최대 16KiB, 전체 기한을 제한하고 초과/인터럽트 때 원 요청 future와 subscription을 취소합니다.
POST body의 재구독을 차단하며 숨은 재전송을 새 발송 권한으로 인정하지 않습니다.
URL·헤더·응답 원문·원시 예외를 저장/출력하지 않습니다. JDK HTTP 상세 로그를 별도로 켠 환경의 비밀 보호까지 보장하지 않으므로
`jdk.httpclient.HttpClient.log` 같은 상세 추적은 운영에서 활성화하지 않습니다.

## 설정·조회·연결 검사

| 환경 변수 | 기본값·의미 |
| --- | --- |
| `AEGIS_NOTIFICATION_ENABLED` | `false`. `db`에서만 워커 활성화. AI/승인 대기 워커와 독립 |
| `AEGIS_SLACK_WEBHOOK_URL` | 기본 없음. 활성화 시 필수, 환경/제외한 비밀 설정으로만 주입 |
| `AEGIS_NOTIFICATION_CONNECT_TIMEOUT` | `3s`, 100ms~10초 |
| `AEGIS_NOTIFICATION_REQUEST_TIMEOUT` | `10s`, 100ms~30초, 연결 기한 이상 |
| `AEGIS_NOTIFICATION_CLAIM_LEASE` | `30s`, 요청 기한+10초 이상, 최대 120초 |
| `AEGIS_NOTIFICATION_POLL_DELAY` | `1s`, 1초~1분 |

기간은 정수 밀리초입니다. URL은 설정 클래스의 toString/검증 예외에 포함하지 않습니다.
기본 local의 DB 없는 시작과 AI 기본 비활성은 유지합니다. 기존 단건/목록 조회는 운영자 인증을 그대로 적용하며
알림의 status/attemptCount/errorCode/sentAt/nextAttemptAt/version을 기존 배치 조회로 반환합니다.
실행 UUID·lease·고정 발송 본문·URL은 반환하지 않습니다. GET과 Slack 재시도는 업무 보관 기한을 늘리지 않습니다.

명시적으로 요청한 전용 채널의 연결 확인은 루트에서 다음 관리 명령을 사용합니다.
URL은 명령 인자에 넣지 않고 프로세스 환경으로 주입한 상태여야 합니다.

```powershell
.\gradlew.bat :apps:server:slackCheck --console=plain
```

DB/서버/스케줄러 없이 고정된 `[aegis-triage] Slack 연결 테스트` 메시지를 **한 번만 POST**합니다.
429/UNKNOWN도 자동 재시도하지 않으며 고정 결과 코드와 종료 코드만 출력합니다.
이 연결 확인은 업무 파이프라인·분석 정확도·승인 기능의 운영 검증이 아닙니다.

## V5·권한·검증 범위

[V5](../../apps/server/src/main/resources/db/migration/V5__add_durable_slack_delivery.sql)는 V1~V4를 보존하고
알림 발송/고정 본문 11컬럼과 `TB_TRIAGE_NOTIFICATION_GATE` 9컬럼을 추가합니다. 현재 11개 업무 테이블·148컬럼이며
향후 결정 감사까지 전체 계획은 12개입니다. 고정 gate는 migration에서 생성하고 런타임 INSERT는 허용하지 않습니다.
알림은 기존 SELECT/INSERT에 발송 가변 12컬럼 UPDATE만 추가하고 gate는 SELECT/UPDATE만 허용합니다.
원래 분석/액션 UPDATE, DELETE, DDL 권한은 추가하지 않습니다.

MySQL DDL 전체는 자동 롤백되지 않습니다. 실패 시 부분 적용과 Flyway 이력을 확인하고 운영 절차 없이 repair/skip하지 않습니다.
개발 중 고정 본문 2컬럼을 추가하면서 첫 일회용 DB를 폐기하고 새 r2 DB에 처음부터 적용했습니다.
기존 Mac mini 영구 개발/테스트 DB에는 V3~V5를 적용하지 않았습니다.

## 자체 검증과 독립 인계

2026년 12월 7일 구현자가 JDK 21·기존 Gradle Wrapper로 다음 명령을 직접 실행했습니다.
환경은 합성 계정과 새 일회용 r2 주 DB/빈 승격 DB이며 비밀은 프로세스 환경으로만 주입했습니다.

| 명령 | 결과 |
| --- | --- |
| `:apps:server:dbMigrate :apps:server:dbValidate --console=plain` | 새 주 DB V1~V5 적용·검증, exit 0 |
| `:apps:server:test :apps:server:build :apps:server:integrationTest --rerun-tasks --console=plain` | 전체 exit 0, 기본 118개·MySQL 71개, 실패/오류/건너뜀 각각 0 |

기본 102개 회귀에 HTTP/설정 9개·알림 렌더/워커 7개를 더했습니다. 통합은 기존 62개에 9개를 더했고
동시 8개 선점, 최종 429의 전역 대기, 3회 소진, 고정 본문 재사용/변조 차단, source 해제·만료/선두 진행,
실제 DB 선점/결과 flush 롤백·재개, 열별 권한, 안전 조회·부모 보관·원 업무 불변을 확인했습니다.
별도 자식 JVM은 SEND_STARTED 커밋 뒤 `halt(0)`으로 종료하고 부모가 만료 후 UNKNOWN·재발송 0을 확인합니다.
허가 지연 뒤 실제 loopback POST 0과 성공 후 DB 저장 재개 시 HTTP 재호출 0도 확인했습니다.
승격 테스트는 V1→V2→V3→V4→V5 단계별 기존 자료 보존/재실행 0, 기존 알림 8컬럼 보존과 새 필드 안전 초기화를 대조합니다.

초기 좁은 통합 실행의 신규 fixture 1개가 잘못된 출처 컬럼명 `DISCONNECTED_DT`로 실패했습니다.
기존 실제 이름 `DISABLED_DT`로 fixture만 수정해 좁은 재검증 및 최종 전체 검증을 통과했습니다.
앱 동작·권한·기대 단언을 약화하지 않았습니다. 증거는 기본 JUnit XML/HTML 및 Gradle 실행 콘솔입니다.

전체 실행 시작 이후 소스/테스트/설정/SQL 30파일을 바꾸지 않았습니다. 경로 키 정렬·개별 SHA-256 소문자·
UTF-8 JSON `separators=(',', ':')` 기준 runtime manifest 해시는
`a8c4f4c1932d50add051a8ef90d62021a80f82188301958cd1e9fa9619b15ee6`입니다.
독립 검증자가 별도의 새 주 DB/빈 승격 DB에서 기본 118개·build, V1~V5 migrate/validate,
전체 MySQL 71개를 직접 실행해 각각 exit 0, 실패/오류/건너뜀 0으로 `APPROVE`했습니다.
실제 주 DB 11개 테이블·148컬럼, 양쪽 Flyway 성공 5개, 알림 UPDATE 12열과 gate SELECT/UPDATE,
분석·액션·상태 이력의 SELECT/INSERT 전용 권한도 확인했습니다. 검증 전후 43파일의 전체 manifest
`938d6edf30889bf155ae2320e54d462be7cec89c3bbe0c8bab720f2109749c1e`는 동일했습니다.
이 단락은 독립 검증 후 문서만 갱신한 기록이며 runtime 동결 대상은 변경하지 않았습니다.

사용자의 URL 저장 완료 후 진행 담당이 `:apps:server:slackCheck --no-daemon --console=plain`을 딱 1회 실행했습니다.
2026년 12월 7일 07:53:19.515581~07:53:31.159506 UTC에 exit 0,
`Slack connection check: SENT / DELIVERED`를 확인했습니다. DB·스케줄러·AI 없이 고정 연결 메시지 1건만
전송했고 재전송은 0회입니다. 비밀 없는 실행 영수증은 `build/verification/task-4b-live-check.json`입니다.
이는 Slack HTTP 200/ok 서버 접수 확인이며 사용자의 채널 화면 확인은 수행하지 않았습니다.
업무 파이프라인 전체의 실연동·운영 워커 활성화, 실제 유료 AI 호출, 운영 사다리 수집, 승인 결정/실행, 배포는 미실행입니다.

공식 근거: [Incoming Webhook](https://docs.slack.dev/messaging/sending-messages-using-incoming-webhooks/),
[Slack 호출 한도](https://docs.slack.dev/apis/web-api/rate-limits/),
[Block Kit text](https://docs.slack.dev/reference/block-kit/composition-objects/text-object/).
