-- 고객 수수료 수익과 실제 채굴 비용을 별도 계정으로 구분합니다.
ALTER TABLE exchange.accounts DROP CONSTRAINT accounts_kind_check;
ALTER TABLE exchange.accounts ADD CONSTRAINT accounts_kind_check
  CHECK (kind IN ('CUSTOMER','FEE','TEST_FUNDING','EXTERNAL_CLEARING','NETWORK_FEE_EXPENSE'));
ALTER TABLE exchange.balances DROP CONSTRAINT balances_check;
ALTER TABLE exchange.balances ADD CONSTRAINT balances_check
  CHECK (account_kind IN ('TEST_FUNDING','EXTERNAL_CLEARING','NETWORK_FEE_EXPENSE') OR available >= 0);
ALTER TABLE exchange.ledger_transactions DROP CONSTRAINT ledger_transactions_type_check;
ALTER TABLE exchange.ledger_transactions ADD CONSTRAINT ledger_transactions_type_check CHECK (type IN (
  'ORDER_RESERVE','TRADE_SETTLEMENT','RESERVATION_RELEASE','ORDER_CANCEL_RELEASE','TEST_FUNDING',
  'DEPOSIT_CREDIT','WITHDRAWAL_RESERVE','WITHDRAWAL_RELEASE','WITHDRAWAL_SETTLE','BITCOIN_MINING_FEE'));

ALTER TABLE exchange.bitcoin_signed_withdrawals
  ADD COLUMN fee_command_id uuid REFERENCES exchange.commands(id),
  ADD COLUMN expense_account_id uuid REFERENCES exchange.accounts(id),
  ADD CONSTRAINT bitcoin_fee_posted_together CHECK ((fee_command_id IS NULL) = (expense_account_id IS NULL));
-- 이전 확정 출금은 자동 소급 변경하지 않습니다. 비용 누락은 입출금 대사에서 확인합니다.
