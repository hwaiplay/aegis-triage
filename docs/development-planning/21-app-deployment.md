# Mac mini 애플리케이션 실제 배포

이후 무료 폴백/Slack 활성화의 별도 override와 실제 검증은 [23 운영 Slack](23-operational-slack.md)을 따릅니다. 아래의 기능 4개 off는 21 단계 당시 기록입니다.

이후 사다리 운영 수집의 출처/키·비공개 HTTPS·실제 연결 범위는 [22 운영 수집 연결](22-sadari-live-intake.md)을 따릅니다. 아래는 앱 최초 배포 당시의 검증 기록입니다.

확인일: 2026년 12월 8일 KST

Mac mini의 **loopback 앱 배포·운영 읽기 전용 검사·앱만 graceful 재시작·격리 QA 정리**를 확인했습니다. [19 배포 준비](19-app-deployment.md)의 실행 이미지와 앱 Compose를 기존 [20 운영 DB](20-production-database.md)에 연결했으며 후속 기능 4개는 모두 꺼져 있습니다. 실제 검증 범위와 미실행 항목은 아래 증거로 구분합니다.

## 범위와 배포 대상

Mac mini `~/aegis-triage`에서 [compose.app.yml](../../compose.app.yml)의 `aegis-triage-app` 프로젝트와 `app` 서비스만 배포합니다. 호스트 게시 주소는 `127.0.0.1:18080 → 8080`, 연결 네트워크는 `aegis-triage-prod-infra` 하나이며 DB는 `aegis-triage-mysql-prod:3306/aegis_triage_prod`입니다. `prod` 그룹의 `db` 포함, JPA validate·UTC·OSIV=false와 VERIFY_IDENTITY TLS를 유지합니다.

AI·승인 대기·Slack 알림·사람의 결정 플래그는 Compose에서 **4개 모두 false**입니다. 사다리 운영 출처/키 등록·실수집·사다리 배포·공개 ingress·Tunnel/Serve·유료 AI·Slack 발송·GHCR/CD·push·Task 5b~5c는 이 단계에 포함하지 않습니다. 기존 사다리 앱/MySQL/Redis와 이지스 개발/테스트 MySQL·운영 MySQL을 재시작하거나 재생성하지 않습니다.

| 식별값 | 검증 대상 |
| --- | --- |
| 기준 HEAD | `acd6fe61125ed4a1a1c1f9e2fc5a351f19a31ad2` |
| 실행 JAR | `apps/server/build/libs/server-0.0.1-SNAPSHOT.jar`, SHA-256 `0b3ef9f49c46cd709e24208f39c80ac962db82fdf474dd3d84e628efcc57af16` |
| ARM64 이미지 | 로컬 태그 `aegis-triage:acd6fe61125ed4a1a1c1f9e2fc5a351f19a31ad2`, image ID `sha256:c890c4c5ac14310d03bdfbf607eae1bc4a182aea61e0ab3697494e3229937d3d`. GHCR 게시 없음 |
| 실제 앱 컨테이너 | `36fb0c5ae721f3129a3c8f4f666d5248cdf8272f9d8bf73553f4ab3612303b0a`, 재시작 후 같은 컨테이너/이미지 |
| 추적 파일 변경 | 문서 상태/안내만 변경. Java·런타임·빌드 정의·V1~V6는 변경하지 않음 |

## 비밀 설정과 사전 확인

[환경 예시](../../deploy/app-prod.env.example)의 필수 DB/runtime·truststore·운영자 해시·본문 HMAC 설정만 호스트의 `secrets/app-prod.env`에 주입합니다. 운영자 원본 토큰과 HMAC 키는 서로 독립적인 난수로 생성하고 수집 키와 공유하지 않습니다. 운영자 원본 토큰은 별도 비공개 호스트 파일에 보관하며 앱에는 SHA-256만 전달합니다. 출처를 등록하지 않아도 운영자 조회와 DB 시작 검증은 가능합니다.

