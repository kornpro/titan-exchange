-- 먼저 seed-orders.sql의 1만 건으로 고객·시장·참조 주문을 준비합니다.
-- 조회 전용 합성 데이터입니다. 참조 주문의 상태·원장까지 재현하지 않습니다.
CREATE TABLE exchange.trades_202512 PARTITION OF exchange.trades FOR VALUES FROM ('2025-12-01') TO ('2026-01-01');
CREATE TABLE exchange.trades_202601 PARTITION OF exchange.trades FOR VALUES FROM ('2026-01-01') TO ('2026-02-01');
CREATE TABLE exchange.trades_202602 PARTITION OF exchange.trades FOR VALUES FROM ('2026-02-01') TO ('2026-03-01');
CREATE TABLE exchange.trades_202603 PARTITION OF exchange.trades FOR VALUES FROM ('2026-03-01') TO ('2026-04-01');
CREATE TABLE exchange.account_trades_202512 PARTITION OF exchange.account_trades FOR VALUES FROM ('2025-12-01') TO ('2026-01-01');
CREATE TABLE exchange.account_trades_202601 PARTITION OF exchange.account_trades FOR VALUES FROM ('2026-01-01') TO ('2026-02-01');
CREATE TABLE exchange.account_trades_202602 PARTITION OF exchange.account_trades FOR VALUES FROM ('2026-02-01') TO ('2026-03-01');
CREATE TABLE exchange.account_trades_202603 PARTITION OF exchange.account_trades FOR VALUES FROM ('2026-03-01') TO ('2026-04-01');

BEGIN;
CREATE TEMP TABLE trade_fixture AS
SELECT n,md5('trade-' || n)::uuid AS id,md5('trade-command-' || n)::uuid AS command_id,
 timestamptz '2026-01-15 00:00:00+00'
   + ((n-1)/10)::double precision / (:rows/10) * interval '30 days' AS at,
 md5('order-' || CASE WHEN n%2=0 THEN 4 ELSE 4*(n%2500)+1 END)::uuid AS buyer_order,
 md5('order-' || CASE WHEN n%2=1 THEN 2 ELSE 4*(n%2500)+3 END)::uuid AS seller_order
FROM generate_series(1,:rows) n;

INSERT INTO exchange.commands(id,actor_id,request_id,command_type,payload_hash,
 command_sequence,status,result_code,result_http_status,root_uuid,execution_uuid,received_at,recorded_at)
SELECT command_id,md5('customer-0')::uuid,'trade-' || n,'PLACE_ORDER',repeat('0',64),
 10000+n,'SUCCEEDED','OK',200,command_id,command_id,at,at FROM trade_fixture;
INSERT INTO exchange.trades(recorded_at,id,command_id,match_index,market_id,
 buyer_order_id,seller_order_id,maker_side,price,quantity,quote_amount,buyer_fee,seller_fee)
SELECT at,id,command_id,1,md5('market')::uuid,buyer_order,seller_order,'SELL',100,1,100,0.01,1
FROM trade_fixture;
INSERT INTO exchange.account_trades(recorded_at,trade_id,account_id,side)
SELECT f.at,f.id,o.account_id,'BUY' FROM trade_fixture f JOIN exchange.orders o ON o.id=f.buyer_order
UNION ALL
SELECT f.at,f.id,o.account_id,'SELL' FROM trade_fixture f JOIN exchange.orders o ON o.id=f.seller_order;
COMMIT;
VACUUM (ANALYZE) exchange.trades;
VACUUM (ANALYZE) exchange.account_trades;
ANALYZE exchange.trades;
ANALYZE exchange.account_trades;
