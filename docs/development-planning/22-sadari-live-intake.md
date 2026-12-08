# 사다리 운영 장애 수집 연결

이후 무료 폴백/Slack 활성화는 [23 운영 Slack](23-operational-slack.md)을 따릅니다. 아래의 기능 4개 off·대기 분석 2개는 이 연결 단계 당시 검증 기록입니다.

후속 수집 설정의 CI 전달·동일 이미지 재배포·불변 이미지/설정 복구는 [24 배포 인계](24-deployment-sync.md)를 따릅니다. 아래의 CI 미통합은 최초 수동 연결 단계 당시 한계이며 원격 CI 실행 여부는 후속 기록에서 별도로 확인합니다.

기준일: 2026년 12월 8일 KST. 사다리 운영 앱의 익명 HTTP 장애 수집을 이지스에 연결하고, 최종 이미지·비공개 HTTPS·합성 접수/재전송/중복·마스킹·기존 서비스 보존을 확인했습니다. AI·승인 대기·Slack·결정은 계속 꺼져 있으며 실제 키 회전 연습은 수행하지 않았습니다. 실제 실행과 미실행 범위는 아래 증거로 구분합니다.

## 범위와 통신 경계

이번 단계는 사다리 운영 HTTP 장애의 익명 수집만 연결합니다. 이지스의 AI·승인 대기·Slack 알림·사람의 결정 플래그는 계속 **4개 모두 false**입니다. 사용자 데이터·사다리 DB에 강제 장애를 만들거나 외부 업무 액션을 실행하지 않습니다. 공개 ingress·Funnel·GHCR/CD·원격 push도 포함하지 않습니다.

AI가 꺼져 있어도 새 대표 접수에는 `WAITING` 분석 작업이 저장됩니다. 이는 AI 호출·비용 예약·분석 완료가 아니며 중복 이벤트에는 새 분석 작업을 만들지 않습니다. 이후 AI 활성화 전에는 [Task 3c](14-task-3c-analysis.md)의 보관/선점·비용 기준과 기존 대기 작업의 처리 범위를 다시 확인합니다.

통신은 `사다리 수집기 → Tailnet HTTPS :8443 → Tailscale Serve → Mac mini loopback :18080 → 이지스`입니다. 사다리와 이지스의 Docker 네트워크·DB·계정·볼륨은 합치지 않습니다. 수집기는 기존 JDK 신뢰 저장소의 인증서/호스트 검증과 리다이렉트 금지를 유지합니다. 이지스의 DB VERIFY_IDENTITY·prod/db·UTC·OSIV=false·JPA validate도 유지합니다.

새 Serve mount는 `/api/v1/triage/events`입니다. 설치된 Serve의 실제 동작은 해당 경로와 **하위 경로**도 전달하므로 POST 전용 필터나 정확한 경로 하나만 공개하는 ACL로 설명하지 않습니다. 정확한 경로의 목록 GET·하위 단건 조회에는 별도 운영자 Bearer 인증이 필요하고 수집 키로 조회·승인을 할 수 없습니다. 결정 기능은 꺼져 있습니다. 루트·Actuator 등 prefix 밖 경로는 전달하지 않습니다. 기존 3306·13900 TCP Serve 설정을 보존하고 인터넷 Funnel은 켜지 않습니다.

이 경로는 Tailnet 접근을 전제로 하며 일반 인터넷 공개 주소가 아닙니다. Tailnet 장치 권한이 웹훅 API Key나 운영자 권한을 대신하지 않습니다. 임의 클라이언트의 전달 헤더를 사용자·승인 권한으로 신뢰하지 않습니다.

## 배포 산출물과 보존 범위

