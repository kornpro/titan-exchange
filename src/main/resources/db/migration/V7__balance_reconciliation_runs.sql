-- 점검 결과는 금액을 수정하지 않고 당시의 비교값을 보존합니다.
CREATE TABLE exchange.balance_reconciliation_runs (
 id uuid PRIMARY KEY,
 admin_id uuid NOT NULL REFERENCES exchange.admins(id),
 request_id uuid NOT NULL,
 account_id uuid NOT NULL REFERENCES exchange.accounts(id),
 asset_code varchar(20) NOT NULL REFERENCES exchange.assets(code),
 checked_at timestamptz NOT NULL,
 recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 entry_count bigint NOT NULL CHECK (entry_count >= 0),
 expected_available numeric NOT NULL,
 actual_available numeric NOT NULL,
 expected_reserved numeric NOT NULL,
 actual_reserved numeric NOT NULL,
 root_uuid uuid NOT NULL,
 uuid uuid NOT NULL,
 UNIQUE(admin_id,request_id)
);
CREATE INDEX idx_balance_runs_history ON exchange.balance_reconciliation_runs(account_id,asset_code,recorded_at,id);
INSERT INTO exchange.admin_permissions(code,description) VALUES ('RECONCILIATION_RUN','잔고 대사 실행 결과 저장');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT id,'RECONCILIATION_RUN' FROM exchange.admin_roles WHERE code IN ('OPERATOR','SUPERADMIN');
