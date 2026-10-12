-- 발송 재예약은 거래 명령과 별도로 중복을 방지합니다. 거절된 대상 ID도 보존합니다.
CREATE TABLE exchange.admin_outbox_retries (
    admin_id UUID NOT NULL REFERENCES exchange.admins(id),
    request_id VARCHAR(128) NOT NULL CHECK (length(request_id)>0),
    outbox_id UUID NOT NULL,
    reason VARCHAR(1000) NOT NULL CHECK (length(trim(reason))>0),
    code VARCHAR(40) NOT NULL CHECK (code IN ('RETRY_PENDING','RETRY_SCHEDULED','OUTBOX_NOT_FOUND','OUTBOX_NOT_FAILED','ATTEMPT_LIMIT_REACHED')),
    root_uuid UUID NOT NULL,
    uuid UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (admin_id,request_id)
);
COMMENT ON TABLE exchange.admin_outbox_retries IS '관리자 알림 재시도 요청과 확정 결과. 거래는 재실행하지 않음';
COMMENT ON COLUMN exchange.admin_outbox_retries.admin_id IS '요청한 관리자';
COMMENT ON COLUMN exchange.admin_outbox_retries.request_id IS '관리자별 중복 방지 키';
COMMENT ON COLUMN exchange.admin_outbox_retries.outbox_id IS '재발송 대상 ID. 없는 대상의 거절도 기록하므로 외래 키 없음';
COMMENT ON COLUMN exchange.admin_outbox_retries.reason IS '재시도 사유';
COMMENT ON COLUMN exchange.admin_outbox_retries.code IS '확정 결과. RETRY_PENDING은 트랜잭션 내부에서만 사용';
COMMENT ON COLUMN exchange.admin_outbox_retries.root_uuid IS '관리자 요청 흐름 UUID';
COMMENT ON COLUMN exchange.admin_outbox_retries.uuid IS '재예약 실행 UUID';
COMMENT ON COLUMN exchange.admin_outbox_retries.created_at IS '재예약 요청 기록 시각';
CREATE INDEX idx_outbox_failed_page ON exchange.outbox(created_at,id) WHERE status='FAILED';
INSERT INTO exchange.admin_permissions(code,description) VALUES
  ('OUTBOX_READ','알림 상태와 발송 시도 조회'),('OUTBOX_RETRY','실패한 알림 한 번 재시도');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT id,'OUTBOX_READ' FROM exchange.admin_roles WHERE code IN ('VIEWER','OPERATOR','SUPERADMIN');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT id,'OUTBOX_RETRY' FROM exchange.admin_roles WHERE code IN ('OPERATOR','SUPERADMIN');
