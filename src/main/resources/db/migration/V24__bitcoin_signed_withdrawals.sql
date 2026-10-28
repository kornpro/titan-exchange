-- 서명본은 전파 전에 커밋합니다. 재시도는 이 내용을 그대로 사용합니다.
CREATE TABLE exchange.bitcoin_signed_withdrawals (
    withdrawal_id uuid PRIMARY KEY REFERENCES exchange.withdrawals(id),
    transfer_key uuid NOT NULL UNIQUE,
    payload text NOT NULL,
    transaction_id varchar(64) NOT NULL UNIQUE CHECK (transaction_id ~ '^[0-9a-f]{64}$'),
    raw_transaction text NOT NULL CHECK (raw_transaction ~ '^[0-9a-f]+$'),
    mining_fee exchange.decimal_amount NOT NULL CHECK (mining_fee >= 0),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
