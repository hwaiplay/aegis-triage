# 문서 안내

aegis-triage의 요구사항·운영 정책·기술 스택·개발 및 배포 가이드를 안내합니다. 요구사항과 목표 구조는 문서화했으며 현재 구현은 골격·Task 2a 영속성·Task 2b 인증/정제 접수·Task 2c 지문/600초 집계입니다. Task 3a의 핵심 근거 보존·접수/DB 연결·조회 비노출·재시작을 검증했습니다. Task 3b의 출력·보정/폴백 순수 계약을 추가했으며 모델 호출·분석 결과 저장·비용 가드는 Task 3c 기록을 따릅니다. Task 4a의 고정 제안·승인 대기 구성도 별도로 연결하며 Slack 전달은 Task 4b 기록을 따르고 사람의 결정은 Task 5a 기록을 따르고 새 v2 고정 제안의 GitHub 실행은 Task 5b·5c 기록을 따르며 기본 off입니다. 운영 issues와 승인한 합성 이슈 1건 생성·재전송/재시작 무추가 검증은 [운영 GitHub](development-planning/27-operational-github.md), 현재 V8·guard-aware 앱과 보관 정리 운영 상태는 [30 기록](development-planning/30-retention-cleanup.md)을 따릅니다.

- [SPEC](../SPEC.md): 기능·상태 전이·데이터/API 초안·구현 태스크
- [POLICY](../POLICY.md): 인증·중복/비용·마스킹·폴백·승인 게이트
- [배포 아키텍처 가이드](development-planning/05-deployment-architecture.md): 사다리 구조를 적용할 목표 구성과 준비·검증·복구
- [앱 배포 준비](development-planning/19-app-deployment.md): Java 21 이미지·prod/DB TLS·loopback Compose·내부 health·운영 스키마 준비와 미적용 범위
- [운영 DB 1단계](development-planning/20-production-database.md): 전용 운영 MySQL·V1~V6·TLS·최소 권한·수동 백업/격리 복원의 준비와 실제 적용 상태
- [앱 실제 배포](development-planning/21-app-deployment.md): loopback 앱 적용·기능 4개 off·격리 양성 HTTP·앱 재시작·운영 DB/기존 서비스 보존과 실제 검증 상태
- [사다리 운영 수집 연결](development-planning/22-sadari-live-intake.md): 전용 출처/키·129개 허용 라우트·비공개 HTTPS·기존 WAR 보존·수동 배포/복구와 실제 검증 범위
- [운영 Slack 알림](development-planning/23-operational-slack.md): 유료 호출 없는 명시적 폴백·기존 백로그·전용 Slack override·실제 전달/복구 검증
- [수집·Slack 배포 인계](development-planning/24-deployment-sync.md): 수집 비밀의 CI 전달·불변 이미지/설정 복구·잠금·Slack 모드 고정 수동 진입점과 검증 범위
- [제한 운영 AI·정상 Slack](development-planning/25-operational-ai.md): 고정 비용/모델·별도 비밀·명시 모드 전환·이전 모드 복구의 준비와 실제 적용 상태
- [개발 문서](development-planning/README.md): 기술 스택, 코딩 규칙, 보안 경계, AI 개발 방법
- [Task 2b 접수/조회 구현](development-planning/09-task-2b-intake.md): 인증 설정·마스킹/입력 한도·실제 HTTP/MySQL 검증
- [Task 2c 지문/쿨다운 구현](development-planning/10-task-2c-fingerprint.md): fp1·V2·600초/횟수·그룹 보관·검증 결과
- [Task 3a 컨텍스트 계약](development-planning/11-task-3a-context.md): 핵심 근거의 접수/저장·조회 비노출·근거 부족 표시·순수 선택과 모델 미연결 범위
- [Task 3b 출력·폴백 판정](development-planning/13-task-3b-output.md): v1 JSON 스키마·전달 근거·허용 액션/대상·정제 결과와 보정/폴백의 순수 계약
- [Task 3c AI 호출·결과 저장](development-planning/14-task-3c-analysis.md): OpenAI·정확한 토큰 계산·영속 비용 예약·V3·원자 저장/복구와 검증 기록
- [Task 4a 승인 대기 구성](development-planning/15-task-4a-approval.md): V4 고정 제안/해시·상태/이력/알림 원자 인계·차단 사유·기본 비활성과 검증
- [Task 4b Slack 전달](development-planning/16-task-4b-slack.md): V5·고정 본문·전역 전송 제어·429/UNKNOWN·연결 검사와 검증 범위
- [Task 5b·5c GitHub 실행](development-planning/26-task-5bc-execution.md): 새 v2 불변 결속·V7·승인 후 단일 허가·결과/UNKNOWN·기본 off와 검증 범위
- [운영 GitHub 연결](development-planning/27-operational-github.md): 운영 V7·bind/issues·전용 키 격리·합성 접수/중복/Slack·사람의 승인 후 실제 이슈 1건 생성·재전송/재시작 무추가
- [암호화 자동 백업·격리 복원](development-planning/28-automatic-backups.md): 실제 암호화 백업/호스트 밖 수신·V7 복원·양쪽 예약 등록/초기 실행·다음 24시간 미관찰·용량 상한과 자동 삭제 없음
- [프로젝트 실행](../README.md): 빌드·실행·MySQL 연결 설정
- [Task 6a 보관 만료 점검](development-planning/29-retention-audit.md): 독립 읽기 전용 스냅샷·그룹/레거시 기한·보류 사유·제한 보고서. 실제 삭제/예약 없음
- [AI 작업 진입점](../AGENTS.md): 변경 영역별 필수 문서와 검증 명령
- [AI 독립 검증·CI](development-planning/12-ai-verification.md): 역할 인계·승인 증거·일회용 MySQL 검증 CI와 원격 미확인 범위
- [보안 정책](../SECURITY.md): 검토 범위·필수 속성·현재 한계

새 문서는 해당 디렉터리의 안내에 연결하고 구현 완료·계획·미정·실제 검증을 구분합니다.

- [Task 5a 승인·반려 결정](development-planning/17-task-5a-decisions.md): 별도 역할/출처 범위·원본문 HMAC·V6 감사·원자 결정과 실제 검증
- [사다리 익명 HTTP 장애 수집기](development-planning/18-sadari-collector.md): 기본 비활성 생산자·정보 제한·전송 격리·DB 없는 수신 계약과 운영 미적용 범위

- [Task 6b 보관 만료 내용 정리](development-planning/30-retention-cleanup.md): V8 최소 replay guard·단건 재검증/삭제·최소 권한·롤백 하한과 운영 백업/복원·수동 검증·예약의 실제 적용 기록.
