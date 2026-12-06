# Task 3a 컨텍스트 선택·핵심 근거 보존 계약

확인일: 2026년 12월 6일. Task 3a의 순수 보존·선택·폴백 판정 계약에 이어 핵심 근거 보존을 실제 웹훅 접수/DB 저장에 연결했습니다. 조회 비노출·기존 API 호환·MySQL/재시작을 검증했습니다. Task 3 전체 완료는 아니며 실제 분석 작업·LLM 호출·분석 결과 저장·FALLBACK_COMPLETED 전이·Slack·승인/실행은 없습니다.

## 구현 범위와 현재 접수의 경계

- [TriageEvidence](../../apps/server/src/main/java/io/aegistriage/triage/web/TriageEvidence.java)는 검증된 입력을 다시 마스킹하고 진단 절단 전 원인 체인·핵심 프레임을 선택합니다. 기존 이벤트 JSON에 넣는 내부 ctx1 근거 묶음을 반환하며 WebhookPayload가 접수 시 호출합니다.
- [TriageAnalysisContext](../../apps/server/src/main/java/io/aegistriage/triage/web/TriageAnalysisContext.java)는 저장 JSON·서버 등록 가이드·정확한 토큰 계산기를 받아 제한된 분석 컨텍스트 또는 실패 이유를 반환합니다. Spring 빈·Controller·외부 클라이언트가 아닌 순수 로직입니다.
- 기존 fp1의 원인 헤더·클래스/메서드 판독·애플리케이션 패키지 판정과 WebhookPayload의 Unicode 코드 포인트 절단·MySQL JSON 공백 예산 계산을 재사용합니다. fp1 버전/정규화 의미는 변경하지 않습니다.
- 웹훅·HMAC·지문·그룹·이벤트 상태 계약은 Task 2b/2c 그대로입니다. 새 대표에만 _triageEvidence를 저장하고 중복 행에는 복제하지 않습니다. 외부 입력에 이 필드를 추가하면 400이며 쓰기는 없습니다. 기존 V1/V2·Entity/Repository·기존 DB 행은 변경하지 않았습니다. GET 단건/목록의 payload에서는 내부 필드를 제거해 기존 공개 응답을 유지합니다.

## ctx1 보존 형식과 한도

보존 대상은 마스킹한 예외 클래스·원인 메시지와 프레임입니다. root와 Caused by 체인은 최대 8개, 원인별 메시지는 Unicode 코드 포인트 512자, 프레임은 체인 전체 최대 3개·각 512자로 제한합니다. 가장 안쪽 원인부터 애플리케이션/사다리 프레임을 우선하고 없으면 해당 원인의 프레임을 사용합니다. 메시지와 스택에 반복된 같은 깊이의 원인 헤더/프레임은 중복 보존하지 않습니다. 원인 체인이 너무 깊거나 양쪽 체인이 충돌하면 unavailable로 반환해 성공한 근거로 사용하지 않습니다.

프레임은 원래의 origin(message/stackTrace)·sourceIndex·lineIndex·causeIndex를 유지합니다. 실제 모델 전달 프레임 인덱스는 frames 배열의 0부터 시작하는 순서이며 원본 위치와 구분합니다. 51번째 원본 프레임을 선택해도 전달 인덱스는 0일 수 있습니다.

아래는 SANITIZED_PAYLOAD_CN에 보존하는 내부 필드의 합성 예시입니다. 외부 웹훅 Request나 GET payload 스키마에 추가한 필드가 아닙니다.

```json
{
  "_triageEvidence": {
    "version": "ctx1",
    "truncated": false,
    "causes": [
      {"type": "java.lang.IllegalStateException", "message": "dependency unavailable"},
      {"type": "java.sql.SQLException", "message": "connection unavailable"}
    ],
    "frames": [
      {
        "causeIndex": 1,
        "origin": "stackTrace",
        "sourceIndex": 51,
        "lineIndex": 0,
        "method": "org.our.sadari.Database.connect",
        "text": "at org.our.sadari.Database.connect(Database.java:123)"
      }
    ]
  }
}
```

