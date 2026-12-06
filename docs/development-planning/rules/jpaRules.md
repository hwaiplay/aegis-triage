# JPA 사용 규칙

Spring Data JPA·Hibernate의 Entity·Repository·JPQL·영속성 테스트에 적용합니다. 로파이 아뜰리에의 공통 ORM 기준을 이 서버에 맞게 이관했습니다. [Java 규칙](javaRules.md), [SQL 규칙](sqlRules.md), [DB 명명 규칙](databaseNamingRules.md)을 함께 따릅니다. 현재 구현·검증 범위는 [기술 스택](../01-tech-stack.md)과 [Task 2a 저장 구현](../08-task-2a-persistence.md)을 따르며 규칙만으로 후속 기능을 선행 구현하지 않습니다.

## Entity와 DTO

- Entity는 저장 상태와 업무상 허용되는 상태 변경을 표현합니다. 요청·응답 DTO와 분리하고, 하나의 VO를 Entity·입력·출력·조회 조건으로 겸용하지 않습니다.
- 프록시를 사용할 Entity는 final이 아닌 일반 클래스로 작성하고 `protected` 기본 생성자를 둡니다. record는 불변 DTO에 사용하며 Entity에 사용하지 않습니다.
- 식별자·업무상 필수 값·제약을 분명히 하고 이름과 매핑은 [DB 명명 규칙](databaseNamingRules.md)을 따릅니다. 자동 증가 PK는 `Long`으로 표현하고 생성 전 식별자 부재를 구분합니다.
- Entity에 Lombok `@Data` 등으로 전체 필드의 setter·`toString`·`equals`·`hashCode`를 자동 생성하지 않습니다. 연관관계 순환, 지연 로딩, 비밀값 노출과 생성 전후 식별자 변경을 고려합니다. 실제 필요가 있을 때 동등성 기준을 정하고 프록시·저장 전후 상태를 검증합니다. [Hibernate Entity 동등성](https://docs.hibernate.org/orm/current/userguide/html_single/#mapping-model-pojo-equalshashcode)
- 컬렉션은 null 대신 빈 컬렉션으로 시작합니다. 양방향 연관관계는 꼭 필요한 경우에만 두고, 추가·제거 메서드에서 양쪽 참조를 함께 맞춥니다.

## 값과 연관관계

- 연관관계의 소유자와 FK 컬럼을 명시합니다. 지연 로딩을 중심으로 필요한 API 응답 데이터를 조회 범위 안에서 준비하고, JSON 직렬화나 로그 출력이 연관관계 조회를 유발하지 않게 합니다.
- `CascadeType.ALL`·`orphanRemoval`은 생명주기가 완전히 같은 자식에만 근거를 두고 적용합니다. 여러 트리아지 작업에서 참조하는 입력·근거·파일은 한 작업 삭제에 따라 연쇄 삭제하지 않습니다.
- 상태 enum은 문자열로 저장하고 `_CD`에 매핑합니다. ordinal 저장과 값의 뜻을 바꾸는 이름 변경을 피하고 기존 데이터 변경이 필요하면 Flyway로 처리합니다.
- `_YN`은 명시적인 변환기로 Java boolean과 DB `Y`·`N`을 연결합니다. null·미지의 문자열을 조용히 `false`로 바꾸지 않고 허용 여부를 정합니다. 변환기는 필요한 컬럼에 명시적으로 적용하며 모든 Boolean 컬럼을 무조건 바꾸지 않습니다.
- 시각은 시스템 기본 시간대에 의존하지 않습니다. 접수·분석 완료·만료 시각의 의미를 나누고 UTC 저장·한국 시간 표시와 소수초 정밀도를 실제 MySQL에서 검증합니다.
- 공통 등록·수정 정보가 실제 반복될 때 `@MappedSuperclass`·Auditing을 검토합니다. 현재 세션을 Entity나 Entity Listener가 직접 참조해 사용자·IP·권한을 결정하지 않습니다.

## 조회·페이징

- Repository는 필요한 데이터만 조회합니다. 사용자별 대상은 소유자 조건을 포함하고, 클라이언트가 넘긴 사용자 번호로 소유권을 대체하지 않습니다.
- 단순 조건은 파생 메서드·JPQL, API별 필요한 데이터는 DTO projection·fetch join·EntityGraph 중 목적에 맞는 수단을 사용합니다. 문제를 피하려고 모든 관계를 EAGER로 바꾸지 않습니다.
- 목록의 데이터 쿼리와 count 쿼리에 같은 소유권·필터를 적용합니다. 최대 페이지 크기와 안정적인 정렬 기준을 정합니다.
- 컬렉션 fetch join과 페이징을 함께 사용해 메모리 페이징·누락·중복이 생기지 않게 합니다. 필요하면 ID를 먼저 페이지 조회하고 상세를 별도 조회합니다. 전체 개수가 필요하지 않으면 Slice나 제한 조회를 검토합니다. [Spring Data JPA 쿼리](https://docs.spring.io/spring-data/jpa/reference/jpa/query-methods.html)
- N+1은 반복 수동 조회로만 바꾸지 말고 SQL 수와 데이터 규모로 확인합니다. 조회를 줄였다는 이유만으로 실제 지연 시간이 개선됐다고 단정하지 않습니다.

## 변경·트랜잭션·작업 상태

- Service에서 필요한 DB 처리만 트랜잭션으로 묶습니다. 관리 상태 Entity의 변경 감지를 이해하고 불필요한 `saveAndFlush`나 매 단계 `flush`를 넣지 않습니다. 저장 호출이 외부 작업 완료까지 보장한다고 보지 않습니다. [Spring Data JPA 트랜잭션](https://docs.spring.io/spring-data/jpa/reference/jpa/transactions.html)
- 트랜잭션 메서드를 같은 객체 내부에서 호출하는 것만으로 새 트랜잭션·다른 전파 속성이 적용된다고 가정하지 않습니다. 작업 실행과 상태 변경 경계는 실제 Spring 호출 경로에서 검증합니다. [Spring 트랜잭션 프록시](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html)
- 벌크 JPQL·직접 SQL 변경은 관리 중인 Entity와 상태가 달라질 수 있습니다. flush·clear 또는 재조회 시점을 명시하고 오래된 Entity를 응답·후속 판단에 재사용하지 않습니다. [벌크 변경 쿼리](https://docs.spring.io/spring-data/jpa/reference/jpa/query-methods.html#jpa.modifying-queries)
- 버전 충돌은 사용자에게 최신 상태 재확인으로 안내합니다. 유료 호출·외부 데이터 변경 전체를 낙관적 잠금 재시도에 포함하지 않습니다.
- 작업 선점·상태 전환은 조건부 변경과 영향 행 수로 성공 여부를 판단합니다. 같은 작업을 여러 실행기가 처리하지 않도록 하고, 선점 후 실행·외부 결과 확인은 DB 잠금 밖에서 수행합니다.
- DB 기록과 파일 삭제는 하나의 원자 작업이 아닙니다. 파일별 삭제 대상·사용 중 여부·경로를 검증하고 실제 파일 정리 결과와 메타데이터를 재시도 가능한 상태로 맞춥니다. 입력·결과·근거의 보관 기간과 삭제 범위가 확정되기 전 자동 정리를 구현하지 않습니다.

## 검증

- 격리된 MySQL에서 Flyway → 매핑 검증 → 저장·조회 왕복을 확인합니다. H2의 호환 모드만으로 MySQL 잠금·식별자·시간·DDL이 검증됐다고 보지 않습니다.
- 대문자 이름·`_SN` PK/FK·`Y/N` 변환·시각 정밀도·소유권·중복 제약·페이징·버전 충돌·작업 선점을 검증합니다. 운영 MySQL 접속이나 업그레이드를 테스트 단계에 넣지 않습니다.
- JPA 테스트는 flush·clear·재조회 또는 별도 트랜잭션으로 실제 SQL 실행과 DB 제약을 확인합니다. 롤백되는 테스트 안에서만 성공하고 실제 커밋 시 실패하는 경로가 없는지 확인합니다.

## 커밋과 외부 작업의 인계

- DB에 기록이 커밋되기 전에 새 스레드·비동기 이벤트가 작업을 읽거나 외부 변경을 시작하지 않게 합니다. @TransactionalEventListener의 AFTER_COMMIT은 실행 시점 제어이며 재시작 후 전달·재처리를 보장하는 영속 큐가 아닙니다.
- 커밋 뒤 작업 유실이 허용되지 않는 기능은 작업·전송 의도를 DB에 함께 보관하고 재기동 시 다시 확인할 수 있게 설계합니다. 메모리 이벤트만으로 성공을 보장하지 않습니다. 특정 outbox 라이브러리·브로커를 미리 추가하지 않습니다.
- 작업 재선점을 지원하면 상태 변경 조건에 현재 실행의 식별자나 버전을 포함합니다. 취소되거나 재선점된 뒤 도착한 이전 실행 결과가 새 상태를 덮어쓰지 않는지 검증합니다.

근거: [Spring 트랜잭션 이벤트](https://docs.spring.io/spring-framework/reference/data-access/transaction/event.html). 영속 인계와 이전 실행 결과의 충돌 방지는 해당 기능에 적용할 프로젝트 설계 기준입니다.
