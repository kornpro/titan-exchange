\set ON_ERROR_STOP on
BEGIN;
DO $$ BEGIN
  IF current_database()<>'titan_demo' THEN RAISE EXCEPTION 'Only titan_demo is allowed'; END IF;
END $$;
UPDATE exchange.transfer_networks SET enabled=TRUE WHERE code='BITCOIN_REGTEST';
COMMIT;
