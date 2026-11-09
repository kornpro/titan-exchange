-- 고정 견적/RFQ 모의 Ramp. 체결·입금·외부 지급을 각 단계의 근거로 구분합니다.
ALTER TABLE exchange.partner_keys ADD COLUMN can_ramp boolean NOT NULL DEFAULT false;
ALTER TABLE exchange.commands DROP CONSTRAINT commands_command_type_check;
ALTER TABLE exchange.commands ADD CONSTRAINT commands_command_type_check CHECK(command_type IN (
 'PLACE_ORDER','CANCEL_ORDER','PAUSE_MARKET','RESUME_MARKET','UPDATE_MARKET_RULES',
 'BLOCK_ACCOUNT','UNBLOCK_ACCOUNT','TEST_FUNDING','OBSERVE_DEPOSIT','CREDIT_DEPOSIT',
 'REQUEST_WITHDRAWAL','APPROVE_WITHDRAWAL','REJECT_WITHDRAWAL','CANCEL_WITHDRAWAL',
 'CLAIM_WITHDRAWAL','RECORD_WITHDRAWAL_RESULT',
 'REQUEST_SETTLEMENT','DECIDE_SETTLEMENT','CLAIM_SETTLEMENT','REPORT_SETTLEMENT','RAMP_QUOTE','RAMP_ACCEPT','RAMP_CANCEL','RAMP_TRADE','RAMP_CLAIM','RAMP_REPORT','RAMP_RESUME','RAMP_CHECK','RAMP_REFUND'));
ALTER TABLE exchange.ledger_transactions DROP CONSTRAINT ledger_transactions_type_check;
ALTER TABLE exchange.ledger_transactions ADD CONSTRAINT ledger_transactions_type_check CHECK(type IN (
 'ORDER_RESERVE','TRADE_SETTLEMENT','RESERVATION_RELEASE','ORDER_CANCEL_RELEASE','TEST_FUNDING',
 'DEPOSIT_CREDIT','WITHDRAWAL_RESERVE','WITHDRAWAL_RELEASE','WITHDRAWAL_SETTLE','BITCOIN_MINING_FEE',
 'SETTLEMENT_RESERVE','SETTLEMENT_PAY','SETTLEMENT_RELEASE','RAMP_RESERVE','RAMP_RELEASE','RAMP_FUND','RAMP_TRADE','RAMP_PAY','RAMP_REFUND'));


