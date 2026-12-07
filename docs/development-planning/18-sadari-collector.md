# 사다리 익명 HTTP 장애 수집기

이후 원본 반영과 운영 수집 연결의 현재 상태·실제 검증은 [22 운영 수집 연결](22-sadari-live-intake.md)을 따릅니다. 아래는 격리 수집기 구현 당시의 기록이며 운영 적용 결과로 확대하지 않습니다.

기준일: 2026년 12월 7일. 사다리의 API 요청 완료 경로에서 미처리 예외·HTTP 5xx를 전용 웹훅에 전달하는 기본 비활성 생산자와 DB 없는 수신 계약 검증을 격리 작업트리에 준비했습니다. 아래 검증 시점에는 사다리 원본에 반영하지 않았습니다. 실제 운영 출처/키 등록·수집 활성화·네트워크 연결·배포·실제 AI/Slack·Task 5b~5c·원격 push는 이 변경에 포함하지 않습니다.

## 구현 경계

사다리 `RequestLogFilter`의 완료부 한 곳에서 기존 서버 UUID를 발생 ID·요청 ID·Idempotency-Key에 동일하게 사용합니다. 기존 API 필터 범위와 응답·예외 전파·MDC 복원을 유지하며 4xx(예외 동반 포함)·정상 200·업무 실패 200·단순 WARN은 제외합니다. 오류/비동기 재디스패치를 다시 수집하지 않습니다.

`CommonExceptionHandler`가 실제 예외를 503으로 변환하면 요청 속성에만 원인을 임시 보관하고 필터가 회수 즉시 제거합니다. 이 이벤트는 `HTTP_5XX`와 실제 예외 구조를 함께 전달하며 미처리 예외는 `UNHANDLED_EXCEPTION`입니다. 미처리 예외의 원래 상태가 200이면 httpStatus를 생략하고 임의 500으로 만들지 않습니다. 예외가 없는 HTTP 5xx는 허용 method와 양쪽에 등록한 route가 필수이며 원시 경로·가짜 예외로 보완하지 않습니다.

송신 정보는 등록 source/service/environment, 서버 UUID, UTC 발생 시각, 실제 예외 클래스·구조적 프레임·원인 클래스와 허용 HTTP 위치/상태입니다. 예외 message/toString·SQL·사용자/계정 식별자·원문·URL/쿼리·headers/cookies·요청/응답 body·직전 로그·metadata는 수집하지 않습니다. 구조적 프레임만 안전 형식으로 조립하며 원인 순환 차단·깊이 8·원인별 최대 1024개 프레임 탐색·서비스 위치 우선 최대 3개로 제한합니다. 출력은 최대 32행·행당 512자·JSON 256 KiB 이하입니다. 깊이/탐색 제한 밖 정보와 메시지에만 있는 정보는 복구하지 않습니다.

안전한 JSON 바이트를 요청 종료 시 먼저 만들고 원본 요청·Throwable은 큐에 넣지 않습니다. 전용 private 단일 worker와 기본 대기열 32건(진행 1건 별도)을 사용하며 포화 시 즉시 drop하고 요청 스레드에서 네트워크 실행을 하지 않습니다. `Executor` Bean을 추가하지 않아 기존 Boot 4/8/100/AbortPolicy 자동 구성을 대체하지 않습니다.

## 설정·전송·보관

사다리의 새 공통 `application.yml`은 `app.aegis`를 `AEGIS_COLLECTOR_*` 환경 변수에 연결합니다. enabled 기본 false이며 활성화에는 `prod` 단독 프로필·유효한 키와 출처/서비스/환경·단일 endpoint·등록 route가 필요합니다. `prod`와 다른 프로필을 함께 활성화해도 시작을 거부합니다. 기본 off는 HTTP/worker를 만들지 않고 비밀값 없이 유지합니다. 실제 비밀을 예시·로그·문서에 넣지 않습니다.

전송은 JDK 17 HttpClient의 한 번 POST, 연결 기본 1000ms·헤더 수신까지 전체 요청 기본 2000ms, redirect NEVER, 자동 재시도 0입니다. response는 InputStream으로 받아 본문을 읽지 않고 즉시 닫으며 200/202만 접수 성공으로 구분합니다. 401/409/429·기타 상태 및 결과 불명확을 최소 결과 분류로 기록합니다. 종료·타임아웃·큐 포화·재시작의 유실을 자동 재전송하거나 원문 보관소로 복구하지 않습니다.

