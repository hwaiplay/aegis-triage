# Mac mini 애플리케이션 배포 준비

확인일: 2026년 12월 7일

Java 21 실행 이미지와 운영 프로필·앱 Compose를 준비했습니다. **실제 운영 DB 생성·앱 상시 배포·사다리 수집 활성화·공개 경로 구성은 이 단계의 결과가 아닙니다.** [목표 아키텍처](05-deployment-architecture.md), [기존 DB 운영 기록](07-mac-mini-database.md), [수집기 계약](18-sadari-collector.md)을 함께 확인합니다.

이후 운영 DB 전용 자원·TLS·V1~V6·백업/복원과 실제 적용 상태는 [20 운영 DB 1단계](20-production-database.md)를 따릅니다. 현재 앱 준비 파일의 DB DNS/외부 네트워크/CA 신뢰 경로는 그 전용 운영 자원을 가리킵니다. 아래 검증 기록의 prod 미생성 문구는 이 앱 준비 검증 당시 상태입니다.

2026년 12월 8일 이후 앱의 실제 적용·검증 상태는 [21 앱 실제 배포](21-app-deployment.md)를 따릅니다. 아래 12월 7일 준비/격리 실행 기록은 당시 범위로 보존하며 실제 운영 앱 결과와 구분합니다.

## 배포할 구성

| 파일/대상 | 계약 |
| --- | --- |
| [Dockerfile](../../Dockerfile) | 검증한 앱 JAR와 Task 6b의 `build/maintenance/maintenance.jar`·변경하지 않은 `mysql-driver.jar`를 복사하도록 소스를 준비. 이미지 안에서 Gradle 재빌드 없음. [6b 적용/검증 경계](30-retention-cleanup.md) 확인 |
| [.dockerignore](../../.dockerignore) | 전체 제외 후 Dockerfile·앱 JAR·위 관리/JDBC JAR 정확히 2개·health 스크립트의 정확한 파일 경로만 예외로 지정. 디렉터리 예외 없음. 다른 build 산출물·소스·work·secrets·환경 파일·plain JAR 제외 |
| 기반 이미지 | `eclipse-temurin:21-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443`. 공식 manifest의 linux/arm64·linux/amd64 확인. 이 앱 이미지의 두 플랫폼 게시를 완료했다는 뜻은 아님 |
| [compose.app.yml](../../compose.app.yml) | 별도 프로젝트 `aegis-triage-app`, 외부 운영 네트워크 `aegis-triage-prod-infra`, `127.0.0.1:18080 → 8080` |
| 실행 권한/자원 | UID/GID 10001, read-only rootfs, capabilities 전체 제거, no-new-privileges, init, 임시 `/tmp` 64 MiB, 메모리 640 MiB·CPU 1·PID 128, Tomcat 스레드 최대 32·최소 2, 로그 10 MiB × 3 |
| 종료/장애 | Spring graceful 20초·Compose 종료 유예 30초, `unless-stopped`. unhealthy를 이유로 별도 자동 재시작/재전송하는 기능은 없음 |
| 비밀 | 호스트의 `secrets/app-prod.env`를 raw env_file로 주입. 디렉터리 0700·파일 0600, Git/이미지 제외. Docker 관리자 권한자는 환경을 읽을 수 있으므로 호스트·Docker 접근도 제한 |
| TLS 신뢰 파일 | `secrets/production/mysql-truststore.p12`를 `/run/secrets/mysql-truststore.p12`로 읽기 전용 마운트. 서버 CA 공개 인증서만 포함, 개인키 없음 |

640 MiB는 초기 실행 제한이며 운영 처리량 보장이 아닙니다. 12월 7일 읽기 전용 점검에서 Mac mini 16 GiB·Docker VM 약 7.75 GiB·ARM64·Docker 29.8.0·Compose v5.5.1·18080 미사용을 확인했습니다. 기존 서비스와 DB를 함께 관찰하며 실제 배포 직전에 다시 확인합니다. 파일 준비만으로 지속 부하·OOM 안전성을 보장하지 않습니다.

## 프로필·헬스·부작용 경계

