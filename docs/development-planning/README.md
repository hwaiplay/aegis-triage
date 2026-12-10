# 개발 문서

| 문서 | 담당 내용 |
| --- | --- |
| [01 기술 스택](01-tech-stack.md) | 현재 설치 버전·구조·실행 프로필과 미도입 도구 |
| [02 코딩 규칙](02-coding-rules.md) | 영역별 규칙과 로파이 아뜰리에에서 가져온 범위 |
| [03 보안 설계와 참고 자료](03-security-design.md) | 서버·외부 입력·DB·모델 도구의 경계와 도입 시 검증 |
| [04 AI 개발 지침](04-ai-development.md) | 필요한 문서 읽기·역할 분리·순차 인계·독립 검증/승인·도구 실행 경계 |
| [05 배포 아키텍처 가이드](05-deployment-architecture.md) | 사다리와 같은 Mac mini·Docker·CI/CD 구조, 자원 분리·공개/비공개 경로·배포/복구 준비 |
| [06 Task 2a 전용 DB 최소 설계](06-task-2a-database-design.md) | 확정 기준선에 따른 테이블/컬럼·키/제약·상태·600초/30일·단계별 검증 설계 |
| [07 Mac mini DB 운영과 검증](07-mac-mini-database.md) | 실제 생성한 개발/테스트 DB·Task 2a 테이블·접근·권한·수동 V1 적용과 미검증 범위 |
| [08 Task 2a 저장 구현](08-task-2a-persistence.md) | Entity/Repository·실제 MySQL 통합 테스트·별도 Flyway 관리 명령·V1 기준선 편입 결과 |
| [09 Task 2b 인증·정제 접수/조회](09-task-2b-intake.md) | 수집/운영자 인증·입력 제한·마스킹·발생 ID/HMAC 재전송·실제 HTTP/MySQL 테스트와 실행 설정 |
| [10 Task 2c 지문·쿨다운 집계](10-task-2c-fingerprint.md) | fp1·절단 전 지문·Flyway V2·600초/횟수·버전/보관·MySQL 검증 |
| [11 Task 3a 컨텍스트·근거 보존 계약](11-task-3a-context.md) | ctx1·핵심 프레임/원인·등록 가이드·바이트/토큰·기존 데이터/폴백 판정·순수 테스트·접수/저장·조회 비노출·MySQL/재시작 검증 |
| [12 AI 독립 검증과 CI](12-ai-verification.md) | 실제 명령·대상 SHA/미커밋 해시·로그 증거 양식, 격리 MySQL CI와 원격 실행/병합 통제 확인 |
| [13 Task 3b 출력·폴백 판정](13-task-3b-output.md) | 버전 스키마·실제 전달 근거·논리 액션/대상·정제 DTO·보정/폴백의 순수 계약과 검증 |
| [14 Task 3c AI 호출·비용·결과 저장](14-task-3c-analysis.md) | OpenAI 설정·정확한 입력 토큰·영속 예약/선점·V3·분석/폴백 확정과 실제 검증 |
| [15 Task 4a 승인 대기 구성](15-task-4a-approval.md) | 저장 분석 재검증·고정 액션/해시·V4·원자 인계·현재 차단 사유·기본 비활성/재시작/동시성/조회 검증 |
| [16 Task 4b Slack 전달](16-task-4b-slack.md) | Incoming Webhook·고정 본문·V5·발송 허가/간격·429/UNKNOWN 복구·안전 조회·검증 기록 |
| [17 Task 5a 승인·반려 결정](17-task-5a-decisions.md) | 별도 역할/출처 범위·엄격 입력·원본문 HMAC·V6 감사·원자 결정/WAITING과 실제 검증 |
| [18 사다리 익명 HTTP 장애 수집기](18-sadari-collector.md) | 기본 비활성 송신 코드·정보 제한·실패 격리·실제 수신 파서 계약과 운영 미적용 범위 |
| [19 Mac mini 앱 배포 준비](19-app-deployment.md) | Java 21 실행 이미지·prod/TLS·전용 앱 Compose·내부 health·운영 DB/시작/복구와 실제 검증 범위 |
| [20 Mac mini 운영 DB 1단계](20-production-database.md) | 전용 운영 MySQL·TLS·V1~V6·최소 권한·수동 백업/호스트 밖 복사/격리 복원의 준비와 실제 적용 상태 |
| [21 Mac mini 앱 실제 배포](21-app-deployment.md) | 최종 ARM64 이미지·loopback 배포·기능 4개 off·격리 양성 HTTP·앱만 재시작·운영 DB/기존 서비스 보존과 실제 검증 상태 |
| [22 사다리 운영 수집 연결](22-sadari-live-intake.md) | 전용 출처/키·동일 라우트·Tailnet HTTPS·기존 WAR 보존/수동 override·실제 검증과 복구/CI 한계 |
| [23 무료 폴백과 운영 Slack](23-operational-slack.md) | 명시적 무료 폴백·유료 AI와 상호 배제·예약/외부 호출 0·기존 백로그·Slack 활성화/전달/복구 검증 |
| [24 오류 수집·Slack 배포 인계](24-deployment-sync.md) | 호스트 수집 비밀의 CI 전달·불변 이미지/설정 복구·잠금·Slack 모드 고정 진입점과 검증 범위 |
| [25 제한 운영 AI·정상 Slack](25-operational-ai.md) | 고정 모델/비용·별도 키·승인 대기 구성·명시 모드 전환/복구의 준비와 실제 적용 범위 |
| [26 Task 5b·5c GitHub 실행](26-task-5bc-execution.md) | 새 v2 불변 결속·V7·승인 원자 인계·단일 허가/상한·UNKNOWN·권한과 구현 당시 검증 범위 |
| [27 운영 GitHub 연결](27-operational-github.md) | V7·bind/issues·전용 키 격리·합성 접수/중복/Slack·사람의 승인 후 실제 이슈 1건·재전송/재시작 무추가 |
| [28 암호화 자동 백업·격리 복원](28-automatic-backups.md) | 최초 V7 검증과 이후 V8 정기 백업/PC 수신·두 격리 복원·개인키 추가 보관 준비(미실행)·용량 한도와 자동 삭제 없음 |
| [29 Task 6a 보관 만료 점검](29-retention-audit.md) | 독립 읽기 전용 SELECT·그룹/레거시 기한·진행/UNKNOWN/참조 보류·부분 보고서. 삭제/예약 없음 |
| [31 운영 점검·장애 대응과 서버 복구 준비](31-operations-runbook.md) | 정상 판정·안전한 보류/재조회·승인/UNKNOWN·앱 복구 하한·미검증 서버 DR 자원과 재개 조건 |

세부 규칙은 [rules](02-coding-rules.md#영역별-규칙)에 있습니다. 제품 요구사항이 확정되면 별도 문서로 연결하며 이 문서가 제품 동작을 임의로 정하지 않습니다.

- [Task 6b 보관 만료 내용 정리](30-retention-cleanup.md): V8 최소 replay guard·단건 재검증/삭제·최소 권한·롤백 하한과 운영 백업/복원·수동 검증·예약의 실제 적용 기록.
