\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path=exchange,public;
SET LOCAL lock_timeout = '5s';
DO $$ BEGIN
  IF current_database() <> 'titan_demo' THEN RAISE EXCEPTION 'Only titan_demo is allowed'; END IF;
END $$;
-- 실습용 가상 자산이며 실제 코인·외부 전송을 연결하지 않습니다.
INSERT INTO transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT DO NOTHING;
INSERT INTO asset_transfer_rules(asset_code,network_code,version,deposit_confirmations,
  withdrawal_confirmations,minimum_withdrawal,maximum_withdrawal,withdrawal_fee)
VALUES ('TQUOTE','SIM',1,3,3,1,1000000,1) ON CONFLICT DO NOTHING;
-- 모의 작업자 전용 인증 주체와 외부 청산 계정입니다. 고객 잔고는 추가하지 않습니다.
INSERT INTO principals(id,kind,issuer,subject)
VALUES ('00000000-0000-0000-0000-00000000005a','SYSTEM','titan-local-demo','simulated-wallet') ON CONFLICT DO NOTHING;
INSERT INTO accounts(id,kind,status)
VALUES ('00000000-0000-0000-0000-000000000050','EXTERNAL_CLEARING','ACTIVE') ON CONFLICT DO NOTHING;
COMMIT;
