INSERT INTO exchange.admin_permissions(code,description) VALUES
  ('MARKET_PAUSE','시장 신규 주문 중지'), ('MARKET_RESUME','중지된 시장 재개');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT r.id,p.code FROM exchange.admin_roles r CROSS JOIN exchange.admin_permissions p
WHERE r.code IN ('OPERATOR','SUPERADMIN') AND p.code IN ('MARKET_PAUSE','MARKET_RESUME');
