CREATE TABLE exchange.balance_issue_notes (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    admin_id uuid NOT NULL REFERENCES exchange.admins(id),
    request_id uuid NOT NULL,
    batch_id uuid NOT NULL,
    account_id uuid NOT NULL,
    asset_code varchar(20) NOT NULL,
    kind varchar(20) NOT NULL CHECK (kind IN ('ACKNOWLEDGED','ACTION_NOTE')),
    memo varchar(2000) NOT NULL CHECK (length(btrim(memo)) > 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    root_uuid uuid NOT NULL,
    uuid uuid NOT NULL,
    UNIQUE(admin_id,request_id),
    FOREIGN KEY(batch_id,account_id,asset_code)
      REFERENCES exchange.balance_check_issues(batch_id,account_id,asset_code)
);
CREATE INDEX idx_balance_issue_notes_history
    ON exchange.balance_issue_notes(batch_id,account_id,asset_code,id);
INSERT INTO exchange.admin_permissions(code,description)
VALUES ('RECONCILIATION_NOTE','점검 문제 확인·조치 메모 기록');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT id,'RECONCILIATION_NOTE' FROM exchange.admin_roles WHERE code IN ('OPERATOR','SUPERADMIN');
