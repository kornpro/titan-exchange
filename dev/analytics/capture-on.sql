-- Kafka 작업자와 ClickHouse 준비를 확인한 뒤 실행합니다. 앞으로 확정되는 사실만 수집합니다.
UPDATE exchange.analytics_capture_settings SET enabled=TRUE WHERE id=1;
