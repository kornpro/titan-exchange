package com.titanexchange.history;

import com.titanexchange.api.*;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Validate access on primary, then use an up-to-date read store or fall back to primary. */
@Service
public class TradeHistoryReads {
  private final CustomerHistoryMapper primary;
  private final JdbcTemplate sql;
  private final ReplicaReads replica;
  private final HistoryShards shards;

  public TradeHistoryReads(
      CustomerHistoryMapper primary, JdbcTemplate sql, ReplicaReads replica, HistoryShards shards) {
    this.primary = primary;
    this.sql = sql;
    this.replica = replica;
    this.shards = shards;
  }

  private boolean allowed(HistorySearch search) {
    return Boolean.TRUE.equals(
        sql.queryForObject(
            """
            SELECT EXISTS(SELECT 1 FROM exchange.principals p JOIN exchange.accounts a ON a.principal_id=p.id
            WHERE p.id=? AND p.enabled AND p.kind='CUSTOMER' AND a.kind='CUSTOMER')
            """,
            Boolean.class,
            search.actorId()));
  }

  public List<OrderDetail> orders(HistorySearch search) {
    if (!allowed(search)) return List.of();
    return replica.read(
        CustomerHistoryMapper.class,
        mapper -> mapper.findOrders(search),
        () -> primary.findOrders(search));
  }

  public List<TradeDetail> trades(HistorySearch search) {
    if (!allowed(search)) return List.of();
    if (shards.enabled() && !TransactionSynchronizationManager.isActualTransactionActive()) {
      // Delivery rows and trades share the same commit. Pending work prevents stale reads.
      boolean ready =
          Boolean.TRUE.equals(
              sql.queryForObject(
                  """
                  SELECT EXISTS(SELECT 1 FROM exchange.history_topology WHERE id=1 AND topology=? AND backfill_complete)
                  AND NOT EXISTS(SELECT 1 FROM exchange.history_deliveries WHERE delivered_at IS NULL LIMIT 1)
                  """,
                  Boolean.class,
                  shards.topology()));
      if (ready) {
        try {
          var result = shards.find(search);
          LoggerFactory.getLogger(getClass())
              .info("HISTORY_READ source=shard shard={}", shards.shard(search.actorId()));
          return result;
        } catch (DataAccessException unavailable) {
          LoggerFactory.getLogger(getClass())
              .warn("HISTORY_SHARD_FALLBACK type={}", unavailable.getClass().getSimpleName());
        }
      }
    }
    return replica.read(
        CustomerHistoryMapper.class,
        mapper -> mapper.findTrades(search),
        () -> primary.findTrades(search));
  }
}
