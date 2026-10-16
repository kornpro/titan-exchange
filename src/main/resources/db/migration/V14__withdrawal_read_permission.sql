INSERT INTO exchange.admin_permissions(code,description) VALUES ('WITHDRAWAL_READ','모의 출금 조회');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT id,'WITHDRAWAL_READ' FROM exchange.admin_roles WHERE code IN ('VIEWER','OPERATOR','SUPERADMIN');
-- 상태 필터가 없는 관리자 기간 조회용입니다. 상태별 조회는 기존 인덱스를 사용합니다.
CREATE INDEX idx_withdrawals_created ON exchange.withdrawals(created_at,id);
