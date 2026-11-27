package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.api.*;
import com.titanexchange.history.*;
import com.titanexchange.matching.Side;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@org.junit.jupiter.api.Tag("large-history")
@EnabledIfEnvironmentVariable(named = "HISTORY_TEST_TOKEN", matches = ".+")
@TestPropertySource(properties = "titan.history.delivery-enabled=false")
class LargeHistoryDatabaseTest extends TradingDatabaseSupport {
  @Autowired CustomerHistoryService history;
  @Autowired HistoryShards shards;
  @Autowired TradeHistoryProjection projection;
  @Autowired ReplicaReads replica;

  @org.junit.jupiter.api.BeforeEach
  void clearShards() throws Exception {
    for (String url : System.getenv("HISTORY_SHARD_URLS").split(",")) {
      try (var connection =
              java.sql.DriverManager.getConnection(
                  url, System.getenv("HISTORY_DB_USER"), System.getenv("HISTORY_DB_PASSWORD"));
          var statement = connection.createStatement()) {
        statement.execute("TRUNCATE history.customer_trades");
      }
    }
  }

  private void trade() {
    place(SELLER_ACTOR, "sell-" + UUID.randomUUID(), Side.SELL, "100", "1");
    place(BUYER_ACTOR, "buy-" + UUID.randomUUID(), Side.BUY, "100", "1");
  }

  private void enable() {
    sql.update("INSERT INTO exchange.history_topology VALUES(1,'customer-v1-2',true)");
  }

  private Instant start() {
    return Instant.now().minusSeconds(60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
  }

  private Instant end() {
    return Instant.now().plusSeconds(60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
  }

  @Test
  void deliveryIsAtomicAndIdempotentAndCustomerPagesStayCorrect() {
    enable();
    trade();
    trade();
    trade();
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.history_deliveries WHERE delivered_at IS NULL",
                Integer.class))
        .isEqualTo(3);
    var before = history.trades(BUYER_ACTOR, start(), end(), null, null, 50, null).items();
    assertThat(before).hasSize(3); // Empty shards cannot hide pending source records.
    while (projection.runOnce()) {}
    Instant from = start(), to = end();
    var first = history.trades(BUYER_ACTOR, from, to, "TBASE-TQUOTE", Side.BUY, 2, null);
    var second =
        history.trades(BUYER_ACTOR, from, to, "TBASE-TQUOTE", Side.BUY, 2, first.nextCursor());
    assertThat(first.items()).hasSize(2);
    assertThat(second.items()).hasSize(1);
    var found = new ArrayList<>(first.items());
    found.addAll(second.items());
    assertThat(found).containsExactlyElementsOf(before);
    var trade = first.items().getFirst();
    shards.store(BUYER_ACTOR, trade);
    shards.store(BUYER_ACTOR, trade);
    assertThatThrownBy(
            () ->
                shards.store(
                    BUYER_ACTOR,
                    new TradeDetail(
                        trade.tradeId(),
                        trade.orderId(),
                        trade.market(),
                        trade.side(),
                        "999",
                        trade.quantity(),
                        trade.quoteAmount(),
                        trade.fee(),
                        trade.recordedAt())))
        .isInstanceOf(IllegalStateException.class);
    sql.update(
        "INSERT INTO exchange.history_deliveries(recorded_at,trade_id,root_uuid,parent_uuid) SELECT"
            + " t.recorded_at,t.id,c.root_uuid,c.execution_uuid FROM exchange.trades t JOIN"
            + " exchange.commands c ON c.id=t.command_id");
    while (projection.runOnce()) {} // Remote commit followed by retry does not duplicate rows.
    assertThat(history.trades(BUYER_ACTOR, start(), end(), null, null, 50, null).items())
        .hasSize(3);
    assertThat(history.trades(SELLER_ACTOR, start(), end(), null, null, 50, null).items())
        .extracting(TradeDetail::side)
        .containsOnly("SELL");
    sql.update("UPDATE exchange.principals SET enabled=false WHERE id=?", BUYER_ACTOR);
    assertThat(history.trades(BUYER_ACTOR, start(), end(), null, null, 50, null).items()).isEmpty();
  }

