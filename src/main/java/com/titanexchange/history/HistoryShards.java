package com.titanexchange.history;

import com.titanexchange.api.HistorySearch;
import com.titanexchange.api.TradeDetail;
import com.titanexchange.common.JsonSupport;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** A customer's immutable trade history has one owner shard. Balances are never stored here. */
@Component
public class HistoryShards {
  private final List<HikariDataSource> pools = new ArrayList<>();
  private final List<JdbcTemplate> databases = new ArrayList<>();
  private final String topology;

  public HistoryShards(
      @Value("${titan.history.shard-urls:}") String urls,
      @Value("${titan.history.username:}") String user,
      @Value("${titan.history.password:}") String password,
      @Value("${titan.history.topology:customer-v1-2}") String topology) {
    this.topology = topology;
    if (urls.isBlank()) return;
    String[] addresses = urls.split(",", -1);
    if (addresses.length < 2 || addresses.length > 8 || topology.isBlank())
      throw new IllegalArgumentException("History shards require 2..8 URLs and a topology name");
    try {
      for (int index = 0; index < addresses.length; index++) {
        var pool =
            ReplicaReads.openPool(
                "history-shard-" + index, addresses[index].strip(), user, password, false);
        pools.add(pool);
        var sql = new JdbcTemplate(pool);
        sql.setQueryTimeout(3);
        databases.add(sql);
      }
    } catch (RuntimeException error) {
      close();
      throw error;
    }
  }

  public boolean enabled() {
    return !databases.isEmpty();
  }

  public String topology() {
    return topology;
  }

  public int size() {
    return databases.size();
  }

  public int shard(UUID actor) {
    return Math.floorMod(actor.hashCode(), databases.size());
  }

  public void store(UUID actor, TradeDetail trade) {
    verifyIdentity(shard(actor));
    String body = JsonSupport.mapper().writeValueAsString(trade);
    // Same key + different content is corruption, not an update to overwrite silently.
    int written =
        databases
            .get(shard(actor))
            .update(
                """
                INSERT INTO history.customer_trades(actor_id,recorded_at,trade_id,body)
                VALUES(?,?,?,?::jsonb)
                ON CONFLICT(actor_id,recorded_at,trade_id) DO UPDATE SET body=EXCLUDED.body
                WHERE history.customer_trades.body=EXCLUDED.body
                """,
                actor,
                Timestamp.from(trade.recordedAt()),
                UUID.fromString(trade.tradeId()),
                body);
    if (written != 1) throw new IllegalStateException("History delivery content mismatch");
  }

  public List<TradeDetail> find(HistorySearch search) {
    verifyIdentity(shard(search.actorId()));
    var parameters = new ArrayList<Object>();
    parameters.add(search.actorId());
    parameters.add(Timestamp.from(search.from()));
    parameters.add(Timestamp.from(search.to()));
    var sql =
        new StringBuilder(
            """
            SELECT body::text FROM history.customer_trades
            WHERE actor_id=? AND recorded_at>=? AND recorded_at<?
            """);
    if (search.market() != null) {
      sql.append(" AND body @> ?::jsonb");
      parameters.add(JsonSupport.mapper().writeValueAsString(Map.of("market", search.market())));
    }
    if (search.side() != null) {
      sql.append(" AND body @> ?::jsonb");
      parameters.add(JsonSupport.mapper().writeValueAsString(Map.of("side", search.side().name())));
    }
    if (search.after() != null) {
      sql.append(" AND (recorded_at,trade_id)<(?,?)");
      parameters.add(Timestamp.from(search.after().time()));
      parameters.add(search.after().id());
    }
    sql.append(" ORDER BY recorded_at DESC,trade_id DESC LIMIT ?");
    parameters.add(search.limit());
    return databases
        .get(shard(search.actorId()))
        .query(
            sql.toString(),
            (row, index) -> JsonSupport.mapper().readValue(row.getString(1), TradeDetail.class),
            parameters.toArray());
  }

  private void verifyIdentity(int index) {
    boolean valid =
        Boolean.TRUE.equals(
            databases
                .get(index)
                .queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM history.node_identity WHERE id=1 AND topology=?"
                        + " AND shard_number=? AND shard_count=?)",
                    Boolean.class,
                    topology,
                    index,
                    databases.size()));
    if (!valid)
      throw new org.springframework.dao.DataIntegrityViolationException(
          "History shard identity mismatch");
  }

  @PreDestroy
  public void close() {
    pools.forEach(HikariDataSource::close);
  }
}