| 대상 | 식별값·방법 |
| --- | --- |
| 이지스 기준 커밋 | `428c26170867dc9537a39c7cbfceb32860d4d9cf` |
| 기존 사다리 운영 revision | `3893bc02cc31a700faa33f18d67981de20659123` |
| 수집기 소스 | `64414bb871d91ec18f29df19b77cf6f5a4317c5f`의 격리 detached 작업트리 |
| 기존 운영 WAR | SHA-256 `e66b2aede50a4e1d1fa80e4d7e084f97ce138d33336a9b913c7ac5978dd7f201` |
| 최종 수집 WAR | SHA-256 `43e1c5948a1a9ae90cc5b96b5e95236f6d4ccaccf65c7df25c6dc04bff400aba`, 122,595,890바이트 |
| 사다리 최종 이미지 | 로컬 태그 `sadari-aegis:64414bb871d91ec18f29df19b77cf6f5a4317c5f`, image ID `sha256:b63aaf5108c6950fa47f03f33fbd9b27e3fb35124d56b4e0ca6aba26dae4573a` |
| 사다리 운영 컨테이너 | `cfc70570a0e1b661aad8a8b81d0296b7b795ec4025048aaec5af129483c7a70e` |
| 운영 화면·의존성 | 기존 WAR의 정적 파일 216개·라이브러리 241개와 나머지 비변경 archive entry 바이트 보존 |
| DB 스키마 | 변경 없음. 이지스 기존 V1~V6·사다리 스키마 유지 |

기존 배포 revision과 수집기 커밋 사이의 `src/main` 변경은 `CommonExceptionHandler`, `RequestLogFilter`, 신규 `AegisCollector`·`AegisSettings`, `application.yml`의 5개 파일뿐입니다. 프런트엔드·기존 정적 자원·Gradle 빌드 정의의 소스 차이가 없음을 확인합니다. 원본 사다리 작업트리의 사용자 미커밋 변경과 정리 작업은 보존하며 그 파일로 운영 이미지를 만들지 않습니다.

Java 17에서 수집기 소스를 컴파일·테스트한 전체 후보 WAR는 기존 화면 자원 216개를 보존했으나, 그 밖에 줄바꿈 차이 35개와 클래스 바이트 차이 66개가 있었습니다. 이를 운영 변경으로 함께 배포하지 않습니다. 최종 WAR는 **기존 운영 WAR를 기반으로 위 5개 런타임 entry만 교체/추가**합니다. 기존 `CommonExceptionHandler.class`·`RequestLogFilter.class` 2개를 교체하고 `AegisCollector.class`·`AegisSettings.class`·`application.yml` 3개를 추가합니다. 삭제는 없으며 나머지 entry는 모두 기존 운영본과 바이트가 같습니다. 새 클래스의 컴파일 classpath 라이브러리 241개도 기존 운영본과 같음을 대조합니다. 전체 재빌드 후보와 최종 조립 산출물을 구분하고 최종 WAR 해시를 이미지의 검증 대상에 연결합니다.

이 방식은 이번의 소스 변경 범위가 작고 classpath가 일치한다는 검증에 한정합니다. 이후 의존성·리소스·API 계약이 바뀌면 같은 overlay 목록을 재사용하지 않고 새 변경 범위를 검증합니다. 원격 CI의 전체 빌드나 새 프런트엔드 빌드를 수행한 것으로 보고하지 않습니다.

## 출처·키·허용 라우트

수신 출처는 프로젝트 `SADARI`, 출처 `SADARI`, 서비스 `sadari-api`, 환경 `prod`로 한정합니다. 전용 32바이트 난수의 소문자 hex64 키를 호스트에서 생성하고, 이지스에는 SHA-256 해시와 키 버전 1만 등록합니다. 기존 출처나 키 파일이 있으면 자동 덮어쓰기하지 않습니다. 운영자 토큰·본문 HMAC·다른 서비스 키를 재사용하지 않습니다.

생산자 원래 키와 수집 설정은 사다리 호스트 전용 `secrets/aegis-collector.env`에 0600으로 보관합니다. 이지스 환경 파일에 생산자 원래 키를 넣지 않습니다. 키는 셸 argv·URL·로그·문서·이미지·Windows 임시 파일로 옮기지 않고 검증 요청도 제한 파일/stdin으로 구성합니다. 키 해시를 포함한 출처 행은 UTC 등록/수정 시각·활성 상태·잠금 버전 0으로 시작합니다.

확정 소스의 리터럴 Controller 매핑을 조합해 운영 API 라우트 **129개, 메서드 매핑 148개**를 정렬한 목록으로 만듭니다. `loc & !prod` 전용 간편 로그인과 `/api` 필터 밖 6개 매핑은 제외합니다. 경로 상수·해석할 수 없는 어노테이션은 임의 추정하지 않고 카탈로그 생성을 거부합니다. 각 라우트가 수신기의 허용 문자·256자 상한에 맞는지 확인하며 실제 사용자 URL이나 경로 변수 값은 저장하지 않습니다.

