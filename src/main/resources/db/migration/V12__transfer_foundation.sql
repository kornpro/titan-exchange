-- 입출금의 저장 기반입니다. 실제 네트워크 호출이나 잔고 자동 반영은 활성화하지 않습니다.
ALTER TABLE exchange.accounts DROP CONSTRAINT accounts_kind_check;
ALTER TABLE exchange.accounts ADD CONSTRAINT accounts_kind_check
    CHECK (kind IN ('CUSTOMER','FEE','TEST_FUNDING','EXTERNAL_CLEARING'));
ALTER TABLE exchange.balances DROP CONSTRAINT balances_check;
ALTER TABLE exchange.balances ADD CONSTRAINT balances_check
    CHECK (account_kind IN ('TEST_FUNDING','EXTERNAL_CLEARING') OR available >= 0);

ALTER TABLE exchange.commands DROP CONSTRAINT commands_command_type_check;
ALTER TABLE exchange.commands ADD CONSTRAINT commands_command_type_check CHECK (command_type IN (
    'PLACE_ORDER','CANCEL_ORDER','PAUSE_MARKET','RESUME_MARKET','UPDATE_MARKET_RULES',
    'BLOCK_ACCOUNT','UNBLOCK_ACCOUNT','TEST_FUNDING',
    'OBSERVE_DEPOSIT','CREDIT_DEPOSIT','REQUEST_WITHDRAWAL','APPROVE_WITHDRAWAL',
    'REJECT_WITHDRAWAL','CANCEL_WITHDRAWAL','CLAIM_WITHDRAWAL','RECORD_WITHDRAWAL_RESULT'));
ALTER TABLE exchange.ledger_transactions DROP CONSTRAINT ledger_transactions_type_check;
ALTER TABLE exchange.ledger_transactions ADD CONSTRAINT ledger_transactions_type_check CHECK (type IN (
    'ORDER_RESERVE','TRADE_SETTLEMENT','RESERVATION_RELEASE','ORDER_CANCEL_RELEASE','TEST_FUNDING',
    'DEPOSIT_CREDIT','WITHDRAWAL_RESERVE','WITHDRAWAL_RELEASE','WITHDRAWAL_SETTLE'));

