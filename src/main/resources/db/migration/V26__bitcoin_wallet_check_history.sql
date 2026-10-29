CREATE TABLE exchange.bitcoin_wallet_check_runs (
  sequence bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  id uuid NOT NULL UNIQUE,
  checked_at timestamptz NOT NULL,
  status varchar(32) NOT NULL CHECK (status IN ('MATCH','MISMATCH','IN_PROGRESS','REVIEW_REQUIRED','BASELINE_REQUIRED','UNAVAILABLE')),
  result_json jsonb NOT NULL,
  root_uuid uuid NOT NULL,
  alert_enqueued boolean NOT NULL
);
CREATE TABLE exchange.bitcoin_wallet_check_schedule (
  id integer PRIMARY KEY CHECK (id=1),
  next_run_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
  revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0),
  unavailable_count integer NOT NULL DEFAULT 0 CHECK (unavailable_count BETWEEN 0 AND 3),
  incident_status varchar(32) CHECK (incident_status IN ('MISMATCH','REVIEW_REQUIRED','UNAVAILABLE'))
);
INSERT INTO exchange.bitcoin_wallet_check_schedule(id) VALUES(1);
ALTER TABLE exchange.operational_alerts DROP CONSTRAINT operational_alerts_kind_check;
ALTER TABLE exchange.operational_alerts ADD CONSTRAINT operational_alerts_kind_check CHECK (kind IN (
 'BALANCE_MISMATCH','BALANCE_CHECK_ERROR','BALANCE_CHECK_STALLED','OUTBOX_FAILED',
 'WITHDRAWAL_STALLED','WITHDRAWAL_LEASE_EXPIRED','WITHDRAWAL_REPEATED_UNKNOWN',
 'TRANSFER_MISMATCH','TRANSFER_CHECK_ERROR','TRANSFER_CHECK_STALLED','JWKS_FETCH_FAILURE',
 'BITCOIN_WALLET_MISMATCH','BITCOIN_WALLET_REVIEW','BITCOIN_WALLET_UNAVAILABLE'));
