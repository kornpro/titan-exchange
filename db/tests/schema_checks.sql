-- 전용 테스트 DB에서만 실행한다. 테스트 데이터는 마지막에 전부 ROLLBACK한다.
-- 과거 V1 전용 회귀 자료: V1 migration + 2026-10 및 2026-11 파티션에서만 실행한다.
-- 현재 V46 이후 외래 키 없는 스키마 검증은 ReferenceIntegrityDatabaseTest/databaseTest를 사용한다.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path TO exchange, public;
SET LOCAL TIME ZONE 'UTC';

CREATE FUNCTION pg_temp.expect_error(test_name TEXT, statement TEXT, expected_state TEXT)
RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE failed BOOLEAN := FALSE;
BEGIN
    BEGIN
        EXECUTE statement;
    EXCEPTION WHEN OTHERS THEN
        IF SQLSTATE <> expected_state THEN
            RAISE EXCEPTION '%: expected %, got %: %', test_name, expected_state, SQLSTATE, SQLERRM;
        END IF;
        failed := TRUE;
    END;
    IF NOT failed THEN RAISE EXCEPTION '%: invalid data was accepted', test_name; END IF;
    RAISE NOTICE 'PASS %', test_name;
END $$;

INSERT INTO principals(id, kind, issuer, subject) VALUES
('00000000-0000-0000-0000-000000000001','CUSTOMER','test','buyer'),
('00000000-0000-0000-0000-000000000002','CUSTOMER','test','seller');
INSERT INTO accounts(id, principal_id, kind, status)
SELECT id, id, 'CUSTOMER', 'ACTIVE' FROM principals WHERE issuer = 'test';
INSERT INTO assets VALUES ('BTC',8,TRUE),('USDT',2,TRUE);
INSERT INTO balances(account_id,account_kind,asset_code)
SELECT a.id,a.kind,s.code FROM accounts a CROSS JOIN assets s;
INSERT INTO markets(id,symbol,base_asset,quote_asset,status,current_rule_version)
VALUES ('00000000-0000-0000-0000-000000000010','BTC-USDT','BTC','USDT','OPEN',1);
INSERT INTO market_rules VALUES
('00000000-0000-0000-0000-000000000010',1,1,0.01,1,1000000,1000,0,CURRENT_TIMESTAMP);
SET CONSTRAINTS fk_markets_current_rule IMMEDIATE;

INSERT INTO commands(id,actor_id,request_id,command_type,payload_hash,command_sequence,
 status,result_code,result_http_status,root_uuid,execution_uuid,received_at,recorded_at)
VALUES
('00000000-0000-0000-0000-000000000101','00000000-0000-0000-0000-000000000001',
 'request-1','PLACE_ORDER',repeat('a',64),1,'SUCCEEDED','OK',200,gen_random_uuid(),gen_random_uuid(),
 '2026-10-04Z','2026-10-04Z'),
('00000000-0000-0000-0000-000000000102','00000000-0000-0000-0000-000000000002',
 'request-2','PLACE_ORDER',repeat('b',64),2,'SUCCEEDED','OK',200,gen_random_uuid(),gen_random_uuid(),
 '2026-10-04Z','2026-10-04Z');

INSERT INTO orders(id,account_id,market_id,market_rule_version,created_command_id,last_command_id,
 side,limit_price,original_quantity,filled_quantity,remaining_quantity,reserved_asset,reserved_amount,
 priority_sequence,status,created_at,updated_at)
VALUES
('00000000-0000-0000-0000-000000000201','00000000-0000-0000-0000-000000000001',
 '00000000-0000-0000-0000-000000000010',1,'00000000-0000-0000-0000-000000000101',
 '00000000-0000-0000-0000-000000000102','BUY',100,1,1,0,'USDT',0,1,'FILLED','2026-10-04Z','2026-10-04Z'),
('00000000-0000-0000-0000-000000000202','00000000-0000-0000-0000-000000000002',
 '00000000-0000-0000-0000-000000000010',1,'00000000-0000-0000-0000-000000000102',
 '00000000-0000-0000-0000-000000000102','SELL',100,1,1,0,'BTC',0,2,'FILLED','2026-10-04Z','2026-10-04Z');

INSERT INTO trades VALUES ('2026-10-04Z','00000000-0000-0000-0000-000000000301',
 '00000000-0000-0000-0000-000000000102',1,'00000000-0000-0000-0000-000000000010',
 '00000000-0000-0000-0000-000000000201','00000000-0000-0000-0000-000000000202',
 'BUY',100,1,100,0,0);
INSERT INTO account_trades VALUES
('2026-10-04Z','00000000-0000-0000-0000-000000000301','00000000-0000-0000-0000-000000000001','BUY'),
('2026-10-04Z','00000000-0000-0000-0000-000000000301','00000000-0000-0000-0000-000000000002','SELL');

SELECT pg_temp.expect_error('negative customer balance',
 $$UPDATE balances SET available=-1 WHERE asset_code='USDT'$$,'23514');
SELECT pg_temp.expect_error('NaN money',
 $$UPDATE balances SET available='NaN' WHERE asset_code='USDT'$$,'23514');
