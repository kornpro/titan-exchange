-- 커서와 같은 트랜잭션에서만 갱신합니다. 단순 프로세스 생존 신호가 아닙니다.
ALTER TABLE exchange.balance_check_batches ADD COLUMN last_progress_at timestamptz;
-- 과거 진행 중 회차의 마지막 진행 시각은 추측해서 채우지 않습니다.
UPDATE exchange.balance_check_batches SET last_progress_at=completed_at WHERE completed_at IS NOT NULL;
