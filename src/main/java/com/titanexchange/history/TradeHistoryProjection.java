package com.titanexchange.history;

import com.titanexchange.api.TradeDetail;
import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import java.sql.Timestamp;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** One delivery at a time: lock, copy both customer views, acknowledge. Retries are idempotent. */
@Component
public class TradeHistoryProjection {
  private final JdbcTemplate sql;
  private final HistoryShards shards;
  private final TransactionTemplate transaction;
  private volatile long retryAfter;

  @Value("${titan.history.delivery-enabled:true}")
  private boolean deliveryEnabled;

  public TradeHistoryProjection(
      JdbcTemplate sql, HistoryShards shards, PlatformTransactionManager manager) {
    this.sql = sql;
    this.shards = shards;
    this.transaction = new TransactionTemplate(manager);
    transaction.setTimeout(15);
  }

  @Scheduled(fixedDelayString = "${titan.history.delivery-delay-ms:100}", initialDelay = 5000)
  public void tick() {
    if (!deliveryEnabled || !shards.enabled() || System.nanoTime() < retryAfter) return;
    try (var scope = MdcScope.open(TraceContext.root())) {
      long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(1);
      for (int count = 0; count < 100 && System.nanoTime() < deadline; count++) {
        if (!runOnce()) break;
      }
    } catch (RuntimeException failure) {
      retryAfter = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
      LoggerFactory.getLogger(getClass())
          .error("HISTORY_DELIVERY_FAILED type={}", failure.getClass().getSimpleName());
    }
  }

  public boolean runOnce() {
    if (!shards.enabled()) return false;
    return Boolean.TRUE.equals(
        transaction.execute(
            status -> {
              boolean topologyMatches =
                  Boolean.TRUE.equals(
                      sql.queryForObject(
                          "SELECT EXISTS(SELECT 1 FROM exchange.history_topology WHERE id=1 AND"
                              + " topology=?)",
                          Boolean.class,
                          shards.topology()));
              if (!topologyMatches)
                throw new IllegalStateException(
                    "History topology not initialized; run data prepare");
              var pending =
                  sql.queryForList(
                      """
                      SELECT recorded_at,trade_id,root_uuid,parent_uuid FROM exchange.history_deliveries
                      WHERE delivered_at IS NULL ORDER BY recorded_at,trade_id LIMIT 1 FOR UPDATE SKIP LOCKED
                      """);
              if (pending.isEmpty()) return false;
              var delivery = pending.getFirst();
              UUID root = (UUID) delivery.get("root_uuid");
              UUID parent = (UUID) delivery.get("parent_uuid");
              try (var scope = MdcScope.open(TraceContext.childOf(root, parent))) {
                var rows =
                    sql.queryForList(
                        """
                        SELECT a.principal_id,t.id,t.recorded_at,m.symbol,at.side,
                          CASE WHEN at.side='BUY' THEN t.buyer_order_id ELSE t.seller_order_id END AS order_id,
                          t.price::text,t.quantity::text,t.quote_amount::text,
                          (CASE WHEN at.side='BUY' THEN t.buyer_fee ELSE t.seller_fee END)::text AS fee
                        FROM exchange.trades t JOIN exchange.account_trades at ON at.recorded_at=t.recorded_at AND at.trade_id=t.id
                        JOIN exchange.accounts a ON a.id=at.account_id JOIN exchange.markets m ON m.id=t.market_id
                        WHERE t.recorded_at=? AND t.id=? ORDER BY at.side
                        """,
                        delivery.get("recorded_at"),
                        delivery.get("trade_id"));
                if (rows.size() != 2)
                  throw new IllegalStateException("Trade history must have two customer views");
                for (var row : rows) {
                  UUID actor = (UUID) row.get("principal_id");
                  if (actor == null) throw new IllegalStateException("Trade customer missing");
                  shards.store(
                      actor,
                      new TradeDetail(
                          row.get("id").toString(),
                          row.get("order_id").toString(),
                          (String) row.get("symbol"),
                          (String) row.get("side"),
                          (String) row.get("price"),
                          (String) row.get("quantity"),
                          (String) row.get("quote_amount"),
                          (String) row.get("fee"),
                          ((Timestamp) row.get("recorded_at")).toInstant()));
                }
                sql.update(
                    "DELETE FROM exchange.history_deliveries WHERE"
                        + " recorded_at=? AND trade_id=?",
                    delivery.get("recorded_at"),
                    delivery.get("trade_id"));
                LoggerFactory.getLogger(getClass())
                    .info("HISTORY_DELIVERED trade_id={}", delivery.get("trade_id"));
                return true;
              }
            }));
  }
}
