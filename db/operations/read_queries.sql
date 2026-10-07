-- MyBatis XML로 옮길 검색 SQL의 기준. :name은 설명용 바인딩 변수다.
-- 첫 페이지는 cursor 조건을 생략한다. 실제 Mapper는 #{name}을 사용한다.
-- 기간의 끝은 항상 배타적이며 조회 기준 시각은 다음 페이지에도 유지한다.

-- 사용자별 주문: idx_orders_account_page 사용 후보
SELECT id, market_id, side, limit_price, original_quantity,
       filled_quantity, remaining_quantity, status, created_at
FROM exchange.orders
WHERE account_id = :account_id
  AND created_at >= :from_time AND created_at < :to_time
  AND (created_at, id) < (:cursor_time, :cursor_id)
ORDER BY created_at DESC, id DESC
LIMIT :page_size_plus_one;

-- 사용자별 체결: 큰 orders 조인/OR 검색 대신 얇은 account_trades에서 먼저 페이지를 자른다.
WITH page AS MATERIALIZED (
    SELECT recorded_at, trade_id, side
    FROM exchange.account_trades
    WHERE account_id = :account_id
      AND recorded_at >= :from_time AND recorded_at < :to_time
      AND (recorded_at, trade_id) < (:cursor_time, :cursor_id)
    ORDER BY recorded_at DESC, trade_id DESC
    LIMIT :page_size_plus_one
)
SELECT p.side, t.*
FROM page p
JOIN exchange.trades t ON t.recorded_at = p.recorded_at AND t.id = p.trade_id
WHERE t.recorded_at >= :from_time AND t.recorded_at < :to_time
ORDER BY p.recorded_at DESC, p.trade_id DESC;

-- 명령 ID를 알면 recorded_at를 먼저 확인한 뒤 해당 파티션만 조회한다.
SELECT recorded_at FROM exchange.commands WHERE id = :command_id;
SELECT * FROM exchange.transaction_events
WHERE command_id = :command_id AND recorded_at = :recorded_at
ORDER BY transaction_sequence;

-- 발송 후보 확보: 아래 SELECT와 lease 상태 변경은 같은 짧은 트랜잭션이다.
-- 외부 HTTP 호출 중에는 행 잠금을 잡고 있지 않는다.
SELECT id FROM exchange.outbox
WHERE status IN ('PENDING','RETRY_WAIT') AND next_attempt_at <= CURRENT_TIMESTAMP
ORDER BY next_attempt_at, id
LIMIT :batch_size
FOR UPDATE SKIP LOCKED;
-- UPDATE ... WHERE id = :id; 상태 PROCESSING, lease_owner/lease_until 설정, attempt 행 추가.
-- 완료 기록은 id + lease_owner + 현재 attempt를 확인해 오래된 작업자의 결과를 거부한다.
