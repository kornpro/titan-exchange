-- 조회 모양을 측정하는 합성 데이터입니다. 거래·원장 정합성 테스트 데이터가 아닙니다.
-- :rows는 실행 도구가 검증한 정수이며 새 임시 DB 안에서만 실행합니다.
BEGIN;
INSERT INTO exchange.principals(id,kind,issuer,subject)
SELECT md5('customer-' || n)::uuid,'CUSTOMER','benchmark',n::text
FROM generate_series(0,100) n;
INSERT INTO exchange.accounts(id,principal_id,kind,status)
SELECT md5('account-' || n)::uuid,md5('customer-' || n)::uuid,'CUSTOMER','ACTIVE'
FROM generate_series(0,100) n;
INSERT INTO exchange.assets(code,decimal_places) VALUES ('BASE',8),('QUOTE',8);
INSERT INTO exchange.markets(id,symbol,base_asset,quote_asset,status,current_rule_version)
VALUES (md5('market')::uuid,'BASE-QUOTE','BASE','QUOTE','OPEN',1);
INSERT INTO exchange.market_rules(market_id,version,price_tick,quantity_step,
 min_order_amount,max_order_amount,max_order_quantity,fee_rate)
VALUES (md5('market')::uuid,1,1,1,1,1000000,1000000,0);
INSERT INTO exchange.balances(account_id,account_kind,asset_code)
SELECT a.id,'CUSTOMER',s.code FROM exchange.accounts a CROSS JOIN exchange.assets s;

CREATE TEMP TABLE fixture AS
SELECT n,md5('order-' || n)::uuid AS order_id,md5('command-' || n)::uuid AS command_id,
 CASE WHEN n % 2 = 0 THEN 0 ELSE 1 + (n / 2) % 100 END AS customer,
 -- 같은 시각의 여러 주문도 UUID로 구분해야 합니다.
 timestamptz '2026-01-01 00:00:00+00' + (n / 10) * interval '1 second' AS at
FROM generate_series(1,:rows) n;
INSERT INTO exchange.commands(id,actor_id,request_id,command_type,payload_hash,
 command_sequence,status,result_code,result_http_status,root_uuid,execution_uuid,received_at,recorded_at)
SELECT command_id,md5('customer-' || customer)::uuid,n::text,'PLACE_ORDER',repeat('0',64),
 n,'SUCCEEDED','OK',200,command_id,command_id,at,at FROM fixture;
INSERT INTO exchange.orders(id,account_id,market_id,market_rule_version,
 created_command_id,last_command_id,side,limit_price,original_quantity,canceled_quantity,
 remaining_quantity,reserved_asset,reserved_amount,priority_sequence,status,created_at,updated_at)
SELECT order_id,md5('account-' || customer)::uuid,md5('market')::uuid,1,
 command_id,command_id,CASE WHEN n % 4 < 2 THEN 'BUY' ELSE 'SELL' END,100,1,1,0,
 CASE WHEN n % 4 < 2 THEN 'QUOTE' ELSE 'BASE' END,0,n,'CANCELED',at,at FROM fixture;
COMMIT;
VACUUM (ANALYZE) exchange.orders;
ANALYZE exchange.accounts;
ANALYZE exchange.principals;
ANALYZE exchange.markets;
