-- 정기 점검은 고객 금액을 변경하지 않습니다. 커서와 결과를 한 트랜잭션으로 기록합니다.
CREATE TABLE exchange.balance_check_batches (
    id uuid PRIMARY KEY,
    status varchar(20) NOT NULL CHECK (status IN ('RUNNING','COMPLETED','WITH_ERRORS')),
    started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at timestamptz,
    upper_account uuid,
    upper_asset varchar(20),
    after_account uuid,
    after_asset varchar(20),
    checked_count bigint NOT NULL DEFAULT 0 CHECK (checked_count >= 0),
    mismatch_count bigint NOT NULL DEFAULT 0 CHECK (mismatch_count >= 0),
    error_count bigint NOT NULL DEFAULT 0 CHECK (error_count >= 0),
    root_uuid uuid NOT NULL,
    CHECK ((upper_account IS NULL) = (upper_asset IS NULL)),
    CHECK ((after_account IS NULL) = (after_asset IS NULL)),
    CHECK ((status='RUNNING') = (completed_at IS NULL)),
    CHECK (mismatch_count + error_count <= checked_count)
);
CREATE UNIQUE INDEX idx_balance_batch_running ON exchange.balance_check_batches(status) WHERE status='RUNNING';
CREATE INDEX idx_balance_batch_completed ON exchange.balance_check_batches(completed_at DESC) WHERE completed_at IS NOT NULL;
CREATE INDEX idx_balance_batch_time ON exchange.balance_check_batches(started_at,id);

-- 일치한 항목은 배치의 건수에만 반영하고, 확인이 필요한 항목만 상세 보존합니다.
CREATE TABLE exchange.balance_check_issues (
    batch_id uuid NOT NULL REFERENCES exchange.balance_check_batches(id),
    account_id uuid NOT NULL,
    asset_code varchar(20) NOT NULL,
    outcome varchar(20) NOT NULL CHECK (outcome IN ('MISMATCH','ERROR')),
    checked_at timestamptz NOT NULL,
    entry_count bigint,
    expected_available numeric,
    actual_available numeric,
    expected_reserved numeric,
    actual_reserved numeric,
    error_code varchar(100),
    uuid uuid NOT NULL,
    PRIMARY KEY (batch_id,account_id,asset_code),
    CHECK ((outcome='ERROR' AND error_code IS NOT NULL AND entry_count IS NULL
        AND expected_available IS NULL AND actual_available IS NULL
        AND expected_reserved IS NULL AND actual_reserved IS NULL)
      OR (outcome='MISMATCH' AND error_code IS NULL AND entry_count IS NOT NULL AND entry_count >= 0
        AND expected_available IS NOT NULL AND actual_available IS NOT NULL
        AND expected_reserved IS NOT NULL AND actual_reserved IS NOT NULL))
);