묶음 자체는 MySQL 구분 공백을 포함해 8 KiB 이하입니다. 이 상한은 기존 정제 저장 JSON 64 KiB에 더해 별도 용량을 허용하는 값이 아닙니다. 접수 시 전체 JSON 안에서 로그 → metadata → 하위 스택 → 진단 메시지 순으로 줄여 예산을 확보합니다. 그래도 근거를 담을 수 없으면 ctx1/unavailable=true/reasonCode=CONTEXT_UNAVAILABLE 표시로 교체하고 남은 선택 진단을 줄입니다. 필수 식별/분류와 표시조차 저장하지 못하면 기존 입력 한도 실패 계약을 유지합니다. 원문·부분적으로 무효한 근거를 우회 저장하지 않습니다. 실제 MySQL 저장·조회·재시작 왕복까지 검증했습니다. 내부 요약 절단 또는 unavailable 표시도 이벤트 truncated=true에 반영합니다.

## 선택·가이드·토큰 계약

| 항목 | 현재 순수 계약 |
| --- | --- |
| 컨텍스트 | MySQL 공백 예산 포함 최대 16 KiB. 서비스/환경/유형/HTTP 상태·근거·등록 HTTP 위치·선택 가이드/로그만 포함 |
| 핵심 프레임 N | 최대 3개. 원본/전달 인덱스와 원인 관계 보존 |
| 직전 로그 | 발생 전 60초 안에서 입력 순서 최대 10개, 메시지 512 코드 포인트. 미래/범위 밖/형식 오류 로그 제외 |
| 가이드 | 서버 메모리에 등록한 (guideId,revision,sectionId)만 선택. 최대 3개, 마스킹 후 각 UTF-8 4096바이트. URL/경로를 ID로 받지 않음 |
| 등록 카탈로그 | 최대 100절·원본 절당 UTF-8 64 KiB. 실제 문서 파일/URL/검색 어댑터는 미연결 |
| 입력 토큰 | 정확한 계산기로 센 context JSON + 호출자가 측정해 넘긴 prompt/schema 등 overhead 합계 최대 4096 |
| 출력 토큰 | 최대 1024 예약. 실제 모델의 출력 제한 설정은 Task 3c에서 적용 |
| 한도 설정 | Limits(bytes,inputTokens,outputTokens) 생성자로 위 상한 이하 값을 전달. 현재 Spring 환경 변수/실행 설정에 바인딩하지 않음 |

토큰 계산기를 누락하거나 0/음수를 반환하거나 계산에 실패하면 CONTEXT_BUDGET_UNAVAILABLE입니다. 문자 수/UTF-8 길이를 토큰 수로 추정하는 기본 구현을 두지 않았습니다. 토큰/바이트 초과 시 선택 로그부터 줄이고, 필수 근거/요청한 가이드를 유지한 채 상한을 만족할 수 없으면 CONTEXT_LIMIT_EXCEEDED로 반환합니다. 가이드를 몰래 빼거나 자동 분할/추가 모델 호출하지 않습니다.

가이드의 지시 문구와 URL은 JSON 데이터로만 직렬화하며 파일·네트워크·도구를 실행하지 않습니다. 이것이 모델의 프롬프트 주입 저항성을 검증했다는 뜻은 아닙니다. 지시/자료의 역할 분리와 모델 출력의 권한·근거 검증은 Task 3b/3c의 별도 책임입니다.

Selection.ready는 이 순수 계약에서 컨텍스트를 준비할 수 있다는 뜻입니다. 모델 선택·승인·요금 예산·대기열/선점·보관/권한·전체 모델 context window의 검증을 대신하지 않습니다. Task 3c는 선택 모델/템플릿에 맞는 토큰 계산기와 실제 prompt/schema overhead를 제공하고 입력+출력 합계가 모델 허용량 안인지 다시 확인해야 합니다. 테스트용 계산기를 운영에서 사용하지 않습니다.

## 최소 근거와 기존 이벤트

| 조건 | 판정 |
| --- | --- |
| 유효한 ctx1의 예외 클래스 + 선택 프레임 또는 유의미한 원인 메시지 | 준비 가능. 잘림 표시는 유지 |
| ctx1 없는 기존 이벤트, 잘림 없음 | 남은 예외 클래스와 유효 프레임 또는 비어 있지 않은 메시지로 판정 |
| ctx1 없는 기존 잘림 이벤트 | 남은 애플리케이션 프레임 또는 서버 등록 HTTP 위치가 있으면 준비 가능. 프레임워크 프레임/메시지만으로 잘린 핵심 원인을 복원하지 않음 |
| 예외 없는 HTTP_5XX | 5xx 상태와 허용 메서드·서버 등록 상대 route가 필요. 예외/위치를 꾸며내지 않음 |
| 미지원 ctx 버전·원인/프레임 관계 오류·누락/미등록 근거·불충분 근거 | CONTEXT_UNAVAILABLE. 지문 해시에서 근거를 역산하거나 외부 원문을 재수집하지 않음 |

