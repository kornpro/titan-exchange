\set ON_ERROR_STOP on
BEGIN;
SET LOCAL lock_timeout='5s';
DO $$ BEGIN
  IF current_database()<>'titan_demo' THEN RAISE EXCEPTION 'Only titan_demo is allowed'; END IF;
END $$;
-- 규칙·SYSTEM·청산 계정은 먼저 withdrawal-rules.sql에서 준비합니다.
-- 주소만 배정하며 시작할 때 자동으로 입금이나 잔고를 만들지 않습니다.
INSERT INTO exchange.deposit_addresses(id,account_id,asset_code,network_code,address,memo)
VALUES(gen_random_uuid(),'00000000-0000-0000-0000-00000000000b','TQUOTE','SIM','sim-demo-buyer','')
ON CONFLICT DO NOTHING;
COMMIT;
