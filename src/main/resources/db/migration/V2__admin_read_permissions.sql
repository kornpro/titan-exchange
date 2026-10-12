-- 관리자 계정은 자동 생성하지 않습니다. 운영자가 확인한 OIDC 주체만 별도 등록합니다.
INSERT INTO exchange.admin_permissions(code, description) VALUES
  ('MARKET_READ', '시장 목록 조회'), ('ORDER_READ', '전체 고객 주문 상세 조회');
INSERT INTO exchange.admin_roles(id, code, name) VALUES
  ('00000000-0000-0000-0000-000000000101', 'VIEWER', '조회 관리자'),
  ('00000000-0000-0000-0000-000000000102', 'OPERATOR', '운영 관리자'),
  ('00000000-0000-0000-0000-000000000103', 'SUPERADMIN', '최고 관리자');
-- 아직 구현하지 않은 변경 권한은 부여하지 않습니다. 최고 관리자도 명시된 권한만 가집니다.
INSERT INTO exchange.admin_role_permissions(role_id, permission_code)
SELECT r.id, p.code FROM exchange.admin_roles r CROSS JOIN exchange.admin_permissions p
WHERE r.code IN ('VIEWER','OPERATOR','SUPERADMIN') AND p.code IN ('MARKET_READ','ORDER_READ');
