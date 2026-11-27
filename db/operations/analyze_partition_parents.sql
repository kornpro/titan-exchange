-- 대량 적재 뒤 또는 운영 유지관리 시간에 관리자 연결로 실행합니다.
-- ANALYZE는 조회 계획용 통계 갱신입니다. 데이터를 삭제하거나 압축하지 않습니다.
\set ON_ERROR_STOP on
SET statement_timeout='60s';
SET lock_timeout='5s';
ANALYZE exchange.trades;
ANALYZE exchange.account_trades;
ANALYZE exchange.ledger_transactions;
ANALYZE exchange.ledger_entries;
ANALYZE exchange.transaction_events;
ANALYZE exchange.admin_audit_logs;
