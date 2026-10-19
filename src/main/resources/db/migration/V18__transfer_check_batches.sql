-- 돈을 변경하지 않는 관리자 요청형 입출금 점검입니다.
CREATE TABLE exchange.transfer_check_batches (
 id uuid PRIMARY KEY,
 admin_id uuid NOT NULL REFERENCES exchange.admins(id),
 request_id uuid NOT NULL,
 kind varchar(12) NOT NULL CHECK (kind IN ('DEPOSIT','WITHDRAWAL')),
 from_time timestamptz NOT NULL,
 to_time timestamptz NOT NULL,
 status varchar(20) NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED','RUNNING','COMPLETED','WITH_ERRORS')),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 completed_at timestamptz,
 after_time timestamptz,
 after_id uuid,
 checked_count bigint NOT NULL DEFAULT 0 CHECK (checked_count >= 0),
 mismatch_count bigint NOT NULL DEFAULT 0 CHECK (mismatch_count >= 0),
 error_count bigint NOT NULL DEFAULT 0 CHECK (error_count >= 0),
 root_uuid uuid NOT NULL,
 UNIQUE(admin_id,request_id),
 CHECK (from_time < to_time AND to_time-from_time <= interval '31 days'),
 CHECK ((after_time IS NULL) = (after_id IS NULL)),
 CHECK ((status IN ('QUEUED','RUNNING')) = (completed_at IS NULL)),
 CHECK (mismatch_count+error_count <= checked_count)
);
CREATE INDEX idx_transfer_check_batch_time ON exchange.transfer_check_batches(created_at,id);
CREATE INDEX idx_transfer_check_batch_pending ON exchange.transfer_check_batches(created_at,id)
 WHERE status IN ('QUEUED','RUNNING');
CREATE TABLE exchange.transfer_check_results (
 batch_id uuid NOT NULL REFERENCES exchange.transfer_check_batches(id),
 transfer_id uuid NOT NULL,
 target_created_at timestamptz NOT NULL,
 outcome varchar(12) NOT NULL CHECK (outcome IN ('MATCH','MISMATCH','ERROR')),
 checked_at timestamptz NOT NULL,
 report jsonb,
 error_code varchar(100),
 uuid uuid NOT NULL,
 PRIMARY KEY(batch_id,transfer_id),
 CHECK ((outcome='ERROR' AND report IS NULL AND error_code IS NOT NULL)
     OR (outcome IN ('MATCH','MISMATCH') AND report IS NOT NULL AND error_code IS NULL))
);
CREATE INDEX idx_transfer_check_result_page ON exchange.transfer_check_results(batch_id,target_created_at,transfer_id);
CREATE INDEX idx_transfer_check_result_issues ON exchange.transfer_check_results(batch_id,target_created_at,transfer_id)
 WHERE outcome <> 'MATCH';

UPDATE exchange.admin_permissions SET description='잔고 대사 저장 및 입출금 일괄 점검 요청' WHERE code='RECONCILIATION_RUN';
