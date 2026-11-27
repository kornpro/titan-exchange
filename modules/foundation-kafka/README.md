# foundation-kafka

Kafka 연결·발행·offset 확정을 제공하는 기술 라이브러리입니다. 거래소 주문·잔고 클래스를 참조하지 않습니다.

## 최소 사용

호출 순서: 설정 → producer/consumer → send → 업무 완료 후 commitProcessed.

Gradle 의존성: `implementation 'com.titanexchange:foundation-kafka:0.1.0-SNAPSHOT'`.
실행 가능한 예제: [Example.java](../../examples/reuse/kafka/src/main/java/example/Example.java).

## 실패·설정·종료

Future/트랜잭션 결과를 확인하세요. DB/Kafka 원자성을 보장하지 않습니다. 연결 생성자가 닫습니다.

## 변경·검증

이 폴더의 `src/main/java`에서 기술 동작을 고칩니다. 업무 정책은 사용하는 서비스에서 고칩니다.
루트에서 `python3 dev/verify_reuse.py`로 경계·단위 검사와 저장소 밖 독립 소비자를 확인합니다.
[전체 예제/실제 통신 검사 구분](../../examples/reuse/README.md),
[업무 예시와 트랜잭션 설명](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/performance-ha/reusable-modules.md).
