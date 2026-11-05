CREATE TABLE exchange.financial_replay_snapshot (
    id integer PRIMARY KEY CHECK(id=1),
    sequence bigint NOT NULL CHECK(sequence>=0),
    body text NOT NULL CHECK(octet_length(body)<=4000000),
    checksum text NOT NULL,
    admin_id uuid NOT NULL REFERENCES exchange.admins(id),
    reason varchar(500) NOT NULL CHECK(length(btrim(reason))>0),
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE exchange.financial_replay_journal (
    sequence bigint PRIMARY KEY,
    command_id uuid NOT NULL UNIQUE REFERENCES exchange.commands(id),
    body text NOT NULL CHECK(octet_length(body)<=2000000),
    checksum text NOT NULL,
    CHECK(jsonb_typeof(body::jsonb->'response')='object'),
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE exchange.financial_replay_restorations (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    admin_id uuid NOT NULL REFERENCES exchange.admins(id),
    request_id uuid NOT NULL,
    sequence bigint NOT NULL,
    reason varchar(500) NOT NULL CHECK(length(btrim(reason))>0),
    before_body text NOT NULL,
    repaired_balances integer NOT NULL,
    repaired_responses integer NOT NULL,
    root_uuid uuid NOT NULL,
    uuid uuid NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(admin_id,request_id)
);

-- 명령별 확정 원장, 주문/출금 상태, 당시 재요청 응답을 하나의 기록으로 보관합니다.
CREATE VIEW exchange.financial_replay_commands AS
SELECT c.command_sequence AS sequence,
 jsonb_build_object(
 'command',to_jsonb(c), 'response',r.response_body,
 'operations',COALESCE((SELECT jsonb_agg(jsonb_build_object(
   'transaction',to_jsonb(t),
   'entries',COALESCE((SELECT jsonb_agg(to_jsonb(e) ORDER BY e.entry_index)
      FROM exchange.ledger_entries e WHERE e.recorded_at=t.recorded_at AND e.ledger_transaction_id=t.id),'[]'::jsonb)
 ) ORDER BY t.operation_index) FROM exchange.ledger_transactions t
 WHERE t.recorded_at=c.recorded_at AND t.command_id=c.id),'[]'::jsonb),
 'orders',COALESCE((SELECT jsonb_agg(to_jsonb(o) ORDER BY o.id) FROM exchange.orders o WHERE o.last_command_id=c.id),'[]'::jsonb),
 'withdrawals',COALESCE((SELECT jsonb_agg(to_jsonb(w) ORDER BY w.id) FROM exchange.withdrawals w WHERE w.last_command_id=c.id),'[]'::jsonb)
 )::text AS body
FROM exchange.commands c LEFT JOIN exchange.command_results r ON r.command_id=c.id;

INSERT INTO exchange.admin_permissions(code,description)
VALUES('FINANCIAL_RECOVERY_WRITE','금융 재생 기준점 생성 및 정비 중 잔고·응답 복구');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT id,'FINANCIAL_RECOVERY_WRITE' FROM exchange.admin_roles WHERE code='SUPERADMIN';
