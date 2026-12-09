# AI 독립 검증과 CI 실행 가이드

역할·승인 기준은 [AI 개발 지침](04-ai-development.md)을 따릅니다. 이 문서는 검증 대상과 실행 증거를 남기는 방법 및 CI 실행 계약입니다. 제품의 LLM 분석·사람 승인 API나 운영 배포를 구현하는 작업은 아닙니다.

## 이번 도입 범위와 상태

- 기존 SPEC/POLICY·Task 분할·단위/실제 MySQL 테스트는 유지합니다. 진행·기획·구현·검증을 분리하고 검증 담당의 직접 실행·수정 요청·재검증을 추가합니다.
- [검증 워크플로](../../.github/workflows/verify.yml)는 PR·main push·수동 실행에서 테스트/빌드와 격리 MySQL 통합 테스트를 수행합니다. main push의 최초 원격 성공은 아래 [실행 기록](#원격-ci-최초-검증-기록)에서 대상 SHA와 확인 범위를 구분합니다.
- 외부 에이전트 프레임워크·전역 설정·새 제품 의존성·운영 DB/사다리 연동·배포는 추가하지 않습니다. 도입 당시 별도로 검증한 Task 3a 변경을 보존하며 역할 분리 작업 때문에 제품 코드를 변경하지 않습니다.
- 원격 CI 최초 성공과 브랜치 보호/규칙의 적용은 별개입니다. main push 최초 실행은 확인했고 필수 상태 검사·PR 승인에 의한 병합 차단은 아직 미적용입니다.

## 검증 순서와 명령

검증 담당에게 아래처럼 요청합니다. 수정 담당과 검증 담당의 스레드를 분리하고, 수정이 끝난 대상에 대해 실행합니다.

```text
지정한 변경을 독립 검증해 줘. AGENTS.md와 관련 규칙·완료 기준부터 읽고,
코드/테스트/설정은 수정하지 마. 호출 경로와 테스트의 기대값을 확인하고
필요한 명령을 직접 실행해. 대상 SHA와 미커밋 변경 식별값, 실행 명령·종료 코드,
로그/보고서 경로 및 미실행 항목을 남긴 뒤 APPROVE/REQUEST_CHANGES/검증 대기로 판정해.
실패는 수정 담당에게 재현 조건과 함께 전달하고, 검증 중 파일 변경을 허용하지 마.
```

기본 검증 명령은 프로젝트 루트 기준입니다.

```powershell
.\gradlew.bat :apps:server:test build --rerun-tasks --console=plain
git diff --check
```

macOS/Linux에서는 `./gradlew`를 사용합니다. `--rerun-tasks`는 검증 담당이 기존 캐시 결과를 이번 직접 실행으로 오인하지 않도록 사용할 수 있습니다. 통합 테스트는 기본 `build`에 포함되지 않습니다. 격리 DB와 [build.gradle](../../apps/server/build.gradle)의 필수 환경 변수 8개가 준비되었을 때 별도로 실행합니다. 런타임/마이그레이션/별도 승격 DB의 기존 6개에 정리 전용 `AEGIS_TEST_CLEANUP_DB_USERNAME/PASSWORD`를 포함합니다.

```powershell
.\gradlew.bat :apps:server:integrationTest --console=plain
```

필수 변수·일회용 승격 DB·권한·정리 기준은 [Task 2a](08-task-2a-persistence.md#task-2c-이후-적용-사항)와 [Task 2c](10-task-2c-fingerprint.md)를 따릅니다. 환경 부족 시 기존 36개 통과 기록을 이번 실행 결과로 재사용하지 않습니다. 문서만 바꾸면 링크·내용·인코딩·공백을 확인하며 제품 테스트를 새로 만들지 않습니다.

## CI 실행 계약

CI는 GitHub 제공 Linux 실행기에서 Java 21과 저장소 Gradle Wrapper를 사용합니다. `contents: read`, 실행 시간 제한·동시성 취소를 적용하며 PR에 운영 비밀·쓰기 토큰·자체 실행기를 제공하지 않습니다. `pull_request_target`으로 외부 PR 코드를 실행하지 않습니다.

1. 체크아웃한 SHA와 GitHub 이벤트/실행 번호를 기록합니다. PR의 시험 병합 SHA와 원본 head SHA를 구분합니다.
2. 기본 테스트와 `build`를 실행합니다. MySQL 통합 검증은 같은 job의 별도 단계와 로그로 구분하며, 앞선 필수 단계가 실패하면 이후 실행을 중단하고 증거 업로드를 시도합니다.
3. 일회용 MySQL 8.4 서비스에 주 테스트 DB와 별도 빈 승격 DB를 준비합니다. CI 전용 가상 자격 증명만 사용하며 Mac mini·개발/운영 DB와 연결하지 않습니다.
4. 주 DB에 별도 마이그레이션 계정으로 현재 V1~V8을 적용/검증합니다. 앱 런타임에는 [런타임 SQL](../../.github/mysql/runtime-grants.sql)의 필요한 테이블 권한만, 별도 정리 계정에는 [정리 SQL](../../.github/mysql/retention-grants.sql)의 제한 권한만 부여합니다. 앱의 DDL·삭제·불변 감사 UPDATE 권한을 확대하지 않습니다. 승격 DB는 테스트의 단계별 승격 검증 전까지 비워둡니다.
5. UTC JDBC 설정·Asia/Seoul 테스트 JVM과 기존 `integrationTest`를 유지합니다. 테스트 실패를 무시하거나 제외해 성공으로 만들지 않습니다.
6. 성공/실패 시 가능한 Gradle 실행 로그와 JUnit XML·HTML 보고서를 실행 SHA와 연결한 아티팩트로 보존합니다. 준비 실패로 보고서가 없으면 없는 사실을 실행 로그에 남기며 통과 결과를 만들지 않습니다. 작업 강제 종료·업로드 장애 시에는 아티팩트가 남지 않을 수 있습니다.

CI DB 초기화 파일은 테스트 인프라 준비용이며 제품 Flyway 변경 파일을 복제하거나 변경하지 않습니다. 초기화 파일의 가상 계정·자격 증명은 일회용 CI 서비스에서만 사용하고 운영 예제로 재사용하지 않습니다. 파일·job 이름·보존 일수의 실제 값은 워크플로를 기준으로 확인합니다.

## 인계·검증 기록 양식

별도 보고서 파일을 모든 작업에 만들 필요는 없습니다. PR 본문·작업 결과에 다음 항목을 남기고 CI 실행 URL/아티팩트 또는 로컬 로그 경로를 연결합니다.

```text
목표 / 제외 범위 / 완료 기준:
역할: 진행 / 기획 / 구현 / 독립 검증
검증 대상: HEAD SHA, 비교 기준 SHA, 변경 파일 목록
미커밋이면: 파일별 SHA-256 또는 동일 내용을 식별하는 패치/manifest 해시
  (추적 파일·신규 파일·삭제 파일 모두 포함, 비밀/로그/생성물 제외)
환경: OS / Java / Gradle / MySQL(사용 시)
검사: 실제 명령 → 종료 코드 → 결과 요약 → 로그/보고서 경로
명세 근거가 필요한 테스트 변경:
발견 사항 / 수정 요청 / 재검증 결과:
미실행 및 남은 확인:
판정: APPROVE / REQUEST_CHANGES / 검증 대기
```

미커밋 변경은 HEAD SHA만으로 식별할 수 없습니다. `git diff --name-only`와 `git ls-files --others --exclude-standard`로 추적/신규 파일을 포함하고 삭제 파일도 기록합니다. 파일 해시는 검증 전에 기록하고 검증 후 같은지 확인합니다. 검증 뒤 파일이 바뀌면 새 대상에 대한 기록을 남깁니다. 로그/해시 기록을 위해 `.env`·비밀 파일·무시된 `build/` 전체를 Git에 추가하지 않습니다.

## GitHub에서 후속 확인할 항목

main push의 최초 성공 이후에도 PR 이벤트·수동 실행과 실제 원격 실패 시 `Build and MySQL tests`의 표시·실패 전파·아티팩트를 별도로 확인해야 합니다. 확인된 job을 main의 필수 상태 검사로 지정하고 PR 승인 및 변경 후 승인 무효화 정책을 적용해야 실제 병합 통제가 됩니다. 이름 변경 시 필수 검사 설정도 함께 확인합니다. 작성 에이전트의 완료 보고만으로 병합하지 않습니다.

원격 브랜치 보호/규칙 변경은 자동으로 적용하지 않았습니다. 이미지 게시·자체 실행기·운영 배포도 [배포 가이드](05-deployment-architecture.md)의 후속 범위입니다. 실제 모델/프롬프트를 도입할 때는 [AI 개발 지침의 회귀 평가](04-ai-development.md#트리아지-품질과-회귀-평가)를 추가 적용하며 현재 CI가 AI 분석 정확도를 증명하지는 않습니다.

## 도입 당시 로컬 실행 기록

2026년 12월 6일, 기획·CI 구현·독립 검증을 별도 에이전트 스레드로 분리했습니다. 문서 변경은 진행 담당이 기획 결과를 받아 구현 역할로 반영했고 검증 담당은 파일을 수정하지 않았습니다. 기존 제품 코드·테스트·Flyway V1/V2는 이번 작업에서 변경하지 않았습니다.

| 검사 | 결과와 범위 |
| --- | --- |
| 독립 기본 테스트·빌드 | JDK 21, `:apps:server:test build --rerun-tasks --console=plain` 직접 실행·종료 코드 0. 기본 39개·실패/오류/건너뜀 0, 실행 JAR 생성 확인 |
| CI 정적·실패 전달 검사 | actionlint와 Bash 문법 검사, 성공/실패 코드가 로그와 단계 종료에 유지되는지 검사. Docker/MySQL 서비스 실행을 대신하지 않음 |
| 로컬 증거 | `build/verification/local-review/`의 실행 로그·검증 기록, `apps/server/build/test-results/test/`의 XML. Git 제외 로컬 생성물이며 CI 아티팩트가 아님 |
| MySQL 통합·GitHub 실행 | 당시 로컬 환경에 Docker가 없어 CI MySQL 서비스·초기화 SQL·통합 36개 재실행 및 원격 실행을 미검증으로 남김 |
| 도입 당시 적용 상태 | 개발 절차와 CI 파일의 로컬 작성·검증 단계. 당시에는 커밋·푸시·브랜치 보호 변경 없이 원격 CI 검증을 대기로 남김. 이후 최초 성공은 아래 원격 실행 기록 기준 |

첫 제한 환경의 Gradle 실행은 다운로드 네트워크 차단으로 실패했습니다. 검증 담당이 기존 Gradle 캐시와 허용된 실행 환경에서 다시 실행한 성공 결과를 위에 기록했습니다. 기존 MySQL 통과 기록은 [Task 3a 기록](11-task-3a-context.md)을 따르며 이번 재실행 결과로 취급하지 않습니다.

## 원격 CI 최초 검증 기록

2026년 12월 6일, main push로 실행한 [Verify #47656370761](https://github.com/hwaiplay/aegis-triage/actions/runs/47656370761)의 `Build and MySQL tests` 성공과 아티팩트 내용을 확인했습니다. 검증 대상은 `02e658684df02bbc09cfbdb250000ad6cc7a41f0`이며 이벤트 SHA와 체크아웃 SHA가 일치했습니다. 아래 결과는 이 SHA에 한정하며, 이후 문서 수정이나 후속 커밋이 자동으로 통과했다는 뜻이 아닙니다.

| 확인 대상 | 실제 결과 |
| --- | --- |
| 기본 테스트·빌드 | JUnit XML 7개, 테스트 39개, 실패·오류·건너뜀 각각 0. build 로그 종료 코드 0 |
| 일회용 MySQL 준비·마이그레이션 | CI 서비스·초기화 SQL·제한된 런타임 권한으로 실행. 주 DB의 V1·V2 적용/validate 로그 종료 코드 0 |
| MySQL 통합 테스트 | JUnit XML 4개, 테스트 36개, 실패·오류·건너뜀 각각 0. integration 로그 종료 코드 0 |
| 실행 증거 | revision.txt의 대상 SHA·실행 URL, build/migration/integration 로그와 각 `exit_code=0`, JUnit XML·HTML 보고서를 다운로드해 확인 |
| GitHub 아티팩트 | [아티팩트 15990751622](https://github.com/hwaiplay/aegis-triage/actions/runs/47656370761/artifacts/15990751622), 이름 `verification-02e658684df02bbc09cfbdb250000ad6cc7a41f0-47656370761-1`, 14일 보관 설정 확인 |
| 로컬 보관 사본 | `build/verification/remote-ci/`의 다운로드 ZIP과 `summary.json`. Git 제외 로컬 생성물이며 GitHub 보관 기간을 연장하지 않음 |

실제 실행은 Mac mini·운영 DB와 분리한 GitHub 일회용 MySQL을 사용했습니다. PR 이벤트·수동 실행·실제 원격 실패 경로는 아직 확인하지 않았으며 main 필수 상태 검사·PR 승인·변경 후 승인 무효화에 의한 병합 통제도 미적용입니다. 로컬 실패 전달 모의 검사와 원격 성공 실행만으로 이 항목들을 완료 처리하지 않습니다. 제품의 실제 AI 모델은 연결하지 않았으므로 이번 CI 결과가 AI 분석 정확도를 증명하지는 않습니다.

## 참고 자료

- [AI가 쓴 코드, 누가 검증하나요?](https://pointer81.tistory.com/entry/AI가-쓴-코드-누가-검증하나요): 역할 분리와 실행 로그에 근거한 승인 절차 참고
- [GitHub 서비스 컨테이너](https://docs.github.com/en/actions/concepts/use-cases/about-service-containers): 일회용 서비스와 접속 방식
- [GitHub 아티팩트 보관](https://docs.github.com/en/actions/tutorials/store-and-share-data): 실행 보고서 보존
- [GitHub 보호 브랜치](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-protected-branches/about-protected-branches): 필수 상태 검사와 PR 승인