CREATE TABLE exchange.ramp_profiles (
 partner_id uuid NOT NULL REFERENCES exchange.partners(id),
 market_id uuid NOT NULL REFERENCES exchange.markets(id),
 liquidity_account_id uuid NOT NULL REFERENCES exchange.accounts(id),
 price exchange.decimal_amount NOT NULL CHECK(price>0),
 fee exchange.decimal_amount NOT NULL CHECK(fee>=0),
 minimum_quote exchange.decimal_amount NOT NULL CHECK(minimum_quote>0),
 maximum_quote exchange.decimal_amount NOT NULL CHECK(maximum_quote>=minimum_quote),
 quote_seconds integer NOT NULL CHECK(quote_seconds BETWEEN 10 AND 300),
 funding_seconds integer NOT NULL CHECK(funding_seconds BETWEEN 30 AND 900),
 source varchar(100) NOT NULL CHECK(source ~ '^sim-[a-z0-9-]{1,90}$'),
 beneficiary varchar(100) NOT NULL CHECK(beneficiary ~ '^sim-[a-z0-9-]{1,90}$'),
 approved boolean NOT NULL, enabled boolean NOT NULL,
 PRIMARY KEY(partner_id,market_id)
);
CREATE TABLE exchange.ramps (
 id uuid PRIMARY KEY,
 partner_id uuid NOT NULL REFERENCES exchange.partners(id),
 account_id uuid NOT NULL REFERENCES exchange.accounts(id),
 market_id uuid NOT NULL REFERENCES exchange.markets(id),
 liquidity_account_id uuid NOT NULL REFERENCES exchange.accounts(id),
 clearing_account_id uuid NOT NULL REFERENCES exchange.accounts(id),
 fee_account_id uuid NOT NULL REFERENCES exchange.accounts(id),
 direction varchar(3) NOT NULL CHECK(direction IN ('ON','OFF')),
 input_asset varchar(20) NOT NULL REFERENCES exchange.assets(code),
 output_asset varchar(20) NOT NULL REFERENCES exchange.assets(code),
 fee_asset varchar(20) NOT NULL REFERENCES exchange.assets(code),
 input_amount exchange.decimal_amount NOT NULL CHECK(input_amount>0),
 output_amount exchange.decimal_amount NOT NULL CHECK(output_amount>0),
 liquidity_amount exchange.decimal_amount NOT NULL CHECK(liquidity_amount>0),
 price exchange.decimal_amount NOT NULL CHECK(price>0),
 fee exchange.decimal_amount NOT NULL CHECK(fee>=0),
 source varchar(100) NOT NULL, beneficiary varchar(100) NOT NULL,
 expires_at timestamptz NOT NULL, funding_seconds integer NOT NULL,
 funding_due_at timestamptz,
 status varchar(24) NOT NULL CHECK(status IN ('QUOTED','FUNDING','READY_TRADE','PAYOUT','REFUND','COMPLETED','REFUNDED','EXPIRED','CANCELED','PAYOUT_REJECTED','REVIEW')),
 phase varchar(12) NOT NULL DEFAULT 'FUNDING' CHECK(phase IN ('FUNDING','PAYOUT','REFUND')),
 funded exchange.decimal_amount NOT NULL DEFAULT 0 CHECK(funded>=0 AND funded<=input_amount),
 paid exchange.decimal_amount NOT NULL DEFAULT 0 CHECK(paid>=0 AND paid<=output_amount),
 refunded exchange.decimal_amount NOT NULL DEFAULT 0 CHECK(refunded>=0 AND refunded<=funded),
 input_reserved exchange.decimal_amount NOT NULL DEFAULT 0 CHECK(input_reserved>=0),
 output_reserved exchange.decimal_amount NOT NULL DEFAULT 0 CHECK(output_reserved>=0),
 liquidity_reserved exchange.decimal_amount NOT NULL DEFAULT 0 CHECK(liquidity_reserved>=0),
 funding_provider varchar(128), transfer_provider varchar(128),
 funded_at timestamptz, completed_at timestamptz,
 traded boolean NOT NULL DEFAULT false,
 attempts integer NOT NULL DEFAULT 0,
 owner uuid, lease_until timestamptz,
 next_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 check_status varchar(16) NOT NULL DEFAULT 'NONE' CHECK(check_status IN ('NONE','PENDING','MATCH','MISMATCH','UNAVAILABLE')),
 root_uuid uuid NOT NULL, parent_uuid uuid NOT NULL,
 last_command_id uuid NOT NULL REFERENCES exchange.commands(id),
 created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CHECK(input_asset<>output_asset),CHECK((owner IS NULL)=(lease_until IS NULL))
);
CREATE INDEX ramp_partner_page ON exchange.ramps(partner_id,created_at,id);
CREATE INDEX ramp_admin_page ON exchange.ramps(created_at,id);
CREATE INDEX ramp_due ON exchange.ramps(next_at,id) WHERE status IN ('FUNDING','READY_TRADE','PAYOUT','REFUND') OR check_status='PENDING';
CREATE INDEX ramp_pending ON exchange.ramps(partner_id) WHERE status IN ('QUOTED','FUNDING','READY_TRADE','PAYOUT','REFUND','REVIEW');
CREATE INDEX ramp_customer_reservations ON exchange.ramps(account_id) WHERE input_reserved>0 OR output_reserved>0;
CREATE INDEX ramp_liquidity_reservations ON exchange.ramps(liquidity_account_id) WHERE liquidity_reserved>0;
CREATE INDEX ramp_command ON exchange.ramps(last_command_id);
CREATE TABLE exchange.ramp_attempts (
 id uuid PRIMARY KEY, ramp_id uuid NOT NULL REFERENCES exchange.ramps(id),
 phase varchar(12) NOT NULL, command_id uuid NOT NULL REFERENCES exchange.commands(id),
 outcome varchar(20) NOT NULL DEFAULT 'STARTED', started_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 finished_at timestamptz
);
CREATE INDEX ramp_attempt_history ON exchange.ramp_attempts(ramp_id,started_at,id);
CREATE TABLE exchange.ramp_checks (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, ramp_id uuid NOT NULL REFERENCES exchange.ramps(id),
 command_id uuid NOT NULL REFERENCES exchange.commands(id), phase varchar(12) NOT NULL,
 verdict varchar(16) NOT NULL, observation text NOT NULL, recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX ramp_check_history ON exchange.ramp_checks(ramp_id,id);
CREATE TABLE exchange.ramp_audit (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, admin_id uuid NOT NULL REFERENCES exchange.admins(id),
 partner_id uuid NOT NULL REFERENCES exchange.partners(id), ramp_id uuid REFERENCES exchange.ramps(id),
 action varchar(24) NOT NULL, reason varchar(300) NOT NULL, details text NOT NULL,
 recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO exchange.admin_permissions(code,description) VALUES('RAMP_MANAGE','모의 Ramp 계약·검토·환불·대사');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code) SELECT id,'RAMP_MANAGE' FROM exchange.admin_roles WHERE code='SUPERADMIN';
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
 FROM exchange.partner_settlements s WHERE s.last_command_id=c.id)) ELSE '{}'::jsonb END || CASE WHEN EXISTS(SELECT 1 FROM exchange.ramps x WHERE x.last_command_id=c.id) THEN jsonb_build_object('ramps',(SELECT jsonb_agg(to_jsonb(x) ORDER BY x.id) FROM exchange.ramps x WHERE x.last_command_id=c.id)) ELSE '{}'::jsonb END)::text AS body
FROM exchange.commands c LEFT JOIN exchange.command_results r ON r.command_id=c.id;