SELECT pg_temp.expect_error('order quantity conservation',
 $$UPDATE orders SET filled_quantity=2 WHERE side='BUY'$$,'23514');
SELECT pg_temp.expect_error('filled order reservation',
 $$UPDATE orders SET reserved_amount=1 WHERE side='BUY'$$,'23514');
SELECT pg_temp.expect_error('cross-month duplicate request',
 $$INSERT INTO commands SELECT gen_random_uuid(),actor_id,request_id,command_type,payload_hash,
 3,status,result_code,result_http_status,root_uuid,execution_uuid,parent_uuid,received_at,'2026-11-04Z'
 FROM commands WHERE command_sequence=1$$,'23505');
SELECT pg_temp.expect_error('unknown rule version',
 $$UPDATE orders SET market_rule_version=2 WHERE side='BUY'$$,'23503');
SELECT pg_temp.expect_error('trade exact amount',
 $$UPDATE trades SET quote_amount=99$$,'23514');
SELECT pg_temp.expect_error('same order on both sides',
 $$UPDATE trades SET seller_order_id=buyer_order_id$$,'23514');
SELECT pg_temp.expect_error('cross-month command mismatch',
 $$INSERT INTO trades SELECT '2026-11-04Z',gen_random_uuid(),command_id,2,market_id,
 buyer_order_id,seller_order_id,maker_side,price,quantity,quote_amount,buyer_fee,seller_fee
 FROM trades$$,'23503');
SELECT pg_temp.expect_error('duplicate command match',
 $$INSERT INTO trades SELECT recorded_at,gen_random_uuid(),command_id,match_index,market_id,
 buyer_order_id,seller_order_id,maker_side,price,quantity,quote_amount,buyer_fee,seller_fee
 FROM trades$$,'23505');
SELECT pg_temp.expect_error('missing partition',
 $$INSERT INTO admin_audit_logs(occurred_at,id,action,target_type,outcome,root_uuid,uuid)
 VALUES('2040-01-01Z',gen_random_uuid(),'TEST','TEST','FAILED',gen_random_uuid(),gen_random_uuid())$$,'23514');

INSERT INTO ledger_transactions VALUES ('2026-10-04Z','00000000-0000-0000-0000-000000000401',
 '00000000-0000-0000-0000-000000000102',1,'00000000-0000-0000-0000-000000000301',NULL,'TRADE_SETTLEMENT');
INSERT INTO ledger_entries VALUES
('2026-10-04Z',gen_random_uuid(),'00000000-0000-0000-0000-000000000401',1,
 '00000000-0000-0000-0000-000000000001','USDT','AVAILABLE',-100),
('2026-10-04Z',gen_random_uuid(),'00000000-0000-0000-0000-000000000401',2,
 '00000000-0000-0000-0000-000000000002','USDT','AVAILABLE',100);
SELECT pg_temp.expect_error('wrong ledger partition reference',
 $$INSERT INTO ledger_entries SELECT '2026-11-04Z',gen_random_uuid(),ledger_transaction_id,3,
 account_id,asset_code,bucket,amount FROM ledger_entries LIMIT 1$$,'23503');

INSERT INTO transaction_events VALUES ('2026-10-04Z','00000000-0000-0000-0000-000000000501',
 '00000000-0000-0000-0000-000000000102',1,'TRADE_CONFIRMED',gen_random_uuid(),gen_random_uuid(),NULL,'{}');
INSERT INTO outbox(id,event_recorded_at,event_id,destination,delivery_key,root_uuid,parent_uuid,status,next_attempt_at)
VALUES('00000000-0000-0000-0000-000000000601','2026-10-04Z','00000000-0000-0000-0000-000000000501',
 'TEST',gen_random_uuid(),gen_random_uuid(),gen_random_uuid(),'PENDING','2026-10-04Z');
SELECT pg_temp.expect_error('processing requires lease',
 $$UPDATE outbox SET status='PROCESSING'$$,'23514');
SELECT pg_temp.expect_error('success requires completion timestamp',
 $$UPDATE outbox SET status='SUCCEEDED'$$,'23514');
UPDATE outbox SET status='PROCESSING',lease_owner=gen_random_uuid(),lease_until=CURRENT_TIMESTAMP + INTERVAL '1 minute';
UPDATE outbox SET status='SUCCEEDED',lease_owner=NULL,lease_until=NULL,completed_at=CURRENT_TIMESTAMP;

DO $$
BEGIN
    IF (SELECT tableoid::regclass::TEXT FROM trades LIMIT 1) <> 'trades_2026_10' THEN
        RAISE EXCEPTION 'partition routing failed';
    END IF;
    IF EXISTS(SELECT 1 FROM ledger_entries GROUP BY ledger_transaction_id,asset_code HAVING SUM(amount) <> 0) THEN
        RAISE EXCEPTION 'balanced ledger fixture failed';
    END IF;
    RAISE NOTICE 'PASS valid trade / ledger / outbox lifecycle and partition routing';
END $$;
ROLLBACK;
