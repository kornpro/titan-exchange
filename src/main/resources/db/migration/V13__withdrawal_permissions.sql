-- 공개 API/화면은 후속이며 내부 관리자 명령에도 같은 DB 권한 검증을 적용합니다.
INSERT INTO exchange.admin_permissions(code,description) VALUES
  ('WITHDRAWAL_APPROVE','모의 출금 승인'),('WITHDRAWAL_REJECT','모의 출금 거절');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT r.id,p.code FROM exchange.admin_roles r CROSS JOIN exchange.admin_permissions p
WHERE r.code IN ('OPERATOR','SUPERADMIN') AND p.code IN ('WITHDRAWAL_APPROVE','WITHDRAWAL_REJECT');
