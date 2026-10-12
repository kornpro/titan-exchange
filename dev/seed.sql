\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path=exchange,public;
SELECT pg_advisory_xact_lock(71002,1);
DO $$ BEGIN
  IF current_database() <> 'titan_demo' THEN RAISE EXCEPTION 'Only titan_demo is allowed'; END IF;
END $$;
SELECT EXISTS(SELECT 1 FROM principals WHERE id='00000000-0000-0000-0000-000000000001'
  AND issuer='https://localhost:18444/realms/titan-demo') AS initialized \gset
\if :initialized
  COMMIT;
  \echo 'Existing demo balances and orders preserved.'
  \quit
\endif
DO $$ BEGIN
  IF EXISTS(SELECT 1 FROM principals) OR EXISTS(SELECT 1 FROM assets) THEN
    RAISE EXCEPTION 'Demo seed requires an empty database';
  END IF;
END $$;
INSERT INTO principals(id,kind,issuer,subject) VALUES
('00000000-0000-0000-0000-000000000001','CUSTOMER','https://localhost:18444/realms/titan-demo','10000000-0000-0000-0000-000000000001'),
('00000000-0000-0000-0000-000000000002','CUSTOMER','https://localhost:18444/realms/titan-demo','10000000-0000-0000-0000-000000000002'),
('00000000-0000-0000-0000-000000000003','ADMIN','https://localhost:18444/realms/titan-demo','10000000-0000-0000-0000-000000000003');
INSERT INTO accounts(id,principal_id,kind,status) VALUES
('00000000-0000-0000-0000-00000000000b','00000000-0000-0000-0000-000000000001','CUSTOMER','ACTIVE'),
('00000000-0000-0000-0000-00000000000c','00000000-0000-0000-0000-000000000002','CUSTOMER','ACTIVE'),
('00000000-0000-0000-0000-00000000000d',NULL,'FEE','ACTIVE');
INSERT INTO assets VALUES ('TBASE',2,TRUE),('TQUOTE',2,TRUE);
INSERT INTO markets(id,symbol,base_asset,quote_asset,status,current_rule_version)
VALUES ('00000000-0000-0000-0000-000000000015','TBASE-TQUOTE','TBASE','TQUOTE','OPEN',1);
INSERT INTO market_rules(market_id,version,price_tick,quantity_step,min_order_amount,max_order_amount,max_order_quantity,fee_rate)
VALUES ('00000000-0000-0000-0000-000000000015',1,1,0.01,0.01,100000000,1000000,0);
-- 개발 시작 잔고입니다. 다음 opening-ledger.sql이 고정 초기 금액을 검증하고 원장을 보완합니다.
-- 두 단계가 모두 끝나야 거래 엔진을 시작합니다. 실제 자산 입금 기능은 아닙니다.
INSERT INTO balances(account_id,account_kind,asset_code,available) VALUES
('00000000-0000-0000-0000-00000000000b','CUSTOMER','TQUOTE',1000000),
('00000000-0000-0000-0000-00000000000b','CUSTOMER','TBASE',0),
('00000000-0000-0000-0000-00000000000c','CUSTOMER','TBASE',10000),
('00000000-0000-0000-0000-00000000000c','CUSTOMER','TQUOTE',0);
INSERT INTO admins(id,principal_id,display_name)
VALUES ('00000000-0000-0000-0000-000000000047','00000000-0000-0000-0000-000000000003','개발 운영자');
INSERT INTO admin_role_members(admin_id,role_id)
SELECT '00000000-0000-0000-0000-000000000047',id FROM admin_roles WHERE code='OPERATOR';
COMMIT;
