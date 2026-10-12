-- 주문 대사는 해당 계정의 활성 예약과 해당 체결의 정산 원장만 읽습니다.
CREATE INDEX idx_orders_account_reservation
    ON exchange.orders(account_id, reserved_asset) INCLUDE (reserved_amount)
    WHERE status IN ('OPEN','PARTIALLY_FILLED');
CREATE INDEX idx_ledger_transactions_trade
    ON exchange.ledger_transactions(trade_id, recorded_at) WHERE trade_id IS NOT NULL;

INSERT INTO exchange.admin_permissions(code,description)
VALUES ('RECONCILIATION_READ','주문·체결·예약 잔고·정산 원장 점검');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT id,'RECONCILIATION_READ' FROM exchange.admin_roles
WHERE code IN ('VIEWER','OPERATOR','SUPERADMIN');
