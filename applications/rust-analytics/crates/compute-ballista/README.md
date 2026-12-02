# compute-ballista

거래소를 모르는 원격 계산 모듈입니다. connect→register_csv 또는 register_parquet→query 순서입니다. SQL은 개발자가 관리하며 작은 결과만 collect해야 합니다. 예제 examples/reuse.rs는 거래 모듈 없이 10+20을 계산합니다.

[전체 실행·실패·재사용 설명](../../README.md)
