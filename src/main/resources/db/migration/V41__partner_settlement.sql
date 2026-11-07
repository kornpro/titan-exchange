-- 파트너가 보유한 내부 잔고를 외부 모의 금융기관으로 정산하는 별도 업무입니다.
ALTER TABLE exchange.partner_keys ADD COLUMN can_settle boolean NOT NULL DEFAULT false;
ALTER TABLE exchange.commands DROP CONSTRAINT commands_command_type_check;
ALTER TABLE exchange.commands ADD CONSTRAINT commands_command_type_check CHECK(command_type IN (
 'PLACE_ORDER','CANCEL_ORDER','PAUSE_MARKET','RESUME_MARKET','UPDATE_MARKET_RULES',
 'BLOCK_ACCOUNT','UNBLOCK_ACCOUNT','TEST_FUNDING','OBSERVE_DEPOSIT','CREDIT_DEPOSIT',
 'REQUEST_WITHDRAWAL','APPROVE_WITHDRAWAL','REJECT_WITHDRAWAL','CANCEL_WITHDRAWAL',
 'CLAIM_WITHDRAWAL','RECORD_WITHDRAWAL_RESULT',
 'REQUEST_SETTLEMENT','DECIDE_SETTLEMENT','CLAIM_SETTLEMENT','REPORT_SETTLEMENT'));
ALTER TABLE exchange.ledger_transactions DROP CONSTRAINT ledger_transactions_type_check;
ALTER TABLE exchange.ledger_transactions ADD CONSTRAINT ledger_transactions_type_check CHECK(type IN (
 'ORDER_RESERVE','TRADE_SETTLEMENT','RESERVATION_RELEASE','ORDER_CANCEL_RELEASE','TEST_FUNDING',
 'DEPOSIT_CREDIT','WITHDRAWAL_RESERVE','WITHDRAWAL_RELEASE','WITHDRAWAL_SETTLE','BITCOIN_MINING_FEE',
 'SETTLEMENT_RESERVE','SETTLEMENT_PAY','SETTLEMENT_RELEASE'));

CREATE TABLE exchange.settlement_profiles (
 partner_id uuid NOT NULL REFERENCES exchange.partners(id),
 asset_code varchar(20) NOT NULL REFERENCES exchange.assets(code),
 beneficiary varchar(100) NOT NULL CHECK(beneficiary ~ '^sim-[a-z0-9-]{1,90}$'),
 fee exchange.decimal_amount NOT NULL CHECK(fee>=0),
 minimum exchange.decimal_amount NOT NULL CHECK(minimum>0),
 maximum exchange.decimal_amount NOT NULL CHECK(maximum>=minimum),
 zone_id varchar(80) NOT NULL,
 cutoff time NOT NULL,
 enabled boolean NOT NULL,
 PRIMARY KEY(partner_id,asset_code)
);
CREATE TABLE exchange.partner_settlements (
 id uuid PRIMARY KEY,
 partner_id uuid NOT NULL REFERENCES exchange.partners(id),
 account_id uuid NOT NULL REFERENCES exchange.accounts(id),
 clearing_account_id uuid NOT NULL REFERENCES exchange.accounts(id),
 fee_account_id uuid NOT NULL REFERENCES exchange.accounts(id),
 asset_code varchar(20) NOT NULL REFERENCES exchange.assets(code),
 request_command_id uuid NOT NULL UNIQUE REFERENCES exchange.commands(id),
 last_command_id uuid NOT NULL REFERENCES exchange.commands(id),
 amount exchange.decimal_amount NOT NULL CHECK(amount>0),
 fee exchange.decimal_amount NOT NULL CHECK(fee>=0),
 beneficiary varchar(100) NOT NULL,
 zone_id varchar(80) NOT NULL,
 business_date date NOT NULL,
 submit_before timestamptz NOT NULL,
 due_at timestamptz NOT NULL,
 status varchar(20) NOT NULL CHECK(status IN ('REQUESTED','APPROVED','UNKNOWN','PARTIAL','CONFIRMED','REJECTED','CANCELED','REVIEW')),
 paid exchange.decimal_amount NOT NULL DEFAULT 0 CHECK(paid>=0 AND paid<=amount),
 charged_fee exchange.decimal_amount NOT NULL DEFAULT 0 CHECK(charged_fee>=0 AND charged_fee<=fee),
 reserved_amount exchange.decimal_amount NOT NULL CHECK(reserved_amount>=0),
 provider_id varchar(128),
 completed_at timestamptz,
 attempts integer NOT NULL DEFAULT 0,
 owner uuid,
 lease_until timestamptz,
 next_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 check_status varchar(20) NOT NULL DEFAULT 'PENDING' CHECK(check_status IN ('PENDING','MATCH','MISMATCH','UNAVAILABLE')),
 root_uuid uuid NOT NULL,
 parent_uuid uuid NOT NULL,
 created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CHECK((owner IS NULL)=(lease_until IS NULL)),
 CHECK(paid+charged_fee+reserved_amount<=amount+fee)
);
CREATE INDEX settlement_partner_page ON exchange.partner_settlements(partner_id,business_date,id);
CREATE INDEX settlement_admin_page ON exchange.partner_settlements(business_date,id);
CREATE INDEX settlement_due ON exchange.partner_settlements(next_at,id)
 WHERE status IN ('APPROVED','UNKNOWN','PARTIAL') OR check_status='PENDING';
