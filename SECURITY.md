# 보안 정책

명시적인 무료 폴백과 운영 Slack 전송의 설정/백로그·실제 검증 경계는 [23 운영 Slack](docs/development-planning/23-operational-slack.md)을 따릅니다. AI 호출 없는 모드가 승인·외부 실행 권한을 만들지 않으며 기존 불명확한 호출의 비용/복구 사유를 덮지 않습니다.

기준일: 2026년 12월 9일

운영 DB 전용 Compose·TLS 개인키 권한·V1~V6 최소 권한·수동 백업/격리 복원은 [20 운영 DB 1단계](docs/development-planning/20-production-database.md), 후속 기능 4개 off의 loopback 앱 실제 적용·검증은 [21 앱 실제 배포](docs/development-planning/21-app-deployment.md)를 따릅니다. 사다리 운영 수집의 전용 키·라우트·Tailnet HTTPS·수동 배포 경계와 실제 검증은 [22 운영 수집 연결](docs/development-planning/22-sadari-live-intake.md)을 따릅니다. 기존 개발/테스트 V2·공개 경로·외부 실행과 구분합니다.

위 초기 기록 이후 운영 issues·사람의 승인 후 합성 이슈 1건 생성과 재전송/재시작 무추가는 [27 운영 GitHub](docs/development-planning/27-operational-github.md)를 따릅니다. age 암호화 백업 1개·전용 SSH 호스트 밖 수신·V7 격리 복원·양쪽 예약 등록/초기 실행의 실제 검증은 [28 자동 백업](docs/development-planning/28-automatic-backups.md)을 따릅니다. 다음 24시간 주기는 아직 관찰하지 않았고 PC 로그인/가동 조건의 수신 지연·개인키 단일 Windows PC 보관·전체 재해복구 미완료 한계가 있습니다. 기존/새 백업의 자동 삭제는 도입하지 않습니다. 이후 V8·guard-aware 앱·전용 TLS 정리 계정/JAR floor·V8 백업의 호스트 밖 두 격리 복원과 매시간 정리의 실제 launchd 최초 0건은 [30 기록](docs/development-planning/30-retention-cleanup.md)을 따릅니다. 이후 정기 정리의 최근 정상 상태는 [30 후속 관찰](docs/development-planning/30-retention-cleanup.md)을 따릅니다. 실제 만료 삭제와 다음 새 백업 생성/새 파일 자동 수신은 미관찰이며 과거 V7 백업/기록은 보존합니다.

aegis-triage 저장소의 보안 검토 범위와 필수 속성입니다. 이 문서는 실행·외부 접근·공개·데이터 변경을 허가하지 않습니다. 통제의 구현 상태는 실제 소스와 설정으로 확인합니다.

## 시스템과 범위

대상은 apps/server의 Java·Spring Boot 서버, Gradle·프로필·실행 설정과 이후 추가할 트리아지·DB·파일·외부 연동·도구 실행입니다. 현재 구현은 서버 골격·Task 2a 영속성과 Task 2b 웹훅 인증·입력 제한·마스킹·접수/조회입니다. Task 2c의 지문/600초 집계와 Task 3a의 근거 보존, Task 3b의 모델 출력 구조·실제 근거/권한·보정/폴백 순수 판정도 구현했습니다. Task 3c의 실제 OpenAI 호출·영속 비용/시도 예약·분석/폴백 저장 연결과 검증 상태는 [구현 기록](docs/development-planning/14-task-3c-analysis.md)을 따릅니다. [Task 4a](docs/development-planning/15-task-4a-approval.md)의 고정 제안·승인 대기, [Task 4b](docs/development-planning/16-task-4b-slack.md)의 Slack Incoming Webhook 전송, [Task 5a](docs/development-planning/17-task-5a-decisions.md)의 운영자 승인/반려·감사·WAITING 저장을 구현했습니다. 새 v2 GitHub 액션·승인 후 단일 실행은 [Task 5b·5c](docs/development-planning/26-task-5bc-execution.md)의 제품 기본 off 구현/검증 범위를 따릅니다. 당시 운영 V6·결정 off와 이후 운영 issues 적용은 구분합니다. GitHub 검증은 27 기록, 현재 운영 V8·보관 정리의 권한/백업/복원·실행 범위는 [30 기록](docs/development-planning/30-retention-cleanup.md)을 따릅니다. 공개 수신 경로는 미구현입니다.

