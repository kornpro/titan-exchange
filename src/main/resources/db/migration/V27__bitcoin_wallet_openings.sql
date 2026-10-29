-- 시작 자금은 잔고가 아니라 대사 기준입니다. 수정 대신 새 기록을 추가합니다.
CREATE TABLE exchange.bitcoin_wallet_openings (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    wallet_key varchar(300) NOT NULL,
    clearing_account_id uuid NOT NULL REFERENCES exchange.accounts(id),
    previous_id bigint NOT NULL CHECK (previous_id >= 0),
    amount numeric(28,8) NOT NULL CHECK (amount >= 0),
    evidence varchar(2000) NOT NULL CHECK (length(btrim(evidence)) > 0),
    reason varchar(1000) NOT NULL CHECK (length(btrim(reason)) > 0),
    admin_id uuid NOT NULL REFERENCES exchange.admins(id),
    request_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    root_uuid uuid NOT NULL,
    uuid uuid NOT NULL,
    UNIQUE(admin_id,request_id)
);
CREATE INDEX idx_bitcoin_wallet_openings_history
    ON exchange.bitcoin_wallet_openings(wallet_key,clearing_account_id,id DESC);
COMMENT ON TABLE exchange.bitcoin_wallet_openings IS 'regtest 지갑의 원장 밖 시작 자금 근거와 변경 이력. 고객 잔고를 변경하지 않는다.';
COMMENT ON COLUMN exchange.bitcoin_wallet_openings.previous_id IS '화면에서 확인한 직전 기록 ID. 최초는 0. 오래된 화면의 덮어쓰기를 방지한다.';
COMMENT ON COLUMN exchange.bitcoin_wallet_openings.wallet_key IS 'regtest RPC 지갑 주소. 동일 주소의 노드·지갑을 초기화할 때는 기준도 다시 검토해야 한다.';
INSERT INTO exchange.admin_permissions(code,description)
VALUES ('BITCOIN_OPENING_WRITE','실습용 Bitcoin 지갑 시작 자금 기준과 근거 기록');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT id,'BITCOIN_OPENING_WRITE' FROM exchange.admin_roles WHERE code IN ('OPERATOR','SUPERADMIN');
