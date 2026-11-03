-- 같은 장애가 계속될 때는 한 사건으로 묶고 복구도 같은 사건 번호로 알립니다.
CREATE TABLE exchange.kafka_health_incidents (
    id uuid PRIMARY KEY,
    first_state varchar(120) NOT NULL,
    last_state varchar(120) NOT NULL,
    started_at timestamptz NOT NULL,
    last_observed_at timestamptz NOT NULL,
    recovered_at timestamptz
);
CREATE INDEX kafka_health_incidents_started ON exchange.kafka_health_incidents(started_at DESC);
CREATE TABLE exchange.kafka_health_checkpoint (
    id integer PRIMARY KEY CHECK(id=1),
    incident_id uuid REFERENCES exchange.kafka_health_incidents(id),
    last_observed_at timestamptz
);
INSERT INTO exchange.kafka_health_checkpoint(id) VALUES(1);
ALTER TABLE exchange.operational_alerts DROP CONSTRAINT operational_alerts_kind_check;
ALTER TABLE exchange.operational_alerts ADD CONSTRAINT operational_alerts_kind_check CHECK (kind IN (
 'BALANCE_MISMATCH','BALANCE_CHECK_ERROR','BALANCE_CHECK_STALLED','OUTBOX_FAILED',
 'WITHDRAWAL_STALLED','WITHDRAWAL_LEASE_EXPIRED','WITHDRAWAL_REPEATED_UNKNOWN',
 'TRANSFER_MISMATCH','TRANSFER_CHECK_ERROR','TRANSFER_CHECK_STALLED','JWKS_FETCH_FAILURE',
 'BITCOIN_WALLET_MISMATCH','BITCOIN_WALLET_REVIEW','BITCOIN_WALLET_UNAVAILABLE',
 'KAFKA_HEALTH_ATTENTION','KAFKA_HEALTH_RECOVERED'));
