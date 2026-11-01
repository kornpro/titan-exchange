-- HTTP 알림과 Kafka 전달의 성공 여부는 서로 독립적입니다.
CREATE TABLE exchange.kafka_order_deliveries (
    outbox_id uuid PRIMARY KEY REFERENCES exchange.outbox(id),
    command_sequence bigint NOT NULL UNIQUE CHECK (command_sequence > 0),
    attempt_count integer NOT NULL DEFAULT 0,
    last_attempt_uuid uuid,
    last_attempt_at timestamptz,
    delivered_at timestamptz
);
CREATE INDEX kafka_order_pending ON exchange.kafka_order_deliveries(command_sequence)
    WHERE delivered_at IS NULL;

-- 수신 업무의 최소 구현: 이벤트별 주문 결과 보관. 금융 원장을 다시 적용하지 않습니다.
CREATE TABLE exchange.kafka_order_receipts (
    event_id uuid PRIMARY KEY,
    command_sequence bigint NOT NULL UNIQUE,
    body jsonb NOT NULL,
    received_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE exchange.kafka_order_checkpoint (
    id integer PRIMARY KEY CHECK (id=1),
    last_sequence bigint NOT NULL DEFAULT 0
);
INSERT INTO exchange.kafka_order_checkpoint(id) VALUES(1);
