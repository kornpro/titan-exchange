-- OTP 원문은 저장하지 않습니다. 암호화 키는 DB 밖에서 주입합니다.
CREATE TABLE exchange.customer_otp (
 actor_id uuid PRIMARY KEY REFERENCES exchange.principals(id),
 encrypted_secret text NOT NULL,
 confirmed boolean NOT NULL DEFAULT false,
 expires_at timestamptz NOT NULL,
 created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 last_step bigint NOT NULL DEFAULT -1,
 failures integer NOT NULL DEFAULT 0,
 failure_until timestamptz
);
CREATE TABLE exchange.withdrawal_address_owners (
 actor_id uuid PRIMARY KEY REFERENCES exchange.principals(id)
);
CREATE TABLE exchange.withdrawal_addresses (
 id uuid PRIMARY KEY,
 actor_id uuid NOT NULL REFERENCES exchange.withdrawal_address_owners(actor_id),
 asset varchar(20) NOT NULL REFERENCES exchange.assets(code),
 network varchar(30) NOT NULL REFERENCES exchange.transfer_networks(code),
 address varchar(104) NOT NULL,
 memo varchar(128) NOT NULL,
 label varchar(60) NOT NULL,
 available_at timestamptz NOT NULL,
 created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 revoked_at timestamptz
);
CREATE UNIQUE INDEX withdrawal_addresses_active ON exchange.withdrawal_addresses(actor_id,asset,network,address,memo) WHERE revoked_at IS NULL;
CREATE INDEX withdrawal_addresses_owner ON exchange.withdrawal_addresses(actor_id,created_at,id);
-- 앱 안의 보안 알림함과 감사 이력이 같은 확정 기록을 사용합니다.
CREATE TABLE exchange.withdrawal_security_events (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 actor_id uuid NOT NULL REFERENCES exchange.principals(id),
 address_id uuid REFERENCES exchange.withdrawal_addresses(id),
 event varchar(40) NOT NULL,
 root_uuid varchar(36),execution_uuid varchar(36),
 created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX withdrawal_security_events_owner ON exchange.withdrawal_security_events(actor_id,id);
CREATE FUNCTION exchange.protect_withdrawal_security_events() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'withdrawal security events are append only'; END $$;
CREATE TRIGGER protect_withdrawal_security_events BEFORE UPDATE OR DELETE ON exchange.withdrawal_security_events
 FOR EACH ROW EXECUTE FUNCTION exchange.protect_withdrawal_security_events();