- 기존 기본 `local`은 DB 없이 `127.0.0.1:8080`, 기존 `db`는 필수 DB/운영자/HMAC 설정을 유지합니다.
- `prod` 그룹이 `db`를 포함합니다. `local,prod`도 기존 `local,db` 금지 조건에 의해 시작을 거부합니다. 컨테이너 내부 업무 서버만 `0.0.0.0:8080`으로 바꾸고 OSIV=false·ddl-auto=validate·UTC는 유지합니다.
- Spring Boot 4.1.1 BOM의 Actuator를 사용합니다. 기본 프로필에서는 endpoint access=none, JMX 전체 미노출입니다. prod에서 health의 읽기만 허용하고 상세·컴포넌트·discovery는 노출하지 않습니다.
- 관리 HTTP는 **컨테이너 내부 `127.0.0.1:8081`**입니다. 호스트/외부 네트워크에 게시하지 않습니다. readiness는 `readinessState,db`, liveness는 `livenessState`만 검사합니다. LLM·Slack 호출은 health에서 하지 않습니다.
- Connector/J 연결 2초·소켓 읽기 3초 상한을 prod에 적용합니다. Hikari 획득 제한 10초와 별개이며 DB health의 기존 연결 검사가 네트워크 단절 때 무한 대기하지 않게 합니다. HTTP health 스크립트도 별도 연결/전체 시간 상한을 둡니다.
- [healthcheck](../../deploy/healthcheck.sh)는 관리 readiness 200과 **실제 업무 포트의 무인증 GET `/api/v1/triage/events` 401**을 함께 요구합니다. 별도 관리 포트만 살아 있는 잘못된 성공을 방지합니다. 응답 본문·인증 정보는 출력하지 않습니다.
- 준비용 Compose는 AI·승인 대기·Slack·사람의 결정 플래그 4개를 **false로 고정**합니다. env_file에 true가 있어도 켜지지 않습니다. 실제 활성화는 검증 후 별도 변경으로 진행하며 키를 파일에 추가하는 것만으로 동작을 켜지 않습니다.

## 운영 DB 준비 순서

기존 개발/테스트 `aegis_triage_dev`·`aegis_triage_test`는 V2까지입니다. 별도 `aegis_triage_prod`·`aegis_prod`·`aegis_prod_migrator`의 생성/검증 상태는 [20 기록](20-production-database.md)을 따릅니다. 개발/테스트 연결값·계정을 복사하거나 기존 DB에 앱을 임의로 연결하지 않습니다. 기능이 꺼져도 JPA 전체 매핑 검증 때문에 운영 스키마에는 **V1~V6의 업무 테이블 12개**가 필요합니다. Flyway 이력은 별도입니다.

