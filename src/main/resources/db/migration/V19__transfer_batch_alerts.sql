-- 결과와 커서가 저장될 때만 갱신하는 실제 진행 시각입니다.
ALTER TABLE exchange.transfer_check_batches ADD COLUMN last_progress_at timestamptz;
-- 기존 회차의 진행 시각은 추측하지 않습니다. NULL이면 요청 시각을 기준으로 조사합니다.
ALTER TABLE exchange.operational_alerts DROP CONSTRAINT operational_alerts_kind_check;
ALTER TABLE exchange.operational_alerts ADD CONSTRAINT operational_alerts_kind_check CHECK (kind IN (
 'BALANCE_MISMATCH','BALANCE_CHECK_ERROR','BALANCE_CHECK_STALLED','OUTBOX_FAILED',
 'WITHDRAWAL_STALLED','WITHDRAWAL_LEASE_EXPIRED','WITHDRAWAL_REPEATED_UNKNOWN',
 'TRANSFER_MISMATCH','TRANSFER_CHECK_ERROR','TRANSFER_CHECK_STALLED'));
CREATE INDEX idx_transfer_batch_stalled ON exchange.transfer_check_batches
 (COALESCE(last_progress_at,created_at),id) WHERE status IN ('QUEUED','RUNNING');
CREATE INDEX idx_transfer_batch_mismatch ON exchange.transfer_check_batches(id) WHERE mismatch_count>0;
CREATE INDEX idx_transfer_batch_error ON exchange.transfer_check_batches(id) WHERE error_count>0;