`secrets` 디렉터리는 0700, 환경/토큰 파일은 0600입니다. 원본 운영자 토큰은 `secrets/production/operator-token`에 보관합니다. 기존 운영 DB의 runtime 비밀과 공개 CA 전용 `secrets/production/mysql-truststore.p12`만 사용하며 root/migrator/backup 비밀·서버/CA 개인키·DB 볼륨은 앱에 전달하지 않습니다. 공개 CA 신뢰 파일은 읽기 전용이며 앱 UID가 읽을 수 있는 권한을 확인합니다. 비밀 원문을 셸 인자·URL·Git·문서·이미지·검증 로그에 넣거나 환경 파일을 source/출력하지 않습니다. 전체 `docker inspect`/Compose config 대신 필요한 비밀 없는 필드와 `config --quiet`만 확인합니다.

배포 직전에 정확한 앱 프로젝트/컨테이너·18080·이미지 태그·환경 파일의 충돌 여부와 디스크/메모리를 확인합니다. 기존 5개 서비스의 컨테이너 ID·시작 시각·재시작 횟수·실행 상태, 개발/테스트 V2, 운영 V1~V6·전체 13테이블의 데이터/DDL과 seed 상태를 기준선으로 보존합니다. 기존 자원이 있으면 무조건 덮어쓰지 않고 소유/상태부터 대조합니다.

## 실행 순서와 성공 판정

1. Windows의 프로젝트 루트에서 Java 21·Gradle Wrapper로 기본 test/build를 새로 실행하고 JAR 해시를 확인합니다. 기존 [19 기록](19-app-deployment.md)의 MySQL 통합 테스트 85개는 과거 결과이며 이번 새 실행으로 세지 않습니다. `931c160031ceaa24586db41cfc7a34d5a3148bd8` 이후 기준 HEAD까지 제품 소스·빌드 정의·V1~V6·runtime grants는 같고 JAR 해시도 같습니다. 이번에는 그 근거를 연결하고 최종 이미지의 격리 HTTP/실제 배포를 직접 검증합니다. 기본 build에는 integrationTest가 포함되지 않습니다.
2. 같은 JAR로 Mac mini의 ARM64 이미지를 한 번 빌드합니다. Dockerfile의 고정 JRE와 `.dockerignore`를 유지하고 이미지 안에서 Gradle 재빌드나 소스 복사를 하지 않습니다.
3. 최종 이미지와 별도 TLS/V6 MySQL·합성 출처·독립 자격 증명으로 아래 HTTP 쓰기 검증을 먼저 수행합니다. 운영 DB에는 합성 출처/이벤트를 만들지 않습니다.
4. 동일 image ID를 기존 운영 DB에 연결해 앱 서비스만 시작하고 운영에서는 인증/조회·관리 경로·보안 설정을 읽기 전용으로 확인합니다.
5. 앱만 정상 종료/재시작하고 health·인증 조회·운영 DB 및 기존 서비스 기준선을 다시 대조합니다. 소유한 격리 QA 자원만 정리하고 실제 앱·운영 DB·비공개 운영 설정은 보존합니다.

호스트의 전용 실행 루트 `~/aegis-triage`에서 사용하는 배포/확인 명령은 다음과 같습니다. 빌드 입력은 `releases/acd6fe61125ed4a1a1c1f9e2fc5a351f19a31ad2`에 두고 `.env.app`의 `AEGIS_APP_IMAGE`는 위 로컬 image ID로 고정합니다. 인증 요청은 토큰을 argv에 넣지 않는 제한 파일/stdin 방식으로 수행합니다.

```sh
docker compose --env-file .env.app -f compose.app.yml config --quiet
docker compose --env-file .env.app -f compose.app.yml up -d --pull never --no-build --wait --wait-timeout 120 app
docker compose --env-file .env.app -f compose.app.yml ps
docker compose --env-file .env.app -f compose.app.yml exec -T app /app/healthcheck.sh
curl --silent --output /dev/null --write-out '%{http_code}\n' http://127.0.0.1:18080/api/v1/triage/events
```

무인증 목록은 401, 인증된 빈 목록은 200이어야 합니다. 상태 전용 readiness/liveness는 컨테이너 내부 `127.0.0.1:8081`에서만 200이어야 하며 업무 포트의 `/actuator/health`와 관리 env는 404여야 합니다. UID/GID 10001·read-only rootfs·capabilities 제거·no-new-privileges·메모리/CPU/PID/로그 제한·loopback만 게시·전용 네트워크와 읽기 전용 공개 CA mount를 확인합니다.