1. 별도 운영 스키마와 두 계정의 존재/충돌·백업/복원·접근 범위를 확인합니다. 운영 DB의 물리 격리 수준과 서버 인증서 SAN을 확정합니다. 기존 사다리 DB나 개발/테스트 MySQL의 인증서·전역 설정을 이 절차로 교체/재시작하지 않습니다.
2. 관리자가 신규 `aegis_triage_prod`를 InnoDB·utf8mb4·대문자 물리 이름·UTC·DATETIME(6) 기준으로 준비합니다. 두 계정은 전용 비밀로 생성하고 TLS 연결을 요구합니다. migrator는 자기 스키마 변경에 필요한 DDL/DML만, runtime은 다음 표의 DML만 허용합니다. 생성 SQL에 실제 비밀번호를 넣어 Git/로그에 남기지 않습니다.
3. SAN과 JDBC 호스트가 일치하는 MySQL 서버 인증서·신뢰 CA를 준비합니다. prod Hikari는 `sslMode=VERIFY_IDENTITY`, PKCS12 전용 파일, `fallbackToSystemTrustStore=false`를 전달합니다. `AEGIS_DB_TRUSTSTORE_PASSWORD` 누락/공백은 시작을 거부합니다. `DISABLED`·`REQUIRED`·`VERIFY_CA`로 낮춰 기동하지 않습니다. 실제 인증서/권한 확인 전에는 기존 MySQL에 prod 앱을 기동하지 않습니다.
4. 별도 관리 환경의 JDK 21·Gradle Wrapper로 `dbMigrate`, 이어 `dbValidate`를 실행합니다. `AEGIS_MIGRATION_DB_URL/USERNAME/PASSWORD`만 관리 프로세스에 주입하고 비밀번호를 명령 인자·URL에 넣지 않습니다. JDBC URL에도 `sslMode=VERIFY_IDENTITY`, 전용 `trustCertificateKeyStoreUrl`·PKCS12·fallback=false를 지정합니다. 신뢰 파일 경로/호스트는 관리 프로세스에서 접근 가능하고 SAN과 일치해야 합니다. SSH 터널의 127.0.0.1이 인증서 SAN에 없으면 호스트 검증을 끄지 말고 인증서와 접근 경로부터 정리합니다.
5. 마이그레이션은 공개 CA 인증서만 담은 passwordless PKCS12를 쓸 수 있습니다. Java keytool의 `keystore.pkcs12.certProtectionAlgorithm=NONE`·`keystore.pkcs12.macAlgorithm=NONE`으로 생성하고 개인키가 없음을 확인합니다. CA 파일은 신뢰 기준이므로 운영자만 수정하고 컨테이너 UID가 읽을 수 있게 합니다. 파일형 Compose secret의 uid/mode 변경을 보장한다고 가정하지 않습니다. 디렉터리 접근은 제한하고 공개 CA 파일만 0444 읽기를 허용할 수 있습니다. 서버 개인키·계정 비밀에는 이 권한을 적용하지 않습니다.
6. Flyway V1~V6 모두 success·validate 성공, 업무 테이블 12개·165개 컬럼·FK/인덱스/CHECK를 실제 메타데이터와 대조합니다. runtime에서 조회/접수 가능, DDL/DELETE·이력/고정 제안 변경·다른 DB 접근 거부를 합성 데이터로 확인합니다. 기존 V1~V6 파일을 수정/재적용하거나 임의 baseline하지 않습니다.

런타임 권한의 기준은 검증에 쓰는 [runtime-grants.sql](../../.github/mysql/runtime-grants.sql)의 **테이블·컬럼별 허용 목록**입니다. 실제 적용 전 해당 파일을 관리 임시 파일로 렌더링해 DB명은 `aegis_triage_prod`, 계정은 `aegis_prod`로만 치환하고 차이를 검토합니다. CI의 계정·비밀번호·테스트 스키마명은 운영에 사용하지 않습니다.

| 대상 | runtime 허용 |
| --- | --- |
| 출처·이벤트·지문·분석 작업·시도·예산 | SELECT/INSERT/UPDATE |
| 상태 이력·분석 결과·결정 감사 | SELECT/INSERT |
| 액션·알림 | SELECT/INSERT + 위 기준 파일의 명시된 컬럼 UPDATE만 |
| 알림 gate | SELECT/UPDATE |
| 공통 금지 | DDL·DELETE·다른 DB 접근·상태/결정 감사 수정·고정 액션 snapshot/hash 변경 |

서버 이미지에는 migrator 계정·root 설정·Flyway 자동 실행을 넣지 않습니다. MySQL DDL 실패는 앱 이미지를 되돌려도 취소되지 않습니다. 실제 메타데이터와 Flyway 이력을 확인해 전진 복구하며 테이블/볼륨 삭제로 해결하지 않습니다. 백업과 복원을 검증하기 전 운영 DB 준비 완료로 판정하지 않습니다.

## 설정·빌드·시작 확인

1. [app-prod.env.example](../../deploy/app-prod.env.example)을 호스트의 비공개 `secrets/app-prod.env`에 복사하고 placeholder를 전부 교체합니다. 키를 출력하거나 파일을 무조건 source하지 않습니다. JDBC URL에는 비밀번호를 넣지 않고 전용 prod 스키마를 지정합니다. 출처/웹훅 키 등록은 별도 절차입니다.
2. [.env.app.example](../../.env.app.example)을 참고해 검증된 이미지의 불변 태그/다이제스트를 `AEGIS_APP_IMAGE`로 지정합니다. build 명령은 프로젝트 루트에서 실행하며 bootJar의 SHA-256·검증 대상 커밋/변경 manifest를 기록합니다. 이 JAR 파일명이 바뀌면 Dockerfile·.dockerignore·문서도 함께 바꿉니다.

