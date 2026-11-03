CREATE INDEX kafka_delivered_retention ON exchange.kafka_order_deliveries(delivered_at,outbox_id)
    WHERE delivered_at IS NOT NULL;
CREATE TABLE exchange.kafka_retention_runs (
    id uuid PRIMARY KEY,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cutoff timestamptz NOT NULL,
    dry_run boolean NOT NULL,
    affected_count integer NOT NULL CHECK(affected_count BETWEEN 0 AND 100)
);
