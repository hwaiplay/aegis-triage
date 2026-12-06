# 개발 문서

| 문서 | 담당 내용 |
| --- | --- |
| [01 기술 스택](01-tech-stack.md) | 현재 설치 버전·구조·실행 프로필과 미도입 도구 |
| [02 코딩 규칙](02-coding-rules.md) | 영역별 규칙과 로파이 아뜰리에에서 가져온 범위 |
| [03 보안 설계와 참고 자료](03-security-design.md) | 서버·외부 입력·DB·모델 도구의 경계와 도입 시 검증 |
| [04 AI 개발 지침](04-ai-development.md) | 필요한 문서 읽기·구현·검증·근거 기록과 도구 실행 경계 |
| [05 배포 아키텍처 가이드](05-deployment-architecture.md) | 사다리와 같은 Mac mini·Docker·CI/CD 구조, 자원 분리·공개/비공개 경로·배포/복구 준비 |
| [06 Task 2a 전용 DB 최소 설계](06-task-2a-database-design.md) | 확정 기준선에 따른 테이블/컬럼·키/제약·상태·600초/30일·단계별 검증 설계 |
| [07 Mac mini DB 운영과 검증](07-mac-mini-database.md) | 실제 생성한 개발/테스트 DB·Task 2a 테이블·접근·권한·수동 V1 적용과 미검증 범위 |
| [08 Task 2a 저장 구현](08-task-2a-persistence.md) | Entity/Repository·실제 MySQL 통합 테스트·별도 Flyway 관리 명령·V1 기준선 편입 결과 |

세부 규칙은 [rules](02-coding-rules.md#영역별-규칙)에 있습니다. 제품 요구사항이 확정되면 별도 문서로 연결하며 이 문서가 제품 동작을 임의로 정하지 않습니다.