### 격리 환경의 양성 HTTP 검증

| 요청/검사 | 기대 결과 |
| --- | --- |
| 합성 출처의 새 발생 | 202/RECEIVED, 마스킹된 이벤트·최초 상태 이력·분석 대기 의도 원자 저장 |
| 같은 발생 ID·같은 본문 | 200/replayed=true, 추가 이벤트/횟수/이력 없음 |
| 같은 발생 ID·다른 본문 | 409, 기존 저장 내용 불변 |
| 새 발생 ID·활성 구간의 같은 지문 | 200/DUPLICATED, 대표 occurrenceCount=2 |
| 인증된 단건/목록 조회 | 200, 내부 근거·자격 증명/HMAC 비노출, 합성 비밀/PII 마스킹 |
| 한 시나리오의 DB 증가분 | 이벤트 2·상태 이력 3·지문 그룹 1/count 2·WAITING 분석 작업 1 |
| 기능 off의 후속 부작용 | 분석 시도/결과·액션·알림·결정 감사 모두 0, AI/Slack 호출 없음 |

AI off에서도 대표 접수의 `WAITING` 분석 작업은 생성됩니다. 이는 유료 호출/비용 예약이나 분석 완료가 아니며, 후일 기능 활성화 때 기존 대기 작업을 처리할 수 있으므로 활성화 전에 [Task 3c](14-task-3c-analysis.md)의 범위와 한도를 재확인합니다.

## 앱 재시작과 복구

운영 DB/다른 프로젝트를 중단하지 않고 앱 서비스만 재시작합니다.

```sh
docker compose --env-file .env.app -f compose.app.yml restart --timeout 30 app
docker compose --env-file .env.app -f compose.app.yml exec -T app /app/healthcheck.sh
```

Spring graceful 20초·Compose 종료 유예 30초 안의 종료와 재기동 후 health를 확인했고, 운영 DB 데이터/DDL·dev/test V2·기존 서비스 ID/시작 시각/재시작 횟수 보존을 대조했습니다. 앱 시작 시각은 `2026-12-07T15:41:30.362301792Z`에서 `2026-12-07T15:44:18.627346718Z`로 바뀌었습니다. UTC 12월 7일은 KST 12월 8일에 해당합니다. 이 검증은 요청 처리 중 무중단이나 지속 부하 안전성을 보장하지 않습니다.

실패하면 새 트래픽을 연결하지 않고 앱 로그의 안전한 원인과 image ID/설정·DB 상태를 확인합니다. 최초 배포라 직전 호환 이미지가 없으면 앱만 `stop --timeout 30 app`으로 중단합니다. 이후 교체에서는 보존한 직전 이미지/호환 설정으로 앱만 되돌린 뒤 같은 검사를 반복합니다. `down -v`·전역 prune·DB 초기화·기존 서비스 재시작은 복구 절차가 아닙니다. DB DDL 복구는 별도이며 앱 이미지 교체로 롤백되지 않습니다.

## 실제 검증 기록

