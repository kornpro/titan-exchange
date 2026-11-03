-- 읽기 전용입니다. HTTP 알림의 성공 여부와 Kafka 발송 성공 여부는 다릅니다.
SELECT count(*) AS pending,
       min(command_sequence) AS first_pending_sequence,
       min(last_attempt_at) AS oldest_attempt_at
FROM exchange.kafka_order_deliveries WHERE delivered_at IS NULL;

SELECT command_sequence,attempt_count,last_attempt_uuid,last_attempt_at
FROM exchange.kafka_order_deliveries WHERE delivered_at IS NULL
ORDER BY command_sequence LIMIT 20;

SELECT last_sequence AS last_received_sequence FROM exchange.kafka_order_checkpoint WHERE id=1;

-- source_id가 아래 사건 id입니다. 복구는 현재 관측 범위의 기준 미만 복귀를 뜻합니다.
SELECT id,first_state,last_state,started_at,last_observed_at,recovered_at
FROM exchange.kafka_health_incidents ORDER BY started_at DESC LIMIT 20;

-- dry_run=true이면 affected_count는 삭제 수가 아니라 후보 수입니다.
SELECT id,recorded_at,cutoff,dry_run,affected_count
FROM exchange.kafka_retention_runs ORDER BY recorded_at DESC LIMIT 20;