기본 local 프로필은 DB 없이 loopback에서 실행하고 db 프로필은 전용 환경 변수를 받습니다. [배포 준비](docs/development-planning/19-app-deployment.md)의 prod는 db를 포함하고 VERIFY_IDENTITY TLS·전용 신뢰 파일·비밀번호를 요구합니다. 비root/read-only 실행 이미지·loopback 앱 Compose·내부 상태 전용 Actuator health를 사용하며 실제 운영 DB 적용은 20, 앱 적용·검증은 21 기록의 범위를 따릅니다. 목표 공개/CD 구조는 [배포 아키텍처 가이드](docs/development-planning/05-deployment-architecture.md)를 따르며 아직 미적용입니다. 단일 운영자 조회는 별도 Bearer 해시 검증을 사용하고 업무 보관 30일은 정책으로 정했습니다. 실제 운영 노출·비밀 전달/회전·백업/삭제 배치·운영 호스트 설정은 별도 준비/검증 범위입니다. 로파이 아뜰리에·사다리의 계정·파일·서비스는 이 저장소의 소유 자원이 아닙니다.

## 위협과 신뢰 경계

보호 대상은 트리아지 입력·근거·결과, 사용자별 접근 범위, 외부 키·DB 비밀번호, 도구 실행 권한, 외부 변경의 무결성, 비용과 가용성입니다. 실제로 없는 기능이 구현됐다고 가정하지 않습니다.

미인증 요청, 대상 데이터 권한이 없는 사용자, 로그·이슈·코드·첨부 파일·외부 응답과 모델 출력을 신뢰하지 않습니다. 클라이언트 → 서버, 서버 → DB·파일·프로세스, 외부 자료 → 모델, 모델 → 서버 도구, 서버 → 외부 제공자를 구분해 검토합니다.

## 반드시 유지할 보안 속성

1. 업무 데이터 조회·변경·도구 실행은 서버가 인증 문맥·대상 권한·허용 상태를 검사합니다. 외부 입력이 소유자·승인·실행 권한을 결정하지 않습니다.
2. 자료·모델 출력은 명령·SQL·저장 경로·외부 전송 승인으로 승격하지 않습니다. 도구 종류·인자·대상·권한을 모델 밖에서 검증합니다.
3. 키·토큰·개인정보는 Git·공용 응답·로그·오류·불필요한 모델 입력에 노출하지 않습니다.
4. 네트워크 목적지·리다이렉트·실제 파일 경로·외부 프로세스를 허용 범위와 최소 권한으로 제한합니다.
5. 요청·파싱·대기열·재시도·모델 호출·외부 프로세스의 시간·용량·횟수·동시 실행·비용에 상한을 둡니다.
6. 외부 호출 결과가 불명확하면 상태·요청 ID를 확인하고 중복 과금·외부 변경을 일으키는 무조건 재실행을 하지 않습니다.
7. DB·계정·파일·로그·백업·실행 환경은 다른 프로젝트와 구분합니다. 데이터 삭제·이동은 확정 범위와 실제 대상을 검증합니다.
8. 인증 방식과 운영 노출이 확정되면 해당 방식의 세션·CSRF·토큰·전송 보호와 관리 경로 접근을 검증합니다. 기본 local 실행을 운영 보안 통제의 증거로 삼지 않습니다.

## 보고 대상과 심각도 판단

