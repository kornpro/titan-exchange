-- 역할 리허설의 새 titan_test 전용. dev/opening-ledger.sql이 요구하는 합성 계정·초기 금액입니다.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path=exchange,public;
DO $$ BEGIN
  IF current_database()<>'titan_test' OR EXISTS(SELECT 1 FROM principals) THEN
    RAISE EXCEPTION 'Requires empty dedicated titan_test';
  END IF;
END $$;
INSERT INTO principals(id,kind,issuer,subject) VALUES
('00000000-0000-0000-0000-000000000001','CUSTOMER','https://localhost:18444/realms/titan-demo','10000000-0000-0000-0000-000000000001'),
('00000000-0000-0000-0000-000000000002','CUSTOMER','https://localhost:18444/realms/titan-demo','10000000-0000-0000-0000-000000000002');
INSERT INTO accounts(id,principal_id,kind,status) VALUES
('00000000-0000-0000-0000-00000000000b','00000000-0000-0000-0000-000000000001','CUSTOMER','ACTIVE'),
('00000000-0000-0000-0000-00000000000c','00000000-0000-0000-0000-000000000002','CUSTOMER','ACTIVE');
INSERT INTO assets VALUES ('TBASE',2,TRUE),('TQUOTE',2,TRUE);
INSERT INTO markets(id,symbol,base_asset,quote_asset,status,current_rule_version)
VALUES ('00000000-0000-0000-0000-000000000015','TBASE-TQUOTE','TBASE','TQUOTE','OPEN',1);
INSERT INTO market_rules(market_id,version,price_tick,quantity_step,min_order_amount,max_order_amount,max_order_quantity,fee_rate)
VALUES ('00000000-0000-0000-0000-000000000015',1,1,0.01,0.01,100000000,1000000,0.001);
INSERT INTO balances(account_id,account_kind,asset_code,available) VALUES
('00000000-0000-0000-0000-00000000000b','CUSTOMER','TQUOTE',1000000),
('00000000-0000-0000-0000-00000000000b','CUSTOMER','TBASE',0),
('00000000-0000-0000-0000-00000000000c','CUSTOMER','TBASE',10000),
('00000000-0000-0000-0000-00000000000c','CUSTOMER','TQUOTE',0);
COMMIT;
