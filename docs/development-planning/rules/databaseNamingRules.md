# DB 명명 규칙

로파이 아뜰리에에서 사용하던 테이블·컬럼·키 명명 기준을 공유합니다. 아래 형식은 프로젝트의 일관성을 위한 선택이며 보편적인 업계 표준을 뜻하지 않습니다. 제품 테이블·컬럼·키·인덱스와 JPA 물리 매핑에 적용하며, 아래 이름은 명명 예시입니다. 실제 테이블 생성/검증 상태는 [기술 스택](../01-tech-stack.md)과 DB 운영 기록을 따릅니다.

## 테이블 접두사

| 접두사 | 용도 | aegis-triage 예시 |
| --- | --- | --- |
| `CT_` | 사용자가 접수하고 관리하는 업무 데이터 | `CT_TRIAGE_REQUEST`, `CT_TRIAGE_JOB`, `CT_TRIAGE_RULE` |
| `TM_` | 사용자·계정 등 기준이 되는 마스터 데이터 | `TM_USER`, `TM_INTEGRATION` |
| `TB_` | 관계·구성 등 다른 데이터에서 파생되는 데이터 | `TB_REQUEST_JOB` |
| `TH_` | 당시 상태·변경 내용을 보존하는 이력 | `TH_TRIAGE_HISTORY` |
| `TL_` | 실행·호출의 진단과 운영 로그 | `TL_EXTERNAL_API_LOG` |

접두사는 테이블의 주된 저장 목적에 따라 선택합니다. 화면에 보인다는 이유만으로 모두 `CT_`로 분류하거나 같은 대상을 접두사만 바꿔 중복 저장하지 않습니다. 관계·집계와 변경 이력·진단 로그도 구분하며, 실제 분류는 데이터 설계에서 확정합니다.

기존 기준에서는 접두사 구분만 채택합니다. 테이블 본문을 6글자로 제한하거나 `X`로 채우는 규칙은 도입하지 않고 업무명을 읽을 수 있게 유지합니다.

## 테이블·컬럼

| 대상 | 규칙 | 예시 |
| --- | --- | --- |
| 테이블 | 용도별 접두사 + `UPPER_SNAKE_CASE` | `CT_TRIAGE_REQUEST`, `TM_USER` |
| 연결 테이블 | `TB_` 접두사 + 두 업무 대상의 조합 | `TB_REQUEST_JOB` |
| 컬럼 | `UPPER_SNAKE_CASE` | `REQUEST_NM`, `STATUS_CD` |
| PK | 용도별 접두사를 제외한 테이블 업무명 + `_SN` | `TRIAGE_REQUEST_SN`, `TRIAGE_JOB_SN` |
| FK 컬럼 | 참조 대상 PK의 이름 | `USER_SN`, `TRIAGE_REQUEST_SN` |
| PK 제약 | `PK_` + 실제 테이블명 | `PK_CT_TRIAGE_REQUEST` |
| 인덱스 | `IDX_` + 실제 테이블명 + 대표 컬럼·조건 | `IDX_CT_TRIAGE_REQUEST_USER_SN` |

단어는 영문과 합의된 약어를 사용합니다. 읽기 어려운 임의 절단이나 글자 수 맞추기를 하지 않습니다. 업무명은 `TRIAGE_REQUEST`, `TRIAGE_JOB`, `TRIAGE_RULE`, `EVIDENCE`, `EXECUTION`처럼 의미가 드러나게 정하고 같은 의미를 여러 이름으로 부르지 않습니다.

## 컬럼 접미사

| 의미 | 접미사 | 예시 |
| --- | --- | --- |
| 일련번호·순번 | `_SN` | `USER_SN`, `TRIAGE_REQUEST_SN` |
| 이름 | `_NM` | `TRIAGE_RULE_NM` |
| 코드 | `_CD` | `STATUS_CD`, `TYPE_CD` |
| 여부 | `_YN` | `USE_YN`, `DEL_YN` |
| 일시 | `_DT` | `COMPLETED_DT`, `DELETE_SCHEDULED_DT` |
| 내용 | `_CN` | `PROMPT_CN`, `MEMO_CN` |
| 금액 | `_AMT` | `ESTIMATED_AMT` |
| 수량·횟수 | `_CNT` | `RETRY_CNT`, `JOB_CNT` |

`_YN`은 DB에서 `CHAR(1)`의 `Y`·`N`으로 저장합니다. 상태 코드를 여부 컬럼으로 대신하지 않습니다. 길이·용량·실행 시간처럼 위 접미사로 설명되지 않는 값은 단위를 드러내는 이름을 데이터 설계에서 정합니다.