```sh
bash ./gradlew :apps:server:test :apps:server:build
# 별도 격리 MySQL integrationTest 성공과 검증 대상 JAR 해시를 확인한 뒤 실행
docker build --tag aegis-triage:VERIFIED_COMMIT_SHA .
```

3. 대상 호스트에서 loopback 포트·전용 네트워크·TLS 신뢰 파일·prod DB V6·runtime 권한·충분한 디스크/메모리를 다시 확인합니다. 환경 파일을 **출력하지 않는** `config --quiet`로 구성 오류를 확인합니다. 다음은 실제 배포 승인 후의 명령 예시이며 이번 작업의 운영 적용 기록이 아닙니다.

```sh
docker compose --env-file .env.app -f compose.app.yml config --quiet
docker compose --env-file .env.app -f compose.app.yml up -d --wait --wait-timeout 120 app
docker compose --env-file .env.app -f compose.app.yml ps
docker compose --env-file .env.app -f compose.app.yml exec -T app /app/healthcheck.sh
curl --silent --output /dev/null --write-out '%{http_code}\n' http://127.0.0.1:18080/api/v1/triage/events
```

마지막 요청은 무인증 **401**이어야 합니다. 정상 readiness/liveness는 컨테이너 안에서 상태만 응답하며 DB 중단 시 readiness 503, liveness는 독립이어야 합니다. 업무 포트의 `/actuator/**`와 관리 포트의 env/configprops 등은 열리지 않아야 합니다. 컨테이너 UID·read-only·포트·mount·자원 제한과 민감정보 없는 로그를 확인합니다.

## 중단·복구와 이후 단계

배포 전 정상 이미지 다이제스트와 비밀 설정 버전·DB 적용 상태를 보존합니다. 시작 확인이 실패하면 새 이미지/설정과 Flyway 상태를 확인한 뒤 직전 호환 이미지로 **앱 서비스만** 교체합니다. 신규 최초 배포에 직전 이미지가 없으면 앱을 중단하고 원인을 해결합니다. `down -v`, DB 삭제·재초기화는 사용하지 않습니다. 이미 저장/호출한 작업·UNKNOWN 외부 결과를 재실행하는 복구 명령도 만들지 않습니다.

앱이 정상 시작된 뒤에도 수집기는 꺼진 상태입니다. 이후 운영 출처/키 해시 등록과 키 전달, 수신 경로의 HTTPS·메서드/경로 제한, 사다리 배포의 별도 승인, 합성 장애 종단 검증, AI/Slack/결정 기능의 선택 활성화를 순서대로 진행합니다. 사다리 master push는 운영 자동 배포를 유발하므로 로컬 커밋과 구분합니다. GHCR 게시·전용 실행기·CD·공개 Tunnel/Serve·Task 5b~5c는 이 준비 파일에 포함하지 않습니다.

## 검증 기록

구현자 자체 검사에서 `:apps:server:test :apps:server:build --rerun-tasks`를 직접 실행해 기본 테스트 **136개·19개 suite, 실패/오류/건너뜀 0, exit 0**을 확인했습니다. 추가 4개는 prod→db 포함·기존 인증 필수·local 혼합 거부·truststore 필수·설치된 Connector/J의 TLS Properties 우선순위와 시간 상한을 확인합니다. 기존 local 시작 테스트에는 health endpoint 미등록도 확인했습니다. 최종 bootJar SHA-256은 `0b3ef9f49c46cd709e24208f39c80ac962db82fdf474dd3d84e628efcc57af16`입니다. 실패한 최초 검사와 수정 후 실행은 `build/verification/deployment/test-build-final.log` 등에 남겼습니다.

진행 담당은 별도 일회용 TLS MySQL에서 V1~V6 migrate/validate와 **MySQL 통합 테스트 85개·7개 suite, 실패/오류/건너뜀 0, exit 0**을 확인했습니다. 실제 메타데이터의 업무 테이블 12개·165개 컬럼과 별도 Flyway 이력 1개·V1~V6 success를 확인했으며 영구 dev/test/prod 적용 결과로 확대하지 않습니다. 명령·환경·결과는 `build/verification/deployment/migrate.log`, `integration.log`, `integration-summary.json`, `schema-metadata.json`에 남겼습니다.