운영 전에는 전용 키의 해시와 등록 출처 범위를 수신기에 준비하고 producer의 `AEGIS_COLLECTOR_ALLOWED_ROUTES`를 receiver의 `aegis.triage.allowed-routes`와 일치시켜야 합니다. 수신 환경 변수는 `AEGIS_TRIAGE_ALLOWEDROUTES_0`부터 사용합니다. HTTPS의 고정 `/api/v1/triage/events`만 사용하며 평문 HTTP의 정확한 loopback 예외는 대역 테스트용입니다. 기존 워크플로·Docker·포트·운영 비밀 주입은 변경하지 않았으므로 이번 코드 추가만으로 운영에서 활성화되지 않습니다.

익명 진단은 사다리 계정과 연결하지 않습니다. 비활성화·영구 탈퇴·복귀로 새 계정 연동이나 별도 진단 삭제/복원을 만들지 않고 기존 [POLICY](../../POLICY.md)의 업무 30일/연동 해제 정책을 유지합니다. 보관 정리 배치·백업 구현을 추가한 것은 아닙니다. 격리 작업트리에는 사다리 `docs/operations/aegis-collector.md`와 계정 정책 연결을 준비했습니다.

## 계약과 검증 상태

사다리 테스트가 실제 `getPayload` 직렬화 출력을 두 fixture와 비교하고 이 저장소의 `SadariCollectorContractTests`는 같은 fixture를 실제 `WebhookPayload.parse`에 전달합니다. 가상 키·Bean Validation·실제 fp1/ctx1을 사용하며 DB·실제 출처 등록이 필요 없습니다. 예외 유형/원인·서비스 프레임 보존, 예외 없는 503 수용, 처리503의 예외 근거, UUID·시각·줄 번호 변경 후 지문 불변을 확인하도록 구성합니다. 양쪽 fixture의 바이트 일치도 검증 시 확인합니다.

사다리 자체 테스트 범위는 기본 off·prod/설정 가드·실제 YAML과 합성 환경 변수 10개 키의 바인딩·민감 원문 비접근·깊이/순환/50행 밖 서비스 프레임 보존·큐 포화/변경된 Throwable snapshot·4xx 제외·응답/예외/MDC 불변·한 번 전송·오류 상태/redirect/미완료 response body·timeout·Boot 실행기 보존입니다. 독립 검증 판정은 별도 증거에 기록하며 자체 검사 통과를 독립 승인으로 보고하지 않습니다.

변경 전 사다리 전체 테스트는 433개 중 기존 `SadariApplicationTests.contextLoads` 한 개가 Git 제외 loc 설정/DB 환경 부재로 실패하고 조건부 Redis 테스트 한 개가 건너뛰었습니다. 이번 작업은 해당 테스트를 삭제·완화·비활성화하거나 운영 비밀을 복사하지 않습니다. 영향 테스트와 전체 결과를 대조하고 패키징을 별도로 확인합니다. 실제 애플리케이션 전체 환경·Tailnet 화면·운영 전송 검증은 별도 대기 범위입니다.

2026년 12월 7일 격리된 사다리 작업트리에서 다음 자체 검사를 실제 실행했습니다. 독립 검증의 최종 판정과는 구분합니다. 사다리는 JDK 17, 이지스는 JDK 21을 사용하고 운영 환경 변수·비밀을 전달하지 않았습니다.

| 검사 | 실제 결과 |
| --- | --- |
| 사다리 `test -PskipFrontendBuild=true`의 수집기·필터·공통 예외 처리기·Boot 실행기 대상 | 21개, 실패·오류·건너뜀 0, 종료 코드 0 |
| 사다리 `scripts/verify-project-rules.ps1` | 통과, 종료 코드 0. 해당 프로세스에만 ExecutionPolicy Bypass 적용 |
| 사다리 전체 `test -PskipFrontendBuild=true` | 443개, 기존 contextLoads 실패 1·기존 Redis 조건부 건너뜀 1, 새 실패 0, 종료 코드 1 |
| 사다리 `bootWar -PskipFrontendBuild=true -x test` | 통과, 종료 코드 0. 테스트 성공이나 프런트엔드 빌드 검증으로 해석하지 않음 |
| 이지스 `:apps:server:test :apps:server:build` | 기본 테스트 132개, 실패·오류·건너뜀 0, 빌드 종료 코드 0. integrationTest 미포함 |