이 동일한 목록을 생산자의 `AEGIS_COLLECTOR_ALLOWED_ROUTES`와 수신기의 `AEGIS_TRIAGE_ALLOWEDROUTES_0`부터 이어지는 환경 변수에 적용합니다. 실제 예외가 없는 5xx는 이 등록 목록과 허용 메서드를 갖춰야 수집합니다. 프레임워크 내부·동적 등록·비동기 작업·필터 범위 밖 장애까지 전부 수집한다고 보장하지 않습니다. 수집기의 정보 제한·큐 32·한 번 전송·타임아웃·유실 정책은 [18 수집기 기록](18-sadari-collector.md)을 유지합니다.

## 수동 키 회전과 긴급 수신 중단

키 수명주기의 정책은 [POLICY](../../POLICY.md#1-웹훅-인증-및-접근-통제)를 따릅니다. 현재 출처 관리 API·자동 회전 배치·동시 다중 키 수락은 없습니다. 전용 DB의 권한 있는 운영 작업으로 아래 순서를 수행하며 키 원문을 기록하지 않습니다. 사다리 사용자 DB나 다른 출처는 조작하지 않습니다.

1. 작업 ID·UTC·정확한 출처 범위와 현재 출처 잠금 버전/키 버전을 기록합니다. 해당 출처 행을 `SELECT ... FOR UPDATE`로 잠그고 사전 확인한 버전·상태가 일치할 때만 변경합니다. 직접 SQL도 출처 `VERSION_CNT`를 증가시키고 수정 시각을 UTC로 갱신합니다. 조건부 갱신의 영향 행이 정확히 1개가 아니면 중단하고 최신 상태부터 다시 확인합니다.
2. 먼저 출처를 `USE_YN=N`, `DISABLED_DT=UTC 현재 시각`으로 바꿔 신규 수신·새 승인·후속 실행 허가를 차단합니다. 기존 키 요청이 401이고 해당 검증 요청이 이벤트·집계·작업을 만들지 않는지 확인합니다. 긴급 유출 대응도 이 수신 중단을 먼저 수행하며 AI·Slack 등 후속 기능을 켜서 확인하지 않습니다. 이미 수락한 사건·승인 감사는 삭제하지 않습니다.
3. 호스트에서 새 독립 난수 키를 생성해 임시 0600 파일에만 보관합니다. 출처가 비활성이고 예상 잠금 버전/키 버전이 맞는 상태에서 행 잠금을 잡고 새 SHA-256 해시·증가한 `API_KEY_VERSION_CNT`·증가한 잠금 버전을 원자 반영합니다. 이 단계에서도 출처는 비활성으로 유지합니다. 원본 키는 DB에 저장하거나 여러 키를 함께 수락하지 않습니다.
4. 생산자의 `secrets/aegis-collector.env`는 기존의 비밀 없는 설정을 유지하면서 새 키만 담은 0600 임시 파일을 준비하고 같은 파일시스템에서 원자 교체합니다. 파일을 source/출력하지 않습니다. 고정한 동일 이미지와 override로 **사다리 앱만** 다시 기동하고 화면·안전한 조회·기존 mount/네트워크/환경과 수집 설정을 확인합니다. 재기동 중 진단 대기열은 복원되지 않으며 중단 구간의 사건이 유실될 수 있습니다.
5. 새 해시·키 버전·잠금 버전과 비활성 상태를 다시 잠금/조건으로 검사한 뒤 출처를 활성화하고 `DISABLED_DT=NULL`·수정 시각/잠금 버전을 갱신합니다. 이전 키 401/무쓰기와 새 키의 정상 계약 응답을 확인합니다. 새 발생은 202 또는 활성 지문의 중복 200이며, 보관 중인 같은 발생/본문의 인증 확인은 replay 200일 수 있습니다. 조회·승인 운영자 토큰과 본문 HMAC 설정은 변경하지 않습니다.
6. 작업 ID·실행 UTC·이전/이후 키 버전/잠금 버전·조건부 갱신/인증/접수 결과를 비밀 없는 운영 증거로 남깁니다. 이는 새 DB 키 감사 테이블을 추가한 것이 아니며 기존 사건·결정 감사의 보관을 대체하지 않습니다. 사용한 임시 키·옛 생산자 비밀 복사본은 정확한 작업 경로와 소유를 검증한 뒤 제거합니다. 보관할 새 생산자 설정과 실제 앱은 유지합니다.

새 키 반영·앱 기동·검증 중 실패하면 출처는 비활성으로 두고 생산자도 필요 시 기본 off로 복구합니다. 미확인 상태를 활성으로 밀어붙이거나 유출된 옛 키를 다시 허용하지 않습니다. 단순 네트워크 오류에 키를 재발급하는 자동 반복도 하지 않습니다. 이미 전송 허가된 외부 요청의 원격 취소를 보장하지 않으며 그 경계는 POLICY의 연동 해제 기준과 같습니다.

위 절차는 수동 운영 가이드이며 이번 작업에서 실제 키 회전을 완료한 것은 아닙니다. 선택적인 운영 회전 연습은 단계별 비활성화로 출처가 꺼진 상태로 남거나 후속 키 버전 조건이 어긋날 수 있다는 자동 승인 검토의 거절로 **프로세스 시작 전에 중단**했습니다. 해당 연습의 SQL·키·환경 파일 변경은 발생하지 않았고 출처 1은 활성, 키 버전 1·잠금 버전 0과 기존 키를 유지합니다. 절차 검토와 실제 운영 회전 실행의 증거는 구분합니다.

## 수동 배포와 복구

Mac mini에서 확인한 Tailscale CLI는 1.102.4입니다. 기존 Serve 설정과 8443 미사용 여부를 먼저 확인한 뒤 새 HTTPS mount만 추가합니다. Serve는 mount prefix를 제거하므로 target에도 동일 경로를 넣습니다. 기존 TCP 전달과 Funnel 미사용을 적용 전후에 대조합니다. CLI 의미는 [공식 Serve 문서](https://tailscale.com/docs/reference/tailscale-cli/serve)를 참고하되 설치 버전의 도움말과 실제 HTTP 결과를 함께 확인합니다.

```sh
tailscale serve status --json
tailscale serve --bg --https=8443 --set-path=/api/v1/triage/events \
  http://127.0.0.1:18080/api/v1/triage/events
```

사다리 호스트 실행 루트의 기존 `docker-compose.yml`에 [수집기 override](../../deploy/sadari-collector.compose.yml)를 `compose.aegis-collector.yml`로 함께 적용합니다. override는 검증한 `AEGIS_SADARI_IMAGE`와 raw `secrets/aegis-collector.env`만 추가합니다. 기존 앱의 환경 파일·포트·네트워크·업로드/Firebase mount를 보존하고 MySQL/Redis 서비스는 교체하지 않습니다.

이미지 식별값만 별도 `.env.aegis-collector`에 보관합니다. 환경 파일 전체를 source하거나 Compose의 비밀 포함 config를 출력하지 않습니다. `config --quiet`와 필요한 비밀 없는 필드만 검사합니다. 아래 명령은 Mac mini의 사다리 실행 루트에서 사용합니다.

```sh
docker compose --env-file .env --env-file .env.aegis-collector \
  -f docker-compose.yml -f compose.aegis-collector.yml config --quiet
docker compose --env-file .env --env-file .env.aegis-collector \
  -f docker-compose.yml -f compose.aegis-collector.yml \
  up -d --no-build --pull never --no-deps app
```

사다리 운영 앱만 교체하며 직전 이미지와 설정을 보존합니다. 실패하면 새 수집기를 끄고 직전 검증 이미지/설정으로 앱만 복구합니다. 신규 출처의 연동 해제는 기존 정책에 따라 신규 수신을 차단하며 이미 접수한 사건·감사 기록은 삭제하지 않습니다. 새 Serve mount만 해당 포트/경로를 지정해 제거하고 `serve reset`, `down -v`, 전역 prune, DB 초기화는 하지 않습니다. 복구와 재배포는 대상 이미지·설정·출처 상태를 먼저 대조합니다.

```sh
tailscale serve --https=8443 --set-path=/api/v1/triage/events off
```

**현재는 수동 배포입니다.** 기존 사다리 CI는 이 override와 호스트 수집 설정을 관리하지 않습니다. 향후 기본 Compose만 사용하는 CI 배포는 수집기가 없는 이미지나 기본 off 설정으로 되돌릴 수 있으므로 다음 배포 전에 수집 설정 전달·검증·복구를 CI에 통합해야 합니다. 이번 작업은 사용자 미커밋 워크플로/Docker 변경을 수정하거나 master push로 자동 배포를 유발하지 않습니다.

## 검증 기록

| 검사 | 현재 증거 |
| --- | --- |
| 수집기 영향 테스트 | 격리 Java 17에서 `test -PskipFrontendBuild=true`와 Aegis·필터·공통 예외 처리기·Boot 실행기·안전 로그 필터 적용. 21개·실패/오류/건너뜀 0, exit 0 |
| 사다리 기본 규칙 검사 | 프로세스 범위 ExecutionPolicy Bypass로 `scripts/verify-project-rules.ps1`, exit 0 |
| 백엔드 WAR 패키징 | `bootWar -PskipFrontendBuild=true -x test --rerun-tasks --no-daemon --console=plain`, exit 0. 프런트엔드 신규 빌드 아님 |
| 최종 WAR 조립 | 5개 entry만 변경/추가·삭제 0·정적 파일/의존성/나머지 entry 동일. `final-war-manifest.json` |
| 라우트 카탈로그 | 129개/148메서드·리터럴 파서 자체 검사 6개·유효성 검사 통과. `routes.json` |
| 비공개 HTTPS | 실제 경로/하위 단건·결정 경로 무인증 401, 루트/Actuator 404·리다이렉트 0·TLS 검증 성공, exit 0. 기존 Serve/서비스/DB 기준선 보존. `network-probe.json` |
| 최종 이미지의 Java 17 TLS | 같은 이미지의 실제 JRE로 인증서/호스트 검증을 유지한 HTTPS 요청·TLSv1.3·무인증 401 확인, exit 0. `packaged-tls.log`, `packaged-probe.json` |
| 최종 WAR 수집 클래스의 합성 전송 | 최종 이미지 안의 `AegisCollector`를 별도 프로브에서 실행해 운영 HTTPS 수신 202·RECEIVED 저장, 제외 요청 큐 증가 0·안전 본문·완료 작업 1 확인, exit 0. `packaged-pipeline.log`, `packaged-probe.json`. 운영 API에 강제 오류 endpoint를 추가하거나 실제 사용자 장애를 만든 검사가 아님 |
| 사다리 앱만 수동 교체 | 최종 image ID/WAR 해시·재시작 횟수 0, 기존 환경/포트/네트워크/mount·원본 호스트 파일 보존, exit 0. `sadari-deploy.log`, `live-checks.json` |
| 기존 HTTP 동작 보존 | 루트 200·본문 동일, 공개 개인정보처리방침 HTTP/업무 코드 200·본문 동일, 보호 API 무인증 401 유지. 나머지 4개 기존 서비스와 DB 스키마 보존을 포함한 9개 자체 검사 통과. `sadari-http-before.json`, `live-checks.json` |
| 운영 HTTPS 수신/조회 계약 | 신규 202/RECEIVED·같은 발생/본문 200/replayed·본문 비밀값만 변경한 충돌 409·새 ID/동일 지문 200/DUPLICATED/count 2. 키 누락/출처 불일치 401 무쓰기·수집 키 조회 거부·마스킹/내부 근거 비노출·캐시/보안 헤더를 포함한 13개 자체 검사 통과, exit 0. `http-contract.json` |
| 원본/격리 소스 보존 | 사다리 원본 Git 상태·기존 수정 추적 파일 7개 해시 일치, 격리 작업트리 clean, exit 0. `source-preservation.json` |
| 수동 키 회전/폐기 | 잠금/예상 버전·비활성 우선·원자 파일 교체·실패 시 비활성 유지·감사 보존의 수동 절차를 정의. 선택적인 실제 운영 회전 연습은 자동 승인 검토 거절로 시작 전 중단하여 미실행. 기존 활성 출처·키 버전 1·잠금 버전 0 유지, 자동 회전 미구현 |
| 독립 산출물/HTTPS/교체 전 gate | 검증 담당이 최종 WAR 5개 entry·정적 216·라이브러리 241·원본 보존/라우트의 15개, 비공개 경로/기존 TCP 보존의 11개, 최종 이미지·등록 범위·키/라우트·4개 off·기존 서비스/화면 보존의 18개를 직접 검사, 모두 exit 0. 교체 전 gate는 수동 사다리 앱 교체 범위 APPROVE. `build/verification/live-intake-review/artifact-checks.json`, `network-checks.json`, `pre-deploy-checks.json` |
| 독립 운영 검증 | 검증 담당이 실제 운영 컨테이너의 수집 설정·원래 키 해시 일치·수집 키 조회/승인 거부·결정 off·안전 조회와 직접 실행한 최종 수집 클래스 canary 200/DUPLICATED/count 2·임시 도구 정리를 포함한 23개 검사 통과, exit 0. `post-deploy-checks.json` |
| 최종 운영/정리 자체 확인 | 합성 이벤트 4·상태 이력 6·지문 그룹 2/각 count 2·각 고정 600초·WAITING 분석 작업 2. 출처 1 활성·키 버전 1/잠금 버전 0, 예산/gate 각 1·Flyway 6, 분석 시도/결과·액션·알림·결정 감사 0. 민감정보 미노출·비밀 파일 0600·원본 설정/기존 서비스/스키마 보존·소유한 임시 probe 제거를 포함한 13개 검사 통과, exit 0. `final-checks.json`, `state.json` phase=complete |
| 독립 최종 재확인 | 실제 동일 앱/이미지·현재 키/비밀 파일/DB 일치·회전 백업 부재·정확한 합성 4건·전체 13테이블 DDL/무관 데이터·기존 4개 서비스·Serve/호스트 설정 보존·기능 4개 off의 13개 검사 통과, exit 0. 수동 회전 절차 검토와 실제 회전 미실행을 구분. `final-runtime-checks.json` |
| 독립 정리 재확인 | 진행/검증 담당의 호스트·컨테이너 임시 helper와 추출 디렉터리 부재, 실제 이미지/WAR/비밀·동일 사다리 앱과 healthy 이지스 보존·root 상태 complete 확인, exit 0. `cleanup-checks.json` |
| 최종 문서 인계 | 변경 파일 12개 SHA-256 manifest와 문서/링크 검사를 별도 검증자에게 인계. 최종 판정과 대상 manifest는 독립 `result.json`에서 확인 |

검증 자료는 Git 제외 `build/verification/live-intake/`, 독립 자료는 `build/verification/live-intake-review/`에 명령·종료 코드·로그·소스/파일 해시로 남깁니다. 자체 검사를 독립 승인으로 보고하지 않으며 최종 변경 파일은 `implementation-manifest.json`으로 식별합니다. 실행 중 UTC 12월 7일은 KST 12월 8일에 해당합니다. 합성 이벤트 4건은 실제 사용자 장애로 보고하지 않으며 업무 보관 정책에 따라 유지합니다. 소유한 임시 probe와 검증 도구만 정리하고 운영 앱·현재 키/설정·실행 WAR/이미지/릴리스와 복구 자원은 보존했습니다.

기존 [18 기록](18-sadari-collector.md)의 전체 443개 중 환경 부재 실패 1·조건부 건너뜀 1은 과거 결과이며 이번의 전체 테스트 성공으로 세지 않습니다. 이번에는 새 영향 테스트 21개와 WAR 패키징을 실행했고 독립 담당은 그 실행 증거와 최종 산출물을 직접 대조했으며 전체 Gradle을 다시 실행하지 않았습니다. 이지스 전체 integrationTest·사다리 프런트엔드 신규 빌드·전체 로그인/화면·실제 사용자 강제 장애·유료 AI·Slack·공개 ingress·지속 부하·호스트 장애 복구는 별도 범위입니다.

정제 사건·감사의 보관은 [POLICY](../../POLICY.md)의 업무 30일 기준을 유지합니다. 이번 연결로 자동 만료 삭제 배치·백업 자동화/암호화·자동 키 회전·호스트 재해복구가 구현된 것은 아닙니다. 수집기의 비영속 대기열·한 번 전송 정책에 따른 유실 가능성과 단일 호스트 장애 위험은 남아 있습니다.
