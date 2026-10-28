\set ON_ERROR_STOP on
BEGIN;
DO $$ BEGIN
  IF current_database()<>'titan_demo' THEN RAISE EXCEPTION 'Only titan_demo is allowed'; END IF;
END $$;
UPDATE exchange.transfer_networks SET enabled=TRUE WHERE code='BITCOIN_REGTEST';
INSERT INTO exchange.principals(id,kind,issuer,subject)
VALUES ('00000000-0000-0000-0000-00000000005b','SYSTEM','titan-local-demo','bitcoin-regtest') ON CONFLICT DO NOTHING;
INSERT INTO exchange.accounts(id,kind,status)
VALUES ('00000000-0000-0000-0000-000000000050','EXTERNAL_CLEARING','ACTIVE') ON CONFLICT DO NOTHING;
INSERT INTO exchange.asset_transfer_rules(asset_code,network_code,version,deposit_confirmations,
  withdrawal_confirmations,minimum_withdrawal,maximum_withdrawal,withdrawal_fee)
VALUES ('RBTC','BITCOIN_REGTEST',1,3,3,0.0001,100,0.00001) ON CONFLICT DO NOTHING;
INSERT INTO exchange.accounts(id,kind,status)
VALUES ('00000000-0000-0000-0000-00000000005c','NETWORK_FEE_EXPENSE','ACTIVE') ON CONFLICT DO NOTHING;
COMMIT;