권한 없는 데이터·도구 접근, 비밀 유출, SQL·명령 주입, SSRF·경로 탈출, 악성 지시를 통한 권한 상승, 중복 과금·외부 변경, 범위 밖 삭제와 제한 없는 자원 소비의 실제 도달 경로는 보고 대상입니다.

공격자가 제어할 입력·진입점·실제 호출 흐름·필요 전제·데이터와 권한·비용·가용성 영향을 근거로 판단합니다. 기능 부재·문서상 계획·라이브러리 버전·테스트 이름만으로 취약점이나 안전성을 확정하지 않습니다.

## 제외와 위험 수용

사용자가 확정한 취약점 종류의 제외나 위험 수용은 없습니다. 외부 제공자와 다른 저장소 내부 구현은 직접 수정 범위 밖이지만 이 프로젝트의 연동·권한·비밀·공유 자원에서 생기는 영향은 검토 대상입니다. 이 문서가 광범위한 제외를 만들지 않습니다.

## 현재 한계와 운영 전 확인

전용 개발/테스트 DB의 SQL 제약·계정 분리·런타임 DDL/이력 변경 거부는 확인했습니다. Spring/JPA 연결·런타임 이력 변경 거부·버전 충돌은 Task 2a에서 확인했습니다. Task 2b의 인증 실패 무쓰기·저장 전 마스킹·전송 멱등성·안전한 오류/조회·DB 롤백을 합성 데이터와 격리 MySQL/실제 HTTP로 검증했습니다. [Task 2b 기록](docs/development-planning/09-task-2b-intake.md)을 따릅니다. Task 2c의 중복/횟수·동시성·롤백·V2·보관/재시작 검증은 [Task 2c 기록](docs/development-planning/10-task-2c-fingerprint.md)을 따릅니다. Slack 전송과 운영자 승인/반려의 대역·격리 DB 검증 범위는 위 Task 4b·5a 기록을 따릅니다. 실제 Slack 연결은 고정 메시지 1건의 서버 접수와 사용자 도착 확인까지이며 업무 파이프라인 운영 검증은 아닙니다. 사다리 기본 비활성 수집 코드의 구현·정보 제한·전송 격리·수신 계약 검증은 [수집기 기록](docs/development-planning/18-sadari-collector.md)을 따릅니다. 앱 이미지/prod/health 준비의 실행 검증 범위는 [배포 준비](docs/development-planning/19-app-deployment.md)를 따릅니다. loopback 운영 앱의 실제 검사와 기존 자원 보존은 [21 기록](docs/development-planning/21-app-deployment.md)을 따릅니다. 사다리 운영 연동의 초기 범위는 22 기록을 따릅니다. 공개 수신 경로는 미구현이며 새 실행기의 26 기록은 격리 구현 검증입니다. 이후 현재 V7/issues와 사람의 명시적 승인 후 합성 [사다리 이슈 #60](https://github.com/hwaiplay/sadari/issues/60) 1건 생성·재전송/앱 재시작 무추가는 27 기록의 실제 운영 검증 범위이며 후속 제안도 각각 사람의 승인이 필요합니다. 비공개 Serve도 prefix 하위 조회 경로를 전달하므로 웹훅 키와 별도 운영자 인증을 유지하고 POST 전용 경계로 간주하지 않습니다. Task 3c의 HTTP 대역·격리 DB 검증을 실제 OpenAI 유료 호출·모델 품질·운영 보안 검증으로 확대하지 않습니다. 공개 경로, 실행 범위, 한도, 비밀 보관·교체, 데이터 보관·삭제, HTTPS·프록시·백업·신고 연락 경로는 해당 기능과 운영 준비 시 정합니다.

[보안 개발 규칙](docs/development-planning/rules/securityRules.md)과 [보안 경계·검증 기준](docs/development-planning/03-security-design.md)을 함께 확인합니다. 비밀·개인정보·악용 세부를 공개 이슈에 기록하지 않으며 공개 운영 전 비공개 신고 절차를 마련합니다.
