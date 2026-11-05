CREATE TABLE exchange.balance_decision_replay (
    sequence bigint PRIMARY KEY,
    command_id uuid NOT NULL UNIQUE REFERENCES exchange.commands(id),
    body text NOT NULL CHECK(octet_length(body)<=2000000),
    checksum text NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