독립 검증자는 기본 test/build를 직접 다시 실행해 **136개·19개 suite, 실패/오류/건너뜀 0, exit 0**을 확인했습니다. 진행 담당과 독립 검증자가 각각 최종 ARM64 이미지의 정상/장애 검사 22개·시작 거부 9개·기본 local 검사 2개를 실행해 모두 통과했습니다.

| 직접 확인한 경계 | 결과 |
| --- | --- |
| 이미지/업무/관리 HTTP | 실행 JAR의 위 해시 일치. readiness/liveness 상태 전용 200, 무인증 업무 API 401, 업무 포트의 health와 관리 env 404 |
| 런타임 격리 | UID 10001·read-only rootfs·capabilities 제거·no-new-privileges·메모리/CPU/PID/로그 제한·loopback 업무 포트만 게시·전용 네트워크 확인. `/app` 쓰기 거부·`/tmp` 쓰기 허용 |
| 비밀/부작용 | env_file의 true에도 후속 기능 4개 false 유지. `.p12` 경로의 신뢰 파일 읽기 전용, Docker socket/DB 볼륨 미마운트. 합성 비밀이 로그에 남지 않음 |
| DB 중단/회복 | DB pause 때 readiness 503·liveness 200·health 스크립트 실패, 회복 뒤 readiness 200. 실제 LLM/Slack 호출 없음 |
| 시작 거부 | DB URL/비밀번호·운영자/HMAC·truststore 비밀번호/파일 누락, local/prod 혼합, 존재하지 않는 스키마, 인증서 SAN과 다른 DB 호스트 모두 거부. 잘못된 호스트는 SAN identity 검증 실패임을 별도로 확인 |
| 기본 local | DB 없이 실제 컨테이너 시작, health 404 유지 |

초기 컨테이너 검사에서 secret 단축 표기가 `/run/secrets/mysql-truststore`로 마운트되어 설정의 `.p12` 경로와 어긋난 실패를 발견했습니다. Compose의 명시적 `target: mysql-truststore.p12`로 수정한 뒤 컨테이너를 재생성해 위 검사를 통과했습니다. 독립 실행/마운트 검사와 결과는 `build/verification/deployment-review/`의 `test-build-summary.json`, `container-checks.json`, `negative-checks.json`, `local-checks.json`, `runtime-mount-summary.json` 등에 남겼습니다. 진행 담당의 대응 기록은 `build/verification/deployment/`에 있습니다.

검증 기준은 `81e2e90fff0ccfa948b7da0c7e3cdfe4389ad6dd`와 배포 준비 변경 22개 파일입니다. 최종 문서 반영 뒤 파일별 SHA-256 manifest를 `build/verification/deployment/implementation-manifest.json`에 생성하고 그 해시로 인계 대상을 식별합니다. 문서 기록 변경을 제품 실행 변경으로 취급하거나, 이전 manifest의 승인을 변경된 파일에 그대로 사용하지 않습니다.

검증용 컨테이너·네트워크·앱 이미지·원격 TLS/비밀 환경 임시 파일·SSH 터널을 정리했습니다. 기존 사다리 앱/MySQL과 이지스 영구 MySQL은 실행 상태와 최초 시작 시각을 유지했고, 영구 dev/test는 V2 그대로이며 prod 스키마는 없습니다. 실제 운영 DB 생성·운영 배포·push·실제 모델 과금·사다리 실트래픽·백업/복원·지속 부하·AMD64 앱 실행은 수행하지 않았습니다.

설정 방식의 참고는 [Spring Boot Actuator](https://docs.spring.io/spring-boot/4.1/reference/actuator/endpoints.html), [Connector/J TLS](https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-security.html), [Compose 서비스](https://docs.docker.com/reference/compose-file/services/)입니다. 문서는 현재 패치 버전으로 바뀔 수 있으므로 프로젝트의 Boot 4.1.1·Connector/J 실제 의존성과 실행 결과를 우선합니다.
