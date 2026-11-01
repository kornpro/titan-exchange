-- 읽기 전용입니다. HTTP 알림의 성공 여부와 Kafka 발송 성공 여부는 다릅니다.
SELECT count(*) AS pending,
       min(command_sequence) AS first_pending_sequence,
       min(last_attempt_at) AS oldest_attempt_at
FROM exchange.kafka_order_deliveries WHERE delivered_at IS NULL;

SELECT command_sequence,attempt_count,last_attempt_uuid,last_attempt_at
FROM exchange.kafka_order_deliveries WHERE delivered_at IS NULL
ORDER BY command_sequence LIMIT 20;

SELECT last_sequence AS last_received_sequence FROM exchange.kafka_order_checkpoint WHERE id=1;
