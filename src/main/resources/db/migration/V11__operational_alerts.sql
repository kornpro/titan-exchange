-- 경보는 금액을 변경하지 않습니다. 같은 원인에는 같은 경보 ID를 사용합니다.
CREATE TABLE exchange.operational_alerts (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    kind varchar(40) NOT NULL CHECK (kind IN ('BALANCE_MISMATCH','BALANCE_CHECK_ERROR','BALANCE_CHECK_STALLED','OUTBOX_FAILED')),
    source_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    sent_at timestamptz,
    next_attempt_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    attempt_count integer NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    UNIQUE (kind, source_id)
);
CREATE INDEX idx_operational_alert_ready ON exchange.operational_alerts(next_attempt_at,id) WHERE sent_at IS NULL;
