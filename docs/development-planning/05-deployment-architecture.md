# 사다리 구조를 기준으로 한 배포 가이드

무료 폴백·Slack 운영 선택과 별도 override의 실제 적용/검증은 [23 운영 Slack](23-operational-slack.md)을 따릅니다. 아래 21/22 단계의 기능 off 기록과 구분하며 공개 ingress나 자동 배포를 의미하지 않습니다.

기준일: 2026년 12월 5일
상태: 목표 배포 구조와 이후 구현 가이드. 2026년 12월 7일 Java 21 실행 이미지·앱 Compose·prod/TLS·내부 health의 [배포 준비](19-app-deployment.md)를 추가했습니다. 2026년 12월 8일 기능 4개 off의 loopback 앱을 배포했고 실제 검증은 [21 기록](21-app-deployment.md)을 따릅니다. 이후 사다리 운영 수집의 전용 키·Tailnet HTTPS·수동 배포와 실제 검증은 [22 기록](22-sadari-live-intake.md)을 따릅니다. 이미지 게시/CD·공개 경로는 미구성입니다. 영구 개발/테스트 DB의 V2 적용은 [DB 운영 기록](07-mac-mini-database.md), 검증 CI 성공은 [실행 기록](12-ai-verification.md#원격-ci-최초-검증-기록)을 따릅니다.

운영 DB의 별도 Compose·TLS·V1~V6·최소 권한·수동 백업/격리 복원 준비와 실제 적용 상태는 [20 운영 DB 1단계](20-production-database.md)를 따릅니다. 이후 앱 준비 파일은 운영 전용 DB DNS·네트워크·CA 경로를 사용하며 개발/테스트 인프라와 연결하지 않습니다.

## 목적과 적용 범위

사다리와 같은 Mac mini 단일 호스트에서 Docker Compose로 애플리케이션과 인프라를 운영하고, GitHub Actions·GHCR·Mac mini 자체 실행기로 배포하는 구조를 채택합니다. 공개 웹훅은 Cloudflare Tunnel, 비공개 운영 접근은 Tailscale을 사용하는 경로로 설계합니다.

동일한 구조를 쓴다는 것은 사다리의 컨테이너·DB·사용자·키·볼륨·포트·배포 디렉터리를 그대로 쓰는 의미가 아닙니다. 같은 물리 호스트를 배정하더라도 aegis-triage 전용 자원과 권한으로 분리합니다. 개발/테스트 DB의 Mac mini 배정·13306 loopback 포트·MySQL 8.4.11 다이제스트와 제한은 확인했습니다. 앱은 loopback 18080에 배포했으며, 운영 MySQL/TLS/수동 백업은 20 기록의 범위에서 확인했으며 공개 도메인·키 전달/회전·공개 네트워크 접근은 도입 전에 검증합니다. 웹훅 API Key와 조회 인증은 Task 2b, 사람의 결정 권한은 Task 5a에서 구현했습니다.

기능 요구사항은 [SPEC](../../SPEC.md), 안전·비용·승인 정책은 [POLICY](../../POLICY.md), 설치·구현 상태는 [기술 스택](01-tech-stack.md)을 따릅니다. apps/server는 local/db 분리·Task 2a 영속성·Task 2b 인증/마스킹/접수·조회·전송 멱등성·Task 2c fp1/V2/600초 중복 집계를 완료했고 이후 Task 3a 근거 보존을 추가했습니다. Task 2c 당시 기본 테스트 26개·실제 MySQL 통합 테스트 32개·build 결과는 [Task 2c 기록](10-task-2c-fingerprint.md), 현재 범위는 기술 스택과 [Task 3c 기록](14-task-3c-analysis.md)을 따릅니다. Task 3c는 OpenAI 호출·비용/시도 예약·결과 확정을 연결하며 기본 비활성입니다. 고정 승인 대기 인계는 기본 비활성인 [Task 4a](15-task-4a-approval.md)를 따릅니다. Slack Incoming Webhook 전달의 V5·기본 비활성·격리/실연결 검증 범위는 [Task 4b](16-task-4b-slack.md)를 따릅니다. 사람의 결정은 [Task 5a](17-task-5a-decisions.md)를 따릅니다. 사다리 송신 코드와 앱 Docker/prod 준비는 [수집기](18-sadari-collector.md)·[배포 준비](19-app-deployment.md)를 따릅니다. 실제 외부 실행·이미지 게시/CD는 미구현/미검증이며 loopback 앱 최초 적용은 21 기록, 사다리 운영 수집 연결은 [22 기록](22-sadari-live-intake.md)의 범위를 따릅니다. 검증 CI의 작성·실행 상태는 [검증 가이드](12-ai-verification.md)를 따릅니다.

## 사다리에서 확인한 기준

이번 작업은 로컬 sadari 저장소의 아래 파일을 읽어 구조를 확인했습니다. 비밀 환경 파일은 읽거나 복사하지 않았습니다. 초기 가이드 작성 때 Mac mini 실행 상태·Cloudflare/Tailscale 관리 설정·최근 Actions 실행은 원격 재검증하지 않았습니다. 12월 6일 DB 생성 작업의 호스트/Docker 확인은 별도 DB 운영 기록에 남겼으며 Tunnel/Serve·Actions 설정은 변경하지 않았습니다.

| 근거 파일: sadari 저장소 루트 기준 | 확인한 내용 |
| --- | --- |
| docker-compose.yml | 앱 Compose와 외부 인프라 네트워크 분리, 호스트 loopback 포트 게시, 환경 파일 주입, 업로드 바인드 마운트, 로그 회전 |
| Dockerfile | Java 17·WAR·프론트 빌드, CI 산출물만 복사하는 ci-runtime 대상 |
| .github/workflows/ci-cd.yml | GitHub 제공 실행기에서 검증/이미지 게시, GHCR, AMD64/ARM64 이미지, Mac mini ARM64 자체 실행기, 기본 브랜치 제한, HTTP 확인 실패 시 직전 이미지 복구 |
| docs/github-actions-deployment.md | Docker Desktop·Compose v2, 별도 MySQL/Redis 인프라, 비밀 파일, Tailscale 접근, 배포·복구 절차 |
| docs/portfolio/deployment-quality.md | 이전 배포 성공 기록과 로컬 파이프라인 변경의 원격 미검증 상태 구분 |

사다리 배포 문서는 Tailnet 중심으로 기술되어 있고 일부 설정 설명에 Cloudflare 접속을 포함합니다. 저장소만으로 현재 공개 Tunnel 설정을 단정하지 않습니다. 이 가이드의 Cloudflare 공개 수신 경로는 aegis-triage의 목표 구성으로 구분합니다. 사다리 로컬 CI 변경이 현재 운영에 그대로 반영됐다고 가정하지 않습니다.

## 목표 구성

```mermaid
flowchart LR
    W["외부 웹훅"] --> CF["Cloudflare Tunnel"]
    O["운영자"] --> TS["Tailscale Serve"]
    subgraph MAC["Mac mini · 목표 구성"]
        PORT["호스트 loopback 앱 포트"]
        APP["Spring Boot · Java 21"]
        DB[("전용 MySQL")]
        R[("Redis · 도입 시")]
        RUN["전용 자체 실행기"]
        CF --> PORT
        TS --> PORT
        PORT --> APP
        APP --> DB
        APP -.-> R
        RUN -.-> APP
    end
    APP --> AI["OpenAI Responses · 선택 활성화"]
    APP --> SL["Slack Incoming Webhook · 기본 비활성"]
    GH["GitHub Actions"] -.-> REG["GHCR"]
    REG -.-> RUN
```

실선은 요청·데이터 흐름, 점선은 배포 또는 선택 구성입니다. Tunnel 커넥터는 호스트 서비스로 실행하는 배치를 기준으로 합니다. Tailscale·Docker도 호스트의 운영 서비스입니다. 그림에 앱과 DB를 배치했다고 설치된 상태를 뜻하지 않습니다.

| 구성 | 목표와 책임 | 현재 상태 |
| --- | --- | --- |
| Mac mini | 앱·전용 DB·배포 실행기를 한 호스트에서 운영 | DB 배정·가용 자원 확인, 앱 실제 적용/검증은 [21 기록](21-app-deployment.md), 실행기는 미등록 |
| Docker Desktop·Compose | 앱과 인프라 수명주기 분리 | 실제 Compose v5.5.1로 전용 개발/테스트 DB 구성. 앱 Compose 준비와 실행 검증 범위는 [19 기록](19-app-deployment.md) |
| 애플리케이션 | Java 21·Spring Boot 4.1.1 실행 JAR, apps/server | Task 5a까지의 구현/검증은 각 기록 기준. Java 21 이미지·prod/TLS·내부 health, 기능 4개 off의 loopback 운영 앱 배포. 실제 검증은 [21 기록](21-app-deployment.md) |
| MySQL | 전용 스키마·DML 계정·마이그레이션 계정·영속 볼륨 | 개발/테스트 8.4.11·V2는 4개/51컬럼. 별도 운영 V6는 12개/165컬럼·최소 권한/TLS·수동 백업/격리 복원 확인, [20 검증 범위](20-production-database.md). Flyway 관리 테이블은 별도 |
| Redis | 캐시·쿨다운 보조 수단 등이 필요해질 때 전용 인스턴스 검토 | 의존성/연동 미도입, 도입 시점 미정 |
| Cloudflare Tunnel | 공개 HTTPS 웹훅을 호스트 loopback으로 전달 | 도메인·터널·경로 미구성 |
| Tailscale Serve | Tailnet 안의 운영 접근 | 수집용 HTTPS 8443·웹훅 prefix와 하위 경로의 별도 인증·기존 TCP 전달 보존/실제 검증은 [22 기록](22-sadari-live-intake.md). 공개 Funnel 미사용 |
| GitHub Actions·GHCR | 검증 산출물 이미지화·게시 | verify.yml의 main push 최초 검증 성공. 배포 워크플로/GHCR 이미지·게시 권한은 미구성 |
| Mac mini 자체 실행기 | 검증된 이미지를 내려받아 앱만 교체 | 전용 실행기·라벨·환경 미등록 |

이 구성은 단일 호스트 장애·정전·Docker Desktop 중단 시 함께 영향을 받습니다. 고가용성·무중단 배포를 보장하지 않습니다. JVM·DB·Docker VM·실행기·기존 서비스의 메모리와 디스크를 함께 측정한 뒤 한도를 정합니다.

## 자원과 네트워크 분리

아래는 목표 구성입니다. DB 부분은 [07](07-mac-mini-database.md)·[20](20-production-database.md), 앱의 실제 적용/검증은 [21](21-app-deployment.md)을 따릅니다. 공개 경로/실행기 부분은 목표 예시입니다.

| 대상 | aegis-triage 전용 예시 | 분리 기준 |
| --- | --- | --- |
| 호스트 배포 루트 | ~/aegis-triage — DB 및 앱 전용 루트 | 사다리 디렉터리·secrets·업로드 폴더 참조 금지 |
| Compose 프로젝트 | 앱 aegis-triage-app / 개발·테스트 aegis-triage-infra / 운영 aegis-triage-prod-infra | 앱 교체가 DB·다른 프로젝트를 재생성하지 않게 분리 |
| Docker 네트워크 | 개발·테스트 aegis-triage-infra / 운영 aegis-triage-prod-infra | 운영 앱은 운영 네트워크만 연결. 사다리 외부 네트워크 재사용 금지 |
| MySQL 서비스·볼륨 | 개발·테스트 aegis-triage-mysql-data / 운영 aegis-triage-prod-mysql-data | 전용 DB·계정·백업, 볼륨의 실명/소유 프로젝트와 [20 적용 상태](20-production-database.md) 확인 |
| 호스트 앱 포트 | 127.0.0.1:18080 → 컨테이너 8080 | 실제 게시/검증은 21 기록. 기존 포트와 충돌 여부 재확인 |
| DB 관리 포트 | 개발·테스트 127.0.0.1:13306 / 운영 127.0.0.1:13307 | SSH 터널 관리, 직접 Tailnet/인터넷 게시 없음 |
| GitHub Environment·실행기 라벨 | aegis-triage-production / aegis-triage-prod | 사다리 실행기 자격 증명·라벨·비밀 환경 재사용 금지 |

앱은 Docker DNS의 전용 서비스 이름과 컨테이너 포트로 MySQL에 연결합니다. 컨테이너 안의 localhost나 호스트 관리용 포트를 DB 주소로 사용하지 않습니다. MySQL 버전은 사다리의 8.4 계열을 참고하되 이 프로젝트의 드라이버·명명·스키마·UTC 왕복을 검증한 태그/다이제스트로 확정합니다. 기존 사다리 MySQL 업그레이드·전역 설정 변경을 포함하지 않습니다.

Redis를 도입하더라도 전용 인증·볼륨·네트워크 범위를 설계하며, DB의 영속 중복/승인 기록을 캐시로 대체하지 않습니다. 기존 사다리 Redis를 초기 필수 조건으로 넣지 않습니다.

호스트 포트를 loopback에만 게시하는 방식은 [Docker 포트 게시 문서](https://docs.docker.com/engine/network/port-publishing/)를 따릅니다. 같은 호스트 프로세스·같은 네트워크 컨테이너에 대한 접근 통제를 이것만으로 해결했다고 보지 않습니다.

## 애플리케이션 설정

### 현재 프로필과 컨테이너의 차이

현재 기본 local은 DB 없이 127.0.0.1:8080에서 실행하고, db는 AEGIS_DB_* 연결값과 Task 2b의 운영자 토큰 해시/본문 HMAC 설정을 요구합니다. 두 프로필은 함께 활성화하지 않습니다. 필수 인증 설정은 [Task 2b](09-task-2b-intake.md#인증과-필수-설정)를 따릅니다. 배포 준비의 prod 그룹은 db를 포함하며 local 혼합을 거부하고 DB TLS 신뢰 설정을 추가로 요구합니다. 상세 계약은 [19 기록](19-app-deployment.md)을 따릅니다.

prod의 컨테이너 내부 앱은 0.0.0.0:8080에서 수신하고 호스트 게시 주소는 127.0.0.1:18080으로 제한합니다. 관리 health는 컨테이너 loopback 8081만 사용합니다. 기본 local/db 주소는 유지합니다. 준비용 Compose에서는 AI·승인 대기·Slack·결정 기능을 false로 고정하며 실제 활성화와 공개 경로는 별도입니다.

최초 격리된 시작 확인에는 local을 사용할 수 있지만, 실제 웹훅·분석·승인 운영에는 영속 DB가 필수입니다. 운영 프로필을 추가할 때 현재 db 연결 계약을 명시적으로 포함하거나 계승하고 DataSource 제외가 섞이지 않게 합니다. 인증·마스킹·DB·예산·승인 게이트를 구현하기 전 실제 이벤트를 받는 공개 경로를 열지 않습니다.

### 설정과 비밀 관리

| 분류 | 항목 | 적용 기준 |
| --- | --- | --- |
| 기존 필수 DB 설정 | AEGIS_DB_URL, AEGIS_DB_USERNAME, AEGIS_DB_PASSWORD | db 프로필의 실제 키 유지. 전용 호스트 비밀 파일에서 주입, 값 출력 금지 |
| 기존 Spring 포트 설정 | SERVER_PORT | 컨테이너 8080과 포트 매핑을 맞춤 |
| 컨테이너 설정 계약 | SPRING_PROFILES_ACTIVE=prod | Compose에서 prod→db 그룹 적용, local 혼합 금지, 내부 업무/관리 주소 분리 |
| 현재 배포 파일 설정 | AEGIS_APP_IMAGE, secrets/app-prod.env, secrets/production/mysql-truststore.p12 | [19 기록](19-app-deployment.md)의 정확한 파일/이미지/포트 계약 사용. 기존 APP_IMAGE 등의 목표 예시를 실제 키로 혼용하지 않음 |
| 배포 비밀 | GHCR 읽기 인증, Tunnel 자격 증명 | 최소 권한, 제한 파일 또는 GitHub Environment Secret. 평문 저장소/이미지/아티팩트 금지 |
| 현재 수신/조회 인증 | 출처별 Webhook API Key·운영자 Bearer 해시·본문 HMAC 키/버전 | Task 2b의 인증/필수 설정 유지. 수집 키는 출처에 해시로 등록하며 본문 HMAC은 전송 동일성 검사용. 조회용 운영자 비밀의 적용/검증은 21 기록. 실제 수집 키 등록/전달/회전은 미검증 |
| 기능 도입 시 비밀 | LLM·Slack·승인 권한 확장용 자격 증명 | 해당 Task에서 실제 인증/제공자·설정 계약 확정. 미구현 기능의 비밀을 이미 설치한 것으로 가정하지 않음 |
| 향후 서명 도입 시 | 제공자 서명키·알고리즘·서명 시각/재전송 검증 계약 | MVP 필수 설정이 아님. 별도 도입 결정과 인증 조합/회귀 검증 후 적용 |
| 운영 일반 변수 | 공개 도메인·포트·시간/크기/호출/메모리 한도 | 단위·유효값·기본값을 실제 설정과 문서에서 일치시킴 |

호스트 비밀 파일은 운영 계정만 접근하도록 관리하고 이미지 레이어나 CI 로그에 포함하지 않습니다. 환경 파일·인프라 비밀·배포 전후 설정은 버전/접근 권한을 추적하되 원문을 Git에 넣지 않습니다. 자격 증명은 stdin·제한 파일 등으로 전달하고 셸 추적 출력과 전체 compose config 출력을 피합니다. 사다리의 DB_*·Firebase·카카오·JWT 설정을 복사하지 않습니다.

## 공개 수신과 운영 접근

Cloudflare Tunnel은 외부에서 Mac mini에 직접 인바운드 포트를 여는 대신 커넥터가 Cloudflare로 연결하는 구조입니다. 공개 호스트를 loopback 앱 포트에 연결하되, webhook POST /api/v1/triage/events에 필요한 경로만 허용하고 나머지는 기본 거절하는 계획입니다. MVP는 출처별 X-Aegis-Webhook-Key·출처 활성/범위·전송 멱등성을 기준으로 TLS·본문/시간 상한·프록시 신뢰 범위를 검증합니다. [Cloudflare Tunnel 구조](https://developers.cloudflare.com/tunnel/concepts/)

제공자 서명 인증은 MVP에 도입하지 않습니다. 향후 도입 시에만 원본 바이트·알고리즘/키·서명 시각/재전송 허용 구간·요청 연결/순서 역전과 기존 인증의 조합 계약을 확정·검증합니다. 검증 실패를 다른 인증 방식으로 우회 수락하지 않으며 원본은 제한 메모리에서만 처리합니다. 본문 동일성 HMAC을 제공자 서명 검증으로 대체 해석하지 않습니다.

이벤트 조회·승인/반려·관리·헬스 상세는 비공개 운영 경로로 분리합니다. 외부와 운영 트래픽이 같은 앱에 도달하므로 경로/메서드 제한을 실제 ingress와 서버에서 검증해야 합니다. 도메인 이름만 다르게 붙여도 권한이 분리된다고 가정하지 않습니다. Tunnel이 연결됐다는 이유로 MVP Webhook API Key 인증을 생략하지 않습니다. 향후 서명 인증을 도입한다면 그 검증도 생략하지 않습니다.

Tailscale Serve는 Tailnet 운영자에게 접근을 제공하는 수단이며, 인터넷 공개용 Funnel과 구분합니다. 기존 사다리 Serve의 443 대상이나 TCP 전달을 덮어쓰지 말고 전용 수신 포트/경로·Tailnet ACL을 설계합니다. 비공개 경로도 앱의 사용자 인증·승인 권한은 별도로 확인합니다. [Tailscale Serve](https://tailscale.com/docs/features/tailscale-serve)

cloudflared를 컨테이너로 배치한다면 해당 컨테이너의 localhost는 호스트가 아니므로 별도의 서비스 주소·네트워크 설계가 필요합니다. 호스트 실행 예시를 그대로 복사하지 않습니다. 실제 도메인·터널 ID·키·운영자 계정은 이 문서에 기록하지 않습니다.

## CI/CD 흐름

사다리의 검증 → 이미지 게시 → 자체 실행기 배포 역할을 유지하고 이 프로젝트의 빌드와 정책에 맞춥니다. 검증 단계는 [.github/workflows/verify.yml](../../.github/workflows/verify.yml)에 작성했습니다. PR·main push·수동 실행에서 기본 test/build와 별도 MySQL integrationTest를 수행하고 실행 SHA·로그·XML/HTML을 14일 보관하는 구성입니다. main push 최초 검증 성공의 대상 SHA·아티팩트와 남은 확인은 [실행 기록](12-ai-verification.md#원격-ci-최초-검증-기록)을 따릅니다. main 필수 검사·PR 승인 설정은 아직 미적용입니다. 아래 표의 이미지 게시·배포와 산출물 전달은 후속 계약입니다.

| 단계 | 실행 위치 | 수행 내용과 완료 기준 |
| --- | --- | --- |
| PR 검증 | GitHub 제공 실행기 | Java 21·Wrapper, :apps:server:test/build 및 별도 integrationTest. 일회용 MySQL·합성 계정만 사용하며 운영 비밀·이미지 게시·운영 실행기 접근 없음 |
| 기본 브랜치 검증 | GitHub 제공 실행기 | main push 최초 검증과 보고서 보관 확인. 대상 SHA·범위는 위 실행 기록 기준. 배포용 bootJar 식별·전달은 이미지 게시 도입 시 추가 |
| 이미지 게시 | GitHub 제공 실행기 | 같은 실행의 검증 산출물을 ID로 내려받아 무결성 확인 후 Java 21 JRE 이미지에 복사. npm·Gradle 재빌드 없음 |
| 플랫폼/레지스트리 | GHCR | linux/arm64 및 사다리와 같은 linux/amd64 이미지 구성을 검토·검증. 배포는 커밋 SHA와 이미지 다이제스트로 고정 |
| 배포 | 전용 Mac mini ARM64 실행기 | 허용된 기본 브랜치 push/수동 실행만 수락. 전용 Environment·라벨·디렉터리·포트·이미지 출처 확인 |
| 교체/확인 | 전용 앱 Compose | 배포 전 정상 이미지/설정 보존 → pull → 앱 서비스만 교체 → 제한 시간 내 readiness 확인 → 성공 기록 또는 복구 |

사다리의 WAR·Java 17·프론트 빌드·테스트 생략을 복사하지 않습니다. DB 없는 기본 테스트와 실제 MySQL 통합 테스트는 기존 구현을 재사용합니다. CI의 두 테스트 DB는 일회용 서비스 안에만 존재하며 운영/Mac mini DB에 연결하지 않습니다. 계정·권한·검증 증거 기준은 [검증 가이드](12-ai-verification.md)를 따릅니다.

PR·외부 포크의 코드는 운영 자체 실행기에서 실행하지 않습니다. GitHub 제공 실행기와 운영 실행기를 분리하고, contents/packages 권한·실행기 접근·배포 환경 권한을 최소화합니다. 배포 동시성 제어는 진행 중인 컨테이너 교체를 임의 취소하지 않게 설계합니다. 검증/게시 취소와 운영 교체 직렬화를 구분하고 오래된 커밋이 나중에 배포되지 않게 확인합니다. [GitHub Actions 보안 기준](https://docs.github.com/en/actions/reference/security/secure-use)

단일 앱 교체 과정에는 요청 중단이 발생할 수 있습니다. 대기 작업은 DB에 보존하고, 종료·재시작 시 이미 호출한 LLM/이미 승인·실행한 액션을 새 요청으로 반복하지 않습니다. POLICY의 호출 한도·UNKNOWN 확인·승인 게이트가 재시작 뒤에도 유지돼야 합니다.

## 이후 생성할 파일과 구현 순서

다음은 구현 순서별 산출물입니다. compose.infra.yml의 개발/테스트 DB는 적용했고 verify.yml은 main push 최초 실행을 확인했습니다. Dockerfile·.dockerignore·compose.app.yml·prod/health 준비와 실제 검증 범위는 [19 기록](19-app-deployment.md)을 따릅니다. loopback 앱의 실제 적용/검증은 [21 기록](21-app-deployment.md), 이미지 게시/CD는 이후 단계입니다.

| 산출물 | 역할/상태 |
| --- | --- |
| 루트 Dockerfile·.dockerignore | 작성: 검증된 Java 21 실행 JAR 하나와 health 스크립트만 허용 |
| 루트 compose.app.yml | 작성: loopback 18080, 전용 네트워크, 환경/로그/자원 제한, 기능 4개 off. 실제 적용/검증은 [21 기록](21-app-deployment.md) |
| 루트 compose.infra.yml | 전용 MySQL·영속 볼륨·상태 확인을 작성·적용. Redis는 미도입 |
| .github/workflows/verify.yml·.github/mysql/ | 검증 전용 CI와 일회용 DB 초기화·권한 파일. main push 최초 성공은 위 실행 기록 기준 |
| .github/workflows/ci-cd.yml | 검증·게시·전용 자체 실행기 배포 |
| 비밀값 없는 배포 설정 예시 | 변수 이름·단위·필수 조건·주입 경로 |
| 컨테이너/운영 프로필·헬스 계약 | 내부 수신 주소·DB·종료·readiness 경계 |
| 이후 운영 절차 문서 | 실제 대상/명령·백업·확인·복구 결과 |

구현은 다음 순서로 진행합니다.

1. 실제 호스트·Docker VM의 여유 자원·포트·DNS·운영 계정·전용 루트를 확인합니다. 버전/이미지 다이제스트와 백업·복원 목표를 정합니다.
2. 격리 환경에서 실행 JAR과 이미지를 검증합니다. 전용 앱 Compose의 컨테이너 내부 수신과 호스트 loopback만의 게시를 확인합니다.
3. SPEC Task 2에 맞춰 전용 MySQL·마이그레이션·명명·UTC·저장/조회·권한을 검증합니다. 사다리 데이터·계정·볼륨을 초기 데이터로 가져오지 않습니다.
4. SPEC Task 3~5와 POLICY의 인증·중복·마스킹·폴백·승인을 구현·검증합니다. Redis는 필요가 확인된 시점에 따로 도입합니다.
5. CI 검증·GHCR 게시·전용 실행기 교체·이전 이미지/설정 복구를 격리 대상으로 확인합니다.
6. 헬스 계약·예산·필수 비밀·백업/복원·승인 권한 검증 후 비공개 운영 경로를 준비하고, 마지막에 인증된 공개 웹훅 경로를 연결합니다.

운영 배포는 SPEC Task 1~5를 문서 작성만으로 완료시키는 작업이 아닙니다. 골격 이미지의 시작 확인과 실제 트리아지 서비스를 공개하는 완료 기준을 분리합니다.

## 배포 확인과 복구

### 사전 조건과 성공 판정

- 실제 이미지·설정·프로필·전용 네트워크·볼륨·DB 권한·비밀 파일·빈 디스크를 확인합니다. 미확정 필수값이 있으면 배포를 중단합니다.
- 현재 /는 404입니다. prod에서만 컨테이너 내부 loopback 8081의 상태 전용 Actuator health를 허용하며 업무 포트에는 노출하지 않습니다. 기본 local/db의 health 경로가 있다고 가정하지 않습니다.
- readiness는 DB·readinessState, liveness는 livenessState로 분리하고 JPA 스키마 validate·필수 설정 검증을 시작 조건으로 유지합니다. [health 스크립트](../../deploy/healthcheck.sh)는 실제 업무 포트의 무인증 API 401도 검사합니다. LLM/Slack은 health에서 호출하지 않고 그 일시 장애로 재시작 폭주를 유도하지 않습니다.
- 성공은 지정한 시간 안의 readiness 성공·기대한 이미지 다이제스트/설정 확인·전용 DB 검증·다른 서비스 무영향으로 판단합니다. 상세 헬스/관리 경로는 외부에 공개하지 않습니다.
- 가상 이벤트·격리 대상과 대역으로 401 차단, 중복의 추가 LLM 호출 0, 폴백, Slack 실패 격리, 승인 전 외부 쓰기 0을 확인합니다. 실제 Slack/외부 이슈 검증은 허용된 전용 대상으로 수행합니다.

### 실패와 복구

1. 마이그레이션·필수 설정·인증 경계 검증에 실패하면 새 트래픽을 연결하지 않습니다. 이미 공개된 배포라면 해당 경로를 차단하고 마지막 정상 상태와 처리 중 요청을 확인합니다.
2. 앱 readiness 실패 시 전용 앱 서비스만 직전의 고정 이미지와 호환되는 설정으로 복원하고 같은 readiness 검사를 반복합니다. 실패 배포는 복구 성공과 별개로 실패로 기록합니다.
3. 첫 배포처럼 이전 이미지가 없으면 새 앱을 중단하고 장애 원인을 확인합니다. 최초 배포 성공으로 처리하지 않습니다.
4. DB 마이그레이션이 부분 적용됐거나 이전 앱과 호환되지 않으면 이미지 교체만으로 자동 롤백하지 않습니다. 전용 백업·복원 또는 후속 마이그레이션 절차로 정합성을 먼저 맞춥니다.
5. 앱 배포는 DB/Redis 재생성·볼륨 삭제를 수행하지 않습니다. down -v·전역 prune·다른 Compose 프로젝트 정리·Tunnel/Serve 전체 reset을 복구 명령으로 사용하지 않습니다.
6. 재기동 후 영속 접수·쿨다운·분석 호출 시도·승인/반려·실행 요청 ID와 UNKNOWN을 확인합니다. 보정/재전송이 새 과금·업무 재실행 권한이 되지 않도록 POLICY를 적용합니다.

백업에는 필요한 DB·설정/비밀 복구 수단·사용 중인 영속 파일을 포함하고 접근 권한·암호화·호스트 밖 보관·격리 복원을 검증합니다. 주기·보관 기간·RPO/RTO는 아직 미정입니다. TTL 만료로 업무 이력을 삭제하지 않습니다. 원문 로그·PII를 백업이나 Docker 로그에 새로 보관하지 않습니다.

이 가이드의 공개 경로/이미지 게시/CD는 아직 운영 결과가 아닙니다. 검증 CI 성공·앱 배포 파일 준비·실제 운영 적용은 별개입니다. 개발/테스트 DB는 [07](07-mac-mini-database.md), 운영 DB는 [20](20-production-database.md), 앱 구성 계약은 [19](19-app-deployment.md), 실제 loopback 앱 적용·검증 상태는 [21](21-app-deployment.md)을 따릅니다.