| 구분 | 현재 결과 |
| --- | --- |
| 새 기본 test/build | Windows/Java 21, `gradlew.bat :apps:server:test build --rerun-tasks --no-daemon --console=plain` exit 0. 기본 136개·실패/오류/건너뜀 0. `test-build-summary.json`, `test-build.log` |
| 최종 ARM64 이미지/격리 양성 HTTP | 같은 image ID의 TLS/V6 격리 DB에서 14개 검사·exit 0. 202 접수·200 replay·409 충돌·200 중복·안전 조회·DB/응답 마스킹·로그 비밀 비노출 확인. 이벤트 2·이력 3·지문 1/count 2·WAITING job 1, 분석 시도/결과·액션·알림·결정 감사 0. `qa-http-checks.json`, `qa-container.log`, V1~V6 관리 실행은 `qa-migration.log` |
| 독립 격리 HTTP | 검증 담당이 같은 이미지/JAR로 별도 시나리오 19개 검사·exit 0. 동일 replay 200·비밀값만 다른 본문 409·새 ID 중복 200·안전 조회와 정확한 증가분을 직접 확인. 두 시나리오 합계 이벤트 4·이력 6·지문 2·WAITING job 2, 후속 시도/결과·액션·알림·감사 0. 독립 `build/verification/app-deployment-review/qa-positive-checks.json` |
| 운영 앱 시작·읽기 전용 검사 | 앱만 `up --pull never --no-build --wait` exit 0. 같은 image ID/JAR의 실제 앱 27개 검사·exit 0. readiness/liveness 200·health 스크립트·운영자 빈 목록 200·무인증 GET/POST 401·결정 off 403·업무 health/관리 env 404·격리/자원/비밀·4개 false 확인. 기존 5개 서비스와 운영 13테이블 기준선 불변. 운영 출처/이벤트 쓰기 없음. `deploy.log`, `production-checks.json`, `production-container.log` |
| 앱만 graceful 재시작·기준선 보존 | 앱 컨테이너/image ID 유지·시작 시각 변경·graceful 종료·재기동 healthy 확인. 재시작 뒤 위 운영 27개 검사도 exit 0. 운영 13테이블 데이터/DDL·기존 5개 서비스 기준선 불변, 운영 DB 재시작 없음. `app-restart.log`, `restart-checks.json`, `post-restart-checks.json` |
| 독립 운영 재시작 전/후 검사 | 각각 31개 검사·exit 0. 앱 `aegis_prod` 세션의 `TLS_AES_256_GCM_SHA384`·JAR/image ID·비밀 권한/토큰 해시 일치·운영 13테이블/기존 5개 서비스 보존을 직접 확인. 앱 재시작 뒤 같은 컨테이너/이미지·새 시작 시각과 health/인증/TLS 회복 확인. 독립 `production-before-restart.json`, `production-after-restart.json` |
| 격리 QA 자원/임시 비밀 정리 | 소유한 QA 앱/DB 컨테이너·볼륨·네트워크·파일/임시 자격 증명·SSH 터널만 제거. 실제 앱/image/release·운영 비밀/토큰·운영 DB 보존. `cleanup.json`, 독립 `cleanup-checks.json` |
| 최종 상태 확인 | 정리 뒤 실제 앱 healthy·운영자 빈 목록 200·운영 13테이블/기존 5개 서비스 불변·배포 Compose 해시 일치 확인, exit 0. `final-checks.json`, `state.json`의 phase=complete |
| 최종 메타데이터/권한 확인 | dev/test 양쪽 Flyway V1/V2 success·호스트 `secrets`/`secrets/production` 디렉터리 0700 재확인, exit 0. `metadata-checks.json` |
| 독립 검증 | 별도 검증 담당이 위 격리 HTTP 19개와 운영 재시작 전/후 각 31개를 직접 실행. 최종 파일 manifest 대조·문서 검사·판정은 독립 `result.json`에 연결 |

실행 명령·종료 코드·비밀 없는 결과와 최종 변경 파일 SHA-256 `implementation-manifest.json`은 Git 제외 `build/verification/app-deployment/`, 독립 증거는 `build/verification/app-deployment-review/`에 보관합니다. 독립 `local-evidence.json`은 기본 테스트 XML 19 suite/136개·JAR 해시와 `931c160` 이후 제품 런타임 변경 부재를 확인합니다. 운영에는 인증된 POST나 출처/이벤트를 쓰지 않았으며 무인증 POST 거절만 확인했습니다. 이번 integrationTest·실제 수집·유료 AI·Slack·공개 경로·GHCR/CD·push는 실행하지 않았습니다.

남은 단계는 운영 출처/키 등록·사다리 수집 활성화와 합성 장애 종단 검증, HTTPS 공개/비공개 ingress·프록시 경계, AI/Slack/결정 기능의 선택 활성화, GHCR/CD·배포 실행기, Task 5b~5c입니다. 키 회전/복구, 데이터 보관·삭제 배치, 백업 암호화·자동 보관/RPO/RTO·호스트 재해복구와 지속 부하·장기 운영은 별도 검증 범위입니다.