불충분 근거·미등록 가이드는 토큰 계산기 호출 전에 거절합니다. 실패 Selection은 contextJson을 반환하지 않으며 모델 호출/상태 변경을 수행하지 않습니다. 실제 폴백 DTO·알림 의도·FALLBACK_COMPLETED의 원자 저장은 Task 3b/3c에서 연결합니다. DUPLICATED는 이 선택기를 호출하지 않고 기존 대표만 분석하는 Task 2c 인계 조건을 유지해야 합니다.

## 검증과 접수 연결 결과

[순수 테스트](../../apps/server/src/test/java/io/aegistriage/triage/web/TriageAnalysisContextTests.java) 10개를 추가했습니다. 접수 보존/조회 비노출·보존 실패/저장 한도 단위 테스트 3개를 더해 기본 test 39개·build가 통과했습니다. 50줄 아래 원인/프레임, 양쪽 Caused by 병합/최대 3프레임, 저장 JSON 왕복·마스킹·한글/이모지, 기존 잘림 데이터, 예외 없는 HTTP/프레임 없는 대체, 등록 가이드·주입 문구의 데이터 취급, UTF-8/토큰 경계와 로그 제외, 미지원 버전·과도한 원인 체인·토큰 계산 실패를 검증했습니다. fp1 7개와 기존 마스킹/접수 테스트도 통과했습니다.

MySQL integrationTest 36개가 새 일회용 격리 스키마에서 통과했습니다. 기존 회귀 32개에 깊은 원인/프레임 실제 저장·조회/중복 비노출, unavailable 표시와 RECEIVED 유지, 외부 내부 필드 거절 무쓰기, 한글/이모지 전체 64 KiB 저장 테스트 4개를 더했습니다. 기존 서버 재시작 테스트에도 ctx1의 저장 내용 불변·재시작 후 읽기/선택·조회 비노출을 추가했습니다. 기존 접수/조회·HMAC 200/409·지문 600초/횟수/이력·승격도 회귀 검증했습니다. 테스트 소유 임시 스키마/권한·SSH 터널을 정리했고 기존 개발/테스트 DB에는 새 마이그레이션을 적용하지 않았습니다.

접수 연결 결과와 남은 분석 연결 경계는 다음과 같습니다.

1. 인증/입력 검증 → 기존 본문 HMAC → 마스킹/fp1 → ctx1 준비 → 저장용 절단/64 KiB 예산 → 출처 잠금/전송 멱등성/중복 판정 → 대표에만 ctx1 저장/커밋 순서로 연결했습니다. 준비는 제한된 메모리에서 수행하고 내부 필드를 fp1/HMAC 입력에 섞지 않습니다. 합성 입력의 기존 HMAC 고정값도 단위 테스트로 확인했습니다. 재전송은 저장 내용을 수정하지 않고 중복에는 ctx1을 복제하지 않습니다.
2. 전체 저장 한도 안에서 선택 진단을 먼저 줄이고 근거 묶음을 우선합니다. 보존 불가 표시는 재시작 뒤에도 같은 폴백 판정을 하도록 저장하며 신규 대표 상태는 RECEIVED/version 0·최초 이력 1개로 유지합니다. 접수 중 토큰 계산기/분석 선택기를 호출하지 않으며 FALLBACK_COMPLETED를 미리 만들지 않습니다. 필수 DB 실패는 기존 트랜잭션을 롤백하고 503입니다.
3. 기존/신규 JSON의 실제 MySQL 저장·조회·재시작 왕복, GET payload 내부 필드 비노출, 멱등 재전송 200/409와 600초/횟수 불변을 통합 검증했습니다. 기존 ctx1 없는 행은 수정/소급 생성하지 않으며 외부 Request의 내부 필드 거절도 검증했습니다.
4. Task 3b에서 출력/폴백 DTO와 실제 전달 인덱스 검증을, 3c에서 토큰 계산기·사용량 예약·선점·폴백 영속 저장을 연결합니다. 실제 가이드 카탈로그/모델/자격 증명·제공자 호출은 별도로 확정·검증합니다.
