INSERT INTO exchange.admin_permissions(code,description) VALUES
  ('ORDER_CANCEL','관리자 잔여 주문 취소'), ('AUDIT_READ','관리자 감사 기록 조회');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT r.id,p.code FROM exchange.admin_roles r CROSS JOIN exchange.admin_permissions p
WHERE r.code IN ('OPERATOR','SUPERADMIN') AND p.code IN ('ORDER_CANCEL','AUDIT_READ');
