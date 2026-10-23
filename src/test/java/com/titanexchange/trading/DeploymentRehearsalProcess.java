package com.titanexchange.trading;

import com.titanexchange.TitanExchangeApplication;
import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/** 보관한 JAR의 클래스·의존성으로 실행하는 리허설 전용 진입점입니다. */
public class DeploymentRehearsalProcess {
  public static void main(String[] args) throws Exception {
    String url = System.getenv("DB_URL");
    if (url == null || !URI.create(url.substring(5)).getPath().equals("/titan_test"))
      throw new IllegalStateException("전용 titan_test DB가 필요합니다.");
    String stage = args[0];
    if (!Set.of("before", "upgrade", "rollback", "prepare-incompatible", "reject-incompatible")
        .contains(stage)) throw new IllegalArgumentException("잘못된 단계");
    Path output = Path.of(args[1]);
    Properties checkpoint = new Properties();
    try (var reader = Files.newBufferedReader(output.resolve("checkpoint.properties"))) {
      checkpoint.load(reader);
    }
    try (var context =
        SpringApplication.run(
            TitanExchangeApplication.class,
            "--server.port=0",
            "--server.address=127.0.0.1",
            "--server.ssl.enabled=false",
            "--titan.trading.engine-enabled=true",
            "--titan.trading.fee-account-id=" + id(13),
            "--titan.admin.enabled=false",
            "--titan.security.enabled=false",
            "--titan.outbox.enabled=false",
            "--titan.alerts.enabled=false",
            "--titan.reconciliation.enabled=false",
            "--titan.reconciliation.transfer-enabled=false",
            "--titan.deposit.simulator-enabled=false",
            "--titan.withdrawal.simulator-enabled=false")) {
      var engine = context.getBean(TradingEngine.class);
      var sql = context.getBean(JdbcTemplate.class);
      int port = ((WebServerApplicationContext) context).getWebServer().getPort();
      try (var http = HttpClient.newHttpClient()) {
        var request =
            HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/actuator/health/readiness"))
                .timeout(Duration.ofSeconds(5))
                .build();
        require(
            http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode() == 200,
            "readiness");
      }
      var buy =
          new PlaceOrder(
              id(1), "backup-buy", id(21), Side.BUY, new BigDecimal("100"), BigDecimal.ONE);
      var replay = engine.submit(buy).await(Duration.ofSeconds(10));
      require(
          replay.commandId().toString().equals(checkpoint.getProperty("commandId")), "commandId");
      require(replay.orderId().toString().equals(checkpoint.getProperty("orderId")), "orderId");
      require(replay.uuid().toString().equals(checkpoint.getProperty("uuid")), "uuid");
      require(replay.rootUuid().toString().equals(checkpoint.getProperty("rootUuid")), "rootUuid");
      require(replay.status().equals("PARTIALLY_FILLED"), "stored outcome");
      require(
          new BigDecimal(replay.filledQuantity()).compareTo(new BigDecimal("0.4")) == 0,
          "stored filled quantity");
      require(
          new BigDecimal(replay.remainingQuantity()).compareTo(new BigDecimal("0.6")) == 0,
          "stored remaining quantity");
      if (stage.equals("prepare-incompatible")) {
        require(count(sql, "commands") == 2 && count(sql, "trades") == 1, "preserved state");
        writeNegativeResult(sql, output, stage, "PREPARED");
        return;
      }
      if (stage.equals("reject-incompatible")) {
        rejectIncompatibleOrder(engine, sql, port, output, stage);
        return;
      }
      int beforeCommands = stage.equals("rollback") ? 3 : 2;
      require(count(sql, "commands") == beforeCommands, "preserved commands");
      require(count(sql, "trades") == beforeCommands - 1, "preserved trades");
      if (!stage.equals("before")) {
        String quantity = stage.equals("upgrade") ? "0.2" : "0.4";
        var sell =
            new PlaceOrder(
                id(2),
                "release-" + stage,
                id(21),
                Side.SELL,
                new BigDecimal("100"),
                new BigDecimal(quantity));
        var filled = engine.submit(sell).await(Duration.ofSeconds(10));
        require(filled.status().equals("FILLED"), "new trade");
        require(engine.submit(sell).await(Duration.ofSeconds(10)).equals(filled), "sell replay");
      }
      require(engine.submit(buy).await(Duration.ofSeconds(10)).equals(replay), "buy replay");
      int commands = stage.equals("before") ? 2 : stage.equals("upgrade") ? 3 : 4;
      require(count(sql, "commands") == commands, "commands");
      require(count(sql, "orders") == commands, "orders");
      require(count(sql, "trades") == commands - 1, "trades");
      require(count(sql, "outbox") == commands, "outbox");
      String reserved = stage.equals("before") ? "60" : stage.equals("upgrade") ? "40" : "0";
      String base = stage.equals("before") ? "0.4" : stage.equals("upgrade") ? "0.6" : "1";
      String sellerQuote = stage.equals("before") ? "36" : stage.equals("upgrade") ? "56" : "96";
      decimal(
          sql,
          "SELECT available FROM exchange.balances WHERE account_id='"
              + id(11)
              + "' AND asset_code='TQUOTE'",
          "904");
      decimal(
          sql,
          "SELECT reserved FROM exchange.balances WHERE account_id='"
              + id(11)
              + "' AND asset_code='TQUOTE'",
          reserved);
      decimal(
          sql,
          "SELECT available FROM exchange.balances WHERE account_id='"
              + id(11)
              + "' AND asset_code='TBASE'",
          base);
      decimal(
          sql,
          "SELECT available FROM exchange.balances WHERE account_id='"
              + id(12)
              + "' AND asset_code='TQUOTE'",
          sellerQuote);
      String sellerBase = stage.equals("before") ? "9.6" : stage.equals("upgrade") ? "9.4" : "9";
      decimal(
          sql,
          "SELECT available FROM exchange.balances WHERE account_id='"
              + id(12)
              + "' AND asset_code='TBASE'",
          sellerBase);
      require(
          sql.queryForObject(
                  "SELECT count(*) FROM (SELECT ledger_transaction_id,asset_code FROM"
                      + " exchange.ledger_entries GROUP BY ledger_transaction_id,asset_code HAVING"
                      + " sum(amount)<>0) b",
                  Integer.class)
              == 0,
          "ledger balance");
      require(
          sql.queryForObject(
                  "SELECT count(*) FROM exchange.balances b WHERE b.reserved<>COALESCE((SELECT"
                      + " sum(o.reserved_amount) FROM exchange.orders o WHERE"
                      + " o.account_id=b.account_id AND o.reserved_asset=b.asset_code),0)",
                  Integer.class)
              == 0,
          "reservations");
      long epoch = sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class);
      require(epoch > Long.parseLong(checkpoint.getProperty("epoch")), "epoch advanced");
      require(
          sql.queryForObject("SELECT last_command_sequence FROM exchange.engine_state", Long.class)
              == commands,
          "sequence");
      Files.writeString(
          output.resolve(stage + "-result.txt"),
          "PASS\nstage="
              + stage
              + "\nepoch="
              + epoch
              + "\ncommands="
              + commands
              + "\ntrades="
              + (commands - 1)
              + "\nreadiness=200\n");
    }
  }

  private static Map<String, List<String>> tradingSnapshot(JdbcTemplate sql) {
    var result = new TreeMap<String, List<String>>();
    for (String table :
        List.of(
            "commands",
            "orders",
            "trades",
            "balances",
            "ledger_entries",
            "ledger_transactions",
            "outbox",
            "outbox_payloads")) {
      result.put(
          table,
          sql.queryForList(
              "SELECT to_jsonb(t)::text FROM exchange."
                  + table
                  + " t ORDER BY to_jsonb(t)::text COLLATE \"C\"",
              String.class));
    }
    return result;
  }

  private static void rejectIncompatibleOrder(
      TradingEngine engine, JdbcTemplate sql, int port, Path output, String stage)
      throws Exception {
    var before = tradingSnapshot(sql);
    var request =
        new PlaceOrder(
            id(2),
            "incompatible-sell",
            id(21),
            Side.SELL,
            new BigDecimal("100"),
            new BigDecimal("0.2"));
    boolean expectedFailure = false;
    try {
      engine.submit(request).await(Duration.ofSeconds(10));
    } catch (java.util.concurrent.ExecutionException error) {
      for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause()) {
        if (cause instanceof java.sql.SQLException failure
            && "23514".equals(failure.getSQLState())
            && failure.getMessage().contains("rehearsal_min_quantity")) expectedFailure = true;
      }
    }
    require(expectedFailure, "exact check constraint failure");
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
    while (engine.state() != TradingEngine.State.FAILED && System.nanoTime() < deadline)
      Thread.sleep(10);
    require(engine.state() == TradingEngine.State.FAILED, "engine failed closed");
    engine.stop();
    require(before.equals(tradingSnapshot(sql)), "all financial rows rolled back");
    require(
        sql.queryForObject("SELECT last_command_sequence FROM exchange.engine_state", Long.class)
            == 2L,
        "sequence unchanged");
    try (var http = HttpClient.newHttpClient()) {
      var probe =
          HttpRequest.newBuilder(
                  URI.create("http://127.0.0.1:" + port + "/actuator/health/readiness"))
              .timeout(Duration.ofSeconds(5))
              .build();
      require(
          http.send(probe, HttpResponse.BodyHandlers.ofString()).statusCode() == 503,
          "readiness after failure");
    }
    writeNegativeResult(
        sql, output, stage, "EXPECTED_REJECTION_23514;readiness_before=200;readiness_after=503");
  }

  private static void writeNegativeResult(
      JdbcTemplate sql, Path output, String stage, String outcome) throws Exception {
    long epoch = sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class);
    Files.writeString(
        output.resolve(stage + "-result.txt"),
        "outcome="
            + outcome
            + "\nepoch="
            + epoch
            + "\ncommands=2\ntrades=1\ncompatibility=INCOMPATIBLE\n");
  }

  private static UUID id(int value) {
    return new UUID(0, value);
  }

  private static int count(JdbcTemplate sql, String table) {
    return sql.queryForObject("SELECT count(*) FROM exchange." + table, Integer.class);
  }

  private static void decimal(JdbcTemplate sql, String query, String expected) {
    require(
        sql.queryForObject(query, BigDecimal.class).compareTo(new BigDecimal(expected)) == 0,
        "balance");
  }

  private static void require(boolean condition, String label) {
    if (!condition) throw new IllegalStateException("Rehearsal failed: " + label);
  }
}