실행 명령·종료 코드·JUnit 합계와 로그는 로컬 `build/verification/sadari-intake`의 각 검사 기록에 보존합니다. Git에서 제외한 비밀 설정·운영 데이터는 읽거나 복사하지 않았으며 기존 사용자 워크플로·Docker·성능/포트폴리오 파일 6개 해시와 배포 문서 원문 보존을 별도로 대조합니다. 공개된 운영 YAML·워크플로는 확인하고 격리 작업트리에 복사했습니다. 이번 작업에서 프런트엔드를 변경하지 않았고 격리본에 Node 의존성을 설치하지 않아 `verify-project-rules.ps1 -Full`은 실행하지 않았습니다. 실제 서버 전체 환경 성공이나 운영 연동 완료를 주장하지 않습니다.

마지막 구현 보완은 실제 YAML 바인딩 테스트 한 개와 문서만 변경했습니다. 자체 검증에서 영향·전체 테스트와 규칙 검사를 다시 실행했으며 변경 없는 런타임 WAR와 이지스 결과를 재사용했습니다. 이후 별도 검증 담당이 아래 명령을 직접 다시 실행해 수집기 범위 `APPROVE`, 전체 서비스 환경 `검증 대기`로 판정했습니다.

## 독립 검증 결과

2026년 12월 7일 별도 검증 담당이 격리된 사다리 작업트리에서 아래 사다리 명령을, 이지스 루트에서 이지스 명령을 실행했습니다. 모든 Gradle 명령에는 `--rerun-tasks --console=plain`을 적용했습니다.

| 실제 명령 | 결과 |
| --- | --- |
| `./gradlew.bat test -PskipFrontendBuild=true --tests '*.Aegis*' --tests '*RequestLogFilterTest' --tests '*CommonExceptionHandlerTest' --tests '*AsyncExecutionConfigTest' --tests '*LogSafeTest'` | 21개, 실패·오류·건너뜀 0, 종료 코드 0 |
| `powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File scripts/verify-project-rules.ps1` | 통과, 종료 코드 0. 프로세스 범위 정책만 적용 |
| `./gradlew.bat test -PskipFrontendBuild=true` | 443개, 기존 contextLoads 실패 1·기존 Redis 조건부 건너뜀 1, 새 실패 0, 종료 코드 1 |
| `./gradlew.bat bootWar -PskipFrontendBuild=true -x test` | 백엔드 WAR 성공, 종료 코드 0. 프런트엔드·테스트는 패키징에서 제외 |
| `./gradlew.bat :apps:server:test :apps:server:build` | 기본 테스트 132개, 실패·오류·건너뜀 0, 빌드 종료 코드 0. integrationTest 미포함 |

판정과 실제 명령·로그·JUnit XML·파일 보존 근거는 로컬 `build/verification/sadari-intake-review/result.json`과 같은 디렉터리의 각 검사 산출물에 기록했습니다. 독립 검증 전후 대상 23개 파일 해시는 같았고, 사다리 원본 추적 파일 838개·기존 사용자 파일 7개·격리본 보호 파일 6개·배포 문서 원문·양쪽 fixture 바이트 보존도 확인했습니다. 이후 변경은 이 문서와 사다리 운영 문서의 결과 기록뿐입니다.

수집기 범위 승인은 익명 직렬화·제한 전송·실패 격리·실제 수신 계약에 대한 판정입니다. 전체 `contextLoads`는 기존 Git 제외 loc 설정과 DB 환경 부재로 계속 실패하므로 전체 서비스 환경은 검증 대기입니다. 실제 운영 출처/키 등록·전송·Tailnet 화면·운영 배포·실제 AI/Slack·Task 5b~5c는 실행하지 않았습니다. 원본 반영·commit·push도 검증 시점에는 수행하지 않았습니다.
