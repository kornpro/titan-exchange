-- 파트너 인증과 금융 계정은 별개입니다. 전용 CUSTOMER principal은 고객 JWT에 노출하지 않습니다.
CREATE TABLE exchange.partners (
 id uuid PRIMARY KEY,
 code varchar(40) NOT NULL UNIQUE CHECK (code ~ '^[a-z0-9-]{3,40}$'),
 principal_id uuid NOT NULL UNIQUE REFERENCES exchange.principals(id),
 enabled boolean NOT NULL DEFAULT true,
 requests_per_minute integer NOT NULL CHECK (requests_per_minute BETWEEN 1 AND 10000),
 callback_url varchar(1000) NOT NULL,
 callback_key_id varchar(64) NOT NULL,
 created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE exchange.partner_keys (
 id uuid PRIMARY KEY,
 partner_id uuid NOT NULL REFERENCES exchange.partners(id),
 token_hash char(64) NOT NULL,
 can_read boolean NOT NULL,
 can_write boolean NOT NULL,
 valid_until timestamptz NOT NULL,
 revoked_at timestamptz,
 created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX partner_keys_partner ON exchange.partner_keys(partner_id,created_at,id);
CREATE TABLE exchange.partner_rate_limits (
 partner_id uuid PRIMARY KEY REFERENCES exchange.partners(id),
 window_start timestamptz NOT NULL,
 request_count integer NOT NULL
);
CREATE TABLE exchange.partner_audit (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 partner_id uuid NOT NULL REFERENCES exchange.partners(id),
 admin_id uuid NOT NULL REFERENCES exchange.admins(id),
 action varchar(40) NOT NULL,
 reason varchar(300) NOT NULL,
 recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX partner_audit_partner ON exchange.partner_audit(partner_id,id);

CREATE TABLE exchange.partner_callbacks (
 command_id uuid PRIMARY KEY REFERENCES exchange.commands(id),
 partner_id uuid NOT NULL REFERENCES exchange.partners(id),
 body text NOT NULL,
 root_uuid uuid NOT NULL,
 parent_uuid uuid NOT NULL,
 status varchar(16) NOT NULL DEFAULT 'READY' CHECK(status IN ('READY','PROCESSING','RETRY','SUCCEEDED','FAILED')),
 attempts integer NOT NULL DEFAULT 0,
 next_attempt_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 owner uuid,
 lease_until timestamptz,
 last_http_status integer,
 updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX partner_callbacks_due ON exchange.partner_callbacks(next_attempt_at,command_id)
 WHERE status IN ('READY','RETRY','PROCESSING');
CREATE INDEX partner_callbacks_partner ON exchange.partner_callbacks(partner_id,command_id);

-- 고객 결과와 분리된 파트너 전달 기록. 저장 실패 시 금융 트랜잭션도 함께 롤백합니다.
CREATE FUNCTION exchange.enqueue_partner_callback() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 INSERT INTO exchange.partner_callbacks(command_id,partner_id,body,root_uuid,parent_uuid)
 SELECT c.id,p.id,jsonb_build_object('eventId',c.id,'requestId',c.request_id,'result',NEW.response_body)::text,
        c.root_uuid,c.execution_uuid
 FROM exchange.commands c JOIN exchange.partners p ON p.principal_id=c.actor_id
 WHERE c.id=NEW.command_id AND c.command_type IN ('PLACE_ORDER','CANCEL_ORDER')
 ON CONFLICT DO NOTHING;
 RETURN NEW;
END $$;
CREATE TRIGGER enqueue_partner_callback AFTER INSERT ON exchange.command_results
 FOR EACH ROW EXECUTE FUNCTION exchange.enqueue_partner_callback();

INSERT INTO exchange.admin_permissions(code,description) VALUES ('PARTNER_MANAGE','파트너 계정·키·콜백 관리');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
 SELECT id,'PARTNER_MANAGE' FROM exchange.admin_roles WHERE code='SUPERADMIN';

CREATE TABLE exchange.partner_callback_attempts (
 command_id uuid NOT NULL REFERENCES exchange.partner_callbacks(command_id),
 attempt integer NOT NULL,
 execution_uuid uuid NOT NULL UNIQUE,
 started_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 finished_at timestamptz,
 outcome varchar(20),
 http_status integer,
 PRIMARY KEY(command_id,attempt,execution_uuid)
);
