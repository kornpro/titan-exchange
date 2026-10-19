-- 모의 관찰값과 수집 위치를 한 DB에 저장하는 실습용 원천입니다. 실제 노드 연결은 아닙니다.
CREATE TABLE simulated_wallet.deposits (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  transaction_hash varchar(256) NOT NULL CHECK(length(transaction_hash)>0),
  event_index bigint NOT NULL CHECK(event_index>=0),
  asset varchar(20) NOT NULL,
  address varchar(256) NOT NULL CHECK(length(address)>0),
  memo varchar(128) NOT NULL DEFAULT '',
  amount exchange.decimal_amount NOT NULL CHECK(amount>0),
  confirmations integer NOT NULL CHECK(confirmations>=0),
  valid boolean NOT NULL DEFAULT true,
  revision bigint NOT NULL DEFAULT 1 CHECK(revision>0),
  processed_revision bigint NOT NULL DEFAULT 0 CHECK(processed_revision>=0 AND processed_revision<=revision),
  next_check_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
  root_uuid uuid NOT NULL DEFAULT gen_random_uuid(),
  UNIQUE(transaction_hash,event_index)
);
CREATE INDEX idx_simulated_deposits_pending ON simulated_wallet.deposits(next_check_at,id)
  WHERE processed_revision<revision;
CREATE FUNCTION simulated_wallet.revise_deposit() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  NEW.revision := OLD.revision+1;
  NEW.next_check_at := clock_timestamp();
  RETURN NEW;
END $$;
CREATE TRIGGER revise_deposit BEFORE UPDATE OF transaction_hash,event_index,asset,address,memo,amount,confirmations,valid
  ON simulated_wallet.deposits FOR EACH ROW EXECUTE FUNCTION simulated_wallet.revise_deposit();
INSERT INTO exchange.admin_permissions(code,description) VALUES ('DEPOSIT_READ','모의 입금 조회');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT id,'DEPOSIT_READ' FROM exchange.admin_roles WHERE code IN ('VIEWER','OPERATOR','SUPERADMIN');
CREATE INDEX idx_deposits_created ON exchange.deposits(created_at,id);