CREATE TABLE exchange.transfer_networks (
    code varchar(32) PRIMARY KEY,
    enabled boolean NOT NULL DEFAULT FALSE,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE exchange.asset_transfer_rules (
    asset_code varchar(20) NOT NULL REFERENCES exchange.assets(code),
    network_code varchar(32) NOT NULL REFERENCES exchange.transfer_networks(code),
    version integer NOT NULL CHECK (version > 0),
    deposit_confirmations integer NOT NULL CHECK (deposit_confirmations > 0),
    withdrawal_confirmations integer NOT NULL CHECK (withdrawal_confirmations > 0),
    minimum_withdrawal exchange.decimal_amount NOT NULL CHECK (minimum_withdrawal > 0),
    maximum_withdrawal exchange.decimal_amount NOT NULL CHECK (maximum_withdrawal >= minimum_withdrawal),
    withdrawal_fee exchange.decimal_amount NOT NULL CHECK (withdrawal_fee >= 0),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (asset_code,network_code,version)
);
CREATE TABLE exchange.deposit_addresses (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES exchange.accounts(id),
    asset_code varchar(20) NOT NULL REFERENCES exchange.assets(code),
    network_code varchar(32) NOT NULL REFERENCES exchange.transfer_networks(code),
    address varchar(256) NOT NULL CHECK (length(address) > 0),
    memo varchar(128) NOT NULL DEFAULT '',
    enabled boolean NOT NULL DEFAULT TRUE,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (network_code,asset_code,address,memo),
    UNIQUE (account_id,asset_code,network_code),
    UNIQUE (id,account_id,asset_code,network_code,address,memo)
);
CREATE TABLE exchange.deposits (
    id uuid PRIMARY KEY,
    network_code varchar(32) NOT NULL REFERENCES exchange.transfer_networks(code),
    asset_code varchar(20) NOT NULL REFERENCES exchange.assets(code),
    transaction_hash varchar(256) NOT NULL CHECK (length(transaction_hash) > 0),
    event_index bigint NOT NULL CHECK (event_index >= 0),
    address varchar(256) NOT NULL CHECK (length(address) > 0),
    memo varchar(128) NOT NULL DEFAULT '',
    deposit_address_id uuid,
    account_id uuid REFERENCES exchange.accounts(id),
    rule_version integer,
    amount exchange.decimal_amount NOT NULL CHECK (amount > 0),
    confirmations integer NOT NULL DEFAULT 0 CHECK (confirmations >= 0),
    block_reference varchar(256),
    status varchar(24) NOT NULL CHECK (status IN ('DETECTED','HELD','CREDITED','REVIEW_REQUIRED')),
    reason_code varchar(64),
    credit_command_id uuid UNIQUE REFERENCES exchange.commands(id),
    root_uuid uuid NOT NULL,
    parent_uuid uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (network_code,transaction_hash,event_index),
    FOREIGN KEY (deposit_address_id,account_id,asset_code,network_code,address,memo)
        REFERENCES exchange.deposit_addresses(id,account_id,asset_code,network_code,address,memo),
    FOREIGN KEY (asset_code,network_code,rule_version)
        REFERENCES exchange.asset_transfer_rules(asset_code,network_code,version),
    CHECK ((deposit_address_id IS NULL) = (account_id IS NULL)),
    CHECK (status='HELD' OR (account_id IS NOT NULL AND rule_version IS NOT NULL)),
    CHECK (status NOT IN ('HELD','REVIEW_REQUIRED') OR reason_code IS NOT NULL),
    CHECK ((status IN ('CREDITED','REVIEW_REQUIRED')) = (credit_command_id IS NOT NULL))
);
CREATE INDEX idx_deposits_account_page ON exchange.deposits(account_id,created_at DESC,id DESC);
CREATE INDEX idx_deposits_status_page ON exchange.deposits(status,created_at,id);
CREATE INDEX idx_deposits_check ON exchange.deposits(updated_at,id) WHERE status='DETECTED';

CREATE TABLE exchange.withdrawals (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES exchange.accounts(id),
    asset_code varchar(20) NOT NULL,
    network_code varchar(32) NOT NULL,
    rule_version integer NOT NULL,
    address varchar(256) NOT NULL CHECK (length(address) > 0),
    memo varchar(128) NOT NULL DEFAULT '',
    amount exchange.decimal_amount NOT NULL CHECK (amount > 0),
    fee exchange.decimal_amount NOT NULL CHECK (fee >= 0),
    reserved_amount exchange.decimal_amount NOT NULL CHECK (reserved_amount >= 0),
    status varchar(24) NOT NULL CHECK (status IN (
        'REQUESTED','APPROVED','SENDING','UNKNOWN','BROADCAST','CONFIRMED','CANCELED','REJECTED','FAILED')),
    request_command_id uuid NOT NULL UNIQUE REFERENCES exchange.commands(id),
    last_command_id uuid NOT NULL REFERENCES exchange.commands(id),
    transfer_key uuid NOT NULL UNIQUE,
    provider_transaction_id varchar(256),
    attempt_count integer NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    lease_owner uuid,
    lease_until timestamptz,
    next_check_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    root_uuid uuid NOT NULL,
    parent_uuid uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at timestamptz,
    FOREIGN KEY (asset_code,network_code,rule_version)
        REFERENCES exchange.asset_transfer_rules(asset_code,network_code,version),
    FOREIGN KEY (account_id,asset_code) REFERENCES exchange.balances(account_id,asset_code),
    UNIQUE (network_code,provider_transaction_id),
    CHECK (provider_transaction_id IS NULL OR length(provider_transaction_id) > 0),
    CHECK ((status IN ('CONFIRMED','CANCELED','REJECTED','FAILED')) = (completed_at IS NOT NULL)),
    CHECK (reserved_amount = CASE WHEN status IN ('CONFIRMED','CANCELED','REJECTED','FAILED')
        THEN 0 ELSE amount+fee END),
    CHECK (status NOT IN ('BROADCAST','CONFIRMED') OR provider_transaction_id IS NOT NULL),
    CHECK ((lease_owner IS NULL) = (lease_until IS NULL)),
    CHECK (lease_owner IS NULL OR status IN ('SENDING','UNKNOWN','BROADCAST'))
);
CREATE INDEX idx_withdrawals_account_page ON exchange.withdrawals(account_id,created_at DESC,id DESC);
CREATE INDEX idx_withdrawals_status_page ON exchange.withdrawals(status,created_at,id);
CREATE INDEX idx_withdrawals_ready ON exchange.withdrawals(next_check_at,id)
    WHERE status IN ('APPROVED','SENDING','UNKNOWN','BROADCAST');
CREATE INDEX idx_withdrawals_reservation ON exchange.withdrawals(account_id,asset_code)
    INCLUDE (reserved_amount) WHERE reserved_amount > 0;

CREATE TABLE exchange.withdrawal_attempts (
    id uuid PRIMARY KEY,
    withdrawal_id uuid NOT NULL REFERENCES exchange.withdrawals(id),
    attempt_number integer NOT NULL CHECK (attempt_number > 0),
    operation varchar(16) NOT NULL CHECK (operation IN ('SEND','LOOKUP')),
    root_uuid uuid NOT NULL,
    parent_uuid uuid NOT NULL,
    started_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at timestamptz,
    outcome varchar(16) NOT NULL CHECK (outcome IN (
        'RUNNING','ACCEPTED','CONFIRMED','NOT_FOUND','REJECTED','UNKNOWN')),
    http_status smallint CHECK (http_status BETWEEN 100 AND 599),
    error_code varchar(64),
    provider_transaction_id varchar(256),
    UNIQUE (withdrawal_id,attempt_number),
    CHECK ((outcome='RUNNING') = (completed_at IS NULL))
);
CREATE TABLE exchange.transfer_events (
    id uuid PRIMARY KEY,
    deposit_id uuid REFERENCES exchange.deposits(id),
    withdrawal_id uuid REFERENCES exchange.withdrawals(id),
    command_id uuid NOT NULL UNIQUE REFERENCES exchange.commands(id),
    from_status varchar(24),
    to_status varchar(24) NOT NULL,
    reason_code varchar(64) NOT NULL,
    occurred_at timestamptz NOT NULL,
    CHECK ((deposit_id IS NOT NULL) <> (withdrawal_id IS NOT NULL)),
    CHECK ((deposit_id IS NOT NULL AND to_status IN ('DETECTED','HELD','CREDITED','REVIEW_REQUIRED')
        AND (from_status IS NULL OR from_status IN ('DETECTED','HELD','CREDITED','REVIEW_REQUIRED')))
      OR (withdrawal_id IS NOT NULL AND to_status IN (
        'REQUESTED','APPROVED','SENDING','UNKNOWN','BROADCAST','CONFIRMED','CANCELED','REJECTED','FAILED')
        AND (from_status IS NULL OR from_status IN (
        'REQUESTED','APPROVED','SENDING','UNKNOWN','BROADCAST','CONFIRMED','CANCELED','REJECTED','FAILED'))))
);
CREATE INDEX idx_transfer_events_deposit ON exchange.transfer_events(deposit_id,occurred_at,id)
    WHERE deposit_id IS NOT NULL;
CREATE INDEX idx_transfer_events_withdrawal ON exchange.transfer_events(withdrawal_id,occurred_at,id)
    WHERE withdrawal_id IS NOT NULL;