CREATE INDEX settlement_pending_partner ON exchange.partner_settlements(partner_id) WHERE reserved_amount>0;
CREATE INDEX settlement_reservations ON exchange.partner_settlements(account_id,asset_code) WHERE reserved_amount>0;
CREATE TABLE exchange.settlement_attempts (
 id uuid PRIMARY KEY,
 settlement_id uuid NOT NULL REFERENCES exchange.partner_settlements(id),
 command_id uuid NOT NULL REFERENCES exchange.commands(id),
 outcome varchar(20) NOT NULL DEFAULT 'STARTED',
 started_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 finished_at timestamptz
);
CREATE INDEX settlement_attempt_history ON exchange.settlement_attempts(settlement_id,started_at,id);
CREATE TABLE exchange.settlement_checks (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 settlement_id uuid NOT NULL REFERENCES exchange.partner_settlements(id),
 command_id uuid NOT NULL REFERENCES exchange.commands(id),
 verdict varchar(20) NOT NULL,
 observation text NOT NULL,
 recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX settlement_check_history ON exchange.settlement_checks(settlement_id,id);
CREATE TABLE exchange.settlement_audit (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 partner_id uuid NOT NULL REFERENCES exchange.partners(id),
 settlement_id uuid REFERENCES exchange.partner_settlements(id),
 admin_id uuid NOT NULL REFERENCES exchange.admins(id),
 action varchar(40) NOT NULL,
 reason varchar(300) NOT NULL,
 details text NOT NULL,
 recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO exchange.admin_permissions(code,description) VALUES('SETTLEMENT_MANAGE','모의 파트너 정산 정책·승인·대사');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
 SELECT id,'SETTLEMENT_MANAGE' FROM exchange.admin_roles WHERE code='SUPERADMIN';

-- 이전 명령의 JSON은 바꾸지 않고 새 정산 상태만 금융 재생에 포함합니다.
CREATE OR REPLACE VIEW exchange.financial_replay_commands AS
SELECT c.command_sequence AS sequence,
 (jsonb_build_object(
 'command',to_jsonb(c), 'response',r.response_body,
 'operations',COALESCE((SELECT jsonb_agg(jsonb_build_object(
   'transaction',to_jsonb(t),
   'entries',COALESCE((SELECT jsonb_agg(to_jsonb(e) ORDER BY e.entry_index)
      FROM exchange.ledger_entries e WHERE e.recorded_at=t.recorded_at AND e.ledger_transaction_id=t.id),'[]'::jsonb)
 ) ORDER BY t.operation_index) FROM exchange.ledger_transactions t
 WHERE t.recorded_at=c.recorded_at AND t.command_id=c.id),'[]'::jsonb),
 'orders',COALESCE((SELECT jsonb_agg(to_jsonb(o) ORDER BY o.id) FROM exchange.orders o WHERE o.last_command_id=c.id),'[]'::jsonb),
 'withdrawals',COALESCE((SELECT jsonb_agg(to_jsonb(w) ORDER BY w.id) FROM exchange.withdrawals w WHERE w.last_command_id=c.id),'[]'::jsonb)
 ) || CASE WHEN EXISTS(SELECT 1 FROM exchange.partner_settlements s WHERE s.last_command_id=c.id)
 THEN jsonb_build_object('settlements',(SELECT jsonb_agg(to_jsonb(s) ORDER BY s.id)
 FROM exchange.partner_settlements s WHERE s.last_command_id=c.id)) ELSE '{}'::jsonb END)::text AS body
FROM exchange.commands c LEFT JOIN exchange.command_results r ON r.command_id=c.id;