  @Test
  void shardOutageLeavesDeliveryPendingAndReadFallsBack() throws Exception {
    enable();
    trade();
    String node = System.getenv("HISTORY_TEST_SHARD");
    owned(node, "stop", "-t", "1");
    try {
      assertThatThrownBy(projection::runOnce).isInstanceOf(RuntimeException.class);
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.history_deliveries WHERE delivered_at IS NULL",
                  Integer.class))
          .isEqualTo(1);
      assertThat(history.trades(BUYER_ACTOR, start(), end(), null, null, 50, null).items())
          .hasSize(1);
    } finally {
      owned(node, "start");
      waitReady(node);
    }
    assertThat(projection.runOnce()).isTrue();
    // BUYER_ACTOR hashes to shard 1; SELLER_ACTOR hashes to shard 0.
    owned(node, "stop", "-t", "1");
    try {
      assertThat(history.trades(SELLER_ACTOR, start(), end(), null, null, 50, null).items())
          .hasSize(1);
    } finally {
      owned(node, "start");
      waitReady(node);
    }
  }

  @Test
  void replicaLagAndStoppedReplicaFallBackWithoutHidingCommittedRows() throws Exception {
    String node = System.getenv("HISTORY_TEST_REPLICA");
    execute(node, "SELECT pg_wal_replay_pause()");
    try {
      trade();
      assertThat(replica.read(CustomerHistoryMapper.class, mapper -> "replica", () -> "primary"))
          .isEqualTo("primary");
      assertThat(history.orders(BUYER_ACTOR, start(), end(), null, null, null, 50, null).items())
          .hasSize(1);
    } finally {
      execute(node, "SELECT pg_wal_replay_resume()");
    }
    boolean caught = false;
    for (int attempt = 0; attempt < 100; attempt++) {
      if (replica
          .read(CustomerHistoryMapper.class, mapper -> "replica", () -> "primary")
          .equals("replica")) {
        caught = true;
        break;
      }
      Thread.sleep(100);
    }
    assertThat(caught).isTrue();
    owned(node, "stop", "-t", "1");
    try {
      assertThat(history.orders(BUYER_ACTOR, start(), end(), null, null, null, 50, null).items())
          .hasSize(1);
    } finally {
      owned(node, "start");
      waitReady(node);
    }
  }

  private void execute(String node, String query) throws Exception {
    command(
        List.of(
            "docker",
            "exec",
            node,
            "psql",
            "-XqAt",
            "-U",
            "titan",
            "-d",
            "titan_test",
            "-v",
            "ON_ERROR_STOP=1",
            "-c",
            query));
  }

  private void owned(String node, String action, String... options) throws Exception {
    String token = System.getenv("HISTORY_TEST_TOKEN");
    assertThat(
            command(
                    List.of(
                        "docker",
                        "inspect",
                        "--format",
                        "{{index .Config.Labels \"titan.history.test\"}}",
                        node))
                .strip())
        .isEqualTo(token);
    var args = new ArrayList<>(List.of("docker", action));
    args.addAll(List.of(options));
    args.add(node);
    command(args);
  }

  private void waitReady(String node) throws Exception {
    for (int i = 0; i < 60; i++) {
      try {
        execute(node, "SELECT 1");
        return;
      } catch (IllegalStateException error) {
        Thread.sleep(500);
      }
    }
    throw new IllegalStateException("Test node unavailable");
  }

  private String command(List<String> args) throws Exception {
    Process p = new ProcessBuilder(args).redirectErrorStream(true).start();
    if (!p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
      p.destroyForcibly();
      throw new IllegalStateException("Test command timed out");
    }
    String output =
        new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    if (p.exitValue() != 0) throw new IllegalStateException(output);
    return output;
  }
}
