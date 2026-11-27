-- The financial write and its history delivery are committed together. No foreign keys.
CREATE TABLE exchange.history_deliveries (
    recorded_at timestamptz NOT NULL,
    trade_id uuid NOT NULL,
    root_uuid uuid NOT NULL,
    parent_uuid uuid NOT NULL,
    delivered_at timestamptz,
    PRIMARY KEY(recorded_at, trade_id)
);
CREATE INDEX history_deliveries_pending ON exchange.history_deliveries(recorded_at,trade_id)
    WHERE delivered_at IS NULL;
CREATE INDEX history_deliveries_completed ON exchange.history_deliveries(delivered_at)
    WHERE delivered_at IS NOT NULL;
CREATE TABLE exchange.history_topology (
    id integer PRIMARY KEY CHECK(id=1),
    topology text NOT NULL,
    backfill_complete boolean NOT NULL DEFAULT false
);
COMMENT ON TABLE exchange.history_deliveries IS 'At-least-once trade read-model delivery; never used to authorize funds';
