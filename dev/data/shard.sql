CREATE SCHEMA IF NOT EXISTS history;
CREATE TABLE IF NOT EXISTS history.node_identity (
    id integer PRIMARY KEY CHECK(id=1), topology text NOT NULL,
    shard_number integer NOT NULL, shard_count integer NOT NULL
);
CREATE TABLE IF NOT EXISTS history.customer_trades (
    actor_id uuid NOT NULL, recorded_at timestamptz NOT NULL,
    trade_id uuid NOT NULL, body jsonb NOT NULL CHECK(jsonb_typeof(body)='object'),
    PRIMARY KEY(actor_id,recorded_at,trade_id)
) PARTITION BY RANGE(recorded_at);
CREATE INDEX IF NOT EXISTS history_trade_time_brin ON history.customer_trades USING brin(recorded_at)
    WITH(pages_per_range=64,autosummarize=on);
CREATE INDEX IF NOT EXISTS history_trade_json_gin ON history.customer_trades USING gin(body jsonb_path_ops);
