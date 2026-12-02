# market-analysis

거래 업무만 담당합니다. summarize → trade_schema → 입력 검증 SQL → 시장 집계 SQL 순서로 읽습니다. ID 중복·빈 값·음수는 집계를 실패시킵니다. 금액은 Decimal(30,8), 결과는 문자열입니다. 새 업무의 SQL은 이 모듈 또는 별도 업무 crate에 둡니다. HTTP나 로그 초기화는 하지 않습니다.

[전체 실행·장애·재사용 설명](../../README.md)