## 공통 추적 컬럼

추적 정보를 저장하는 경우 아래 이름을 사용합니다. 다른 문서의 짧은 예시인 `REG_DT`, `UPD_DT`와 혼용하지 않습니다.

| 의미 | 컬럼명 |
| --- | --- |
| 최초 등록자 | `FRST_REGIST_ID` |
| 최초 등록 IP | `FRST_REGIST_IP` |
| 최초 등록 일시 | `FRST_REGIST_DT` |
| 최종 수정자 | `LAST_UPDT_ID` |
| 최종 수정 IP | `LAST_UPDT_IP` |
| 최종 수정 일시 | `LAST_UPDT_DT` |

명명 기준의 공유가 모든 테이블에 IP 등 6개 컬럼을 일괄 저장한다는 의미는 아닙니다. 사용자 식별과 등록·수정 시각은 데이터 목적에 맞춰 설계하고, IP는 저장 필요성과 보관 정책이 확인된 경우에만 추가합니다. 백그라운드 작업의 수정자와 IP를 브라우저 세션에서 임의로 가져오거나 사용자 값으로 위장하지 않습니다.

FK 제약과 고유 제약의 이름은 다음 기준을 사용합니다. `FK_<테이블명>_<참조대상>`, `UK_<테이블명>_<업무조건>`처럼 목적을 드러내고 MySQL 길이 제한 안에서 중복되지 않게 작성합니다.

## Java·JPA와 MySQL의 경계

- Java·API 이름은 기존대로 읽기 쉬운 `camelCase`를 사용합니다. DB의 약어를 화면과 API에 강제로 전파하지 않습니다. 예: `completedAt` ↔ `COMPLETED_DT`, `name` ↔ `TRIAGE_RULE_NM`.
- Entity의 `@Table`, `@Column`, 연관관계의 `@JoinColumn`과 필요한 `@JoinTable`에 실제 DB 이름을 명시합니다. JPQL·Repository 메서드는 Java 속성명, 네이티브 SQL·Flyway는 이 문서의 DB 이름을 사용합니다.
- 명시한 이름도 Hibernate의 물리 명명 전략을 거칩니다. JPA 도입 시 `PhysicalNamingStrategyStandardImpl`처럼 명시한 이름을 바꾸지 않는 전략을 사용하고 생성 SQL과 Flyway 정의를 대조합니다. 대문자 이름을 자동으로 소문자로 바꾸는 설정은 적용하지 않습니다. [Hibernate 명명 전략](https://docs.hibernate.org/orm/current/userguide/html_single/#naming)
- MySQL의 디스크 저장 대소문자와 비교 방식은 OS·파일시스템·`lower_case_table_names` 설정에 영향을 받습니다. DDL·매핑·직접 SQL은 항상 동일한 대문자 표기를 사용하고, 실제 메타데이터는 서버의 정규화 결과를 고려해 검증합니다. 이름 규칙을 맞추기 위해 다른 프로젝트가 공유하는 MySQL의 전역 설정을 변경하거나 재초기화하지 않습니다. [MySQL 식별자 대소문자](https://dev.mysql.com/doc/refman/8.4/en/identifier-case-sensitivity.html)
- Spring Session JDBC·Flyway 같은 외부 프레임워크 소유 테이블은 공식 스키마와 계약을 유지하는 예외로 둡니다. 이름을 제품 규칙에 맞추려고 임의로 바꾸지 않습니다.

## 원본에서 그대로 가져오지 않는 기술

이름과 DB 엔진 문법은 구분합니다. Oracle의 `NUMBER`, `VARCHAR2`, `TIMESTAMP WITH TIME ZONE`, `SYSTIMESTAMP`, `SEQ_...` 생성 SQL을 MySQL에 복사하지 않습니다.

제품 PK는 우선 `BIGINT AUTO_INCREMENT`와 JPA `IDENTITY`를 사용하고 이름은 `_SN`을 유지합니다. 문자열은 `VARCHAR`·`TEXT`, 금액은 필요한 정밀도의 `DECIMAL`, 일시는 UTC 기준 `DATETIME(6)`와 시간대가 명확한 Java 타입으로 매핑하는 방향입니다. 실제 MySQL·Hibernate·드라이버 버전으로 저장·조회 왕복을 검증한 후 도입합니다. `DATETIME` 자체가 시간대를 저장한다고 가정하지 않습니다. [MySQL 날짜·시각 타입](https://dev.mysql.com/doc/refman/8.4/en/datetime.html)
