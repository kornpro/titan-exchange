package com.titanexchange.trading;

import com.titanexchange.TitanExchangeApplication;
import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/** 격리 리허설 전용. DDL과 초기 데이터 준비는 외부의 migrator 단계에서 끝냅니다. */
public class DatabaseRoleTradingProcess {
  public static void main(String[] args) throws Exception {
    String url = System.getenv("DB_URL");
    require(url != null && URI.create(url.substring(5)).getPath().equals("/titan_test"), "test DB");
    require("titan_app".equals(System.getenv("DB_USER")), "app role");
    try (var api = new RoleHttpsClient();
        var context =
            SpringApplication.run(
                TitanExchangeApplication.class,
                "--spring.flyway.enabled=false",
                "--server.port=0",
                "--titan.trading.engine-enabled=true",
                "--titan.security.enabled=true",
                "--titan.alerts.enabled=true",
                "--titan.alerts.url=" + api.alertUrl(),
                "--titan.alerts.bearer-token=",
                "--titan.security.issuer=" + RoleHttpsClient.ISSUER,
                "--titan.security.audience=" + RoleHttpsClient.AUDIENCE,
                "--titan.security.jwk-set-uri=" + api.jwksUrl())) {
      var sql = context.getBean(JdbcTemplate.class);
      require(
          "titan_app".equals(sql.queryForObject("SELECT current_user", String.class)),
          "session role");
      require(
          !Boolean.TRUE.equals(
              sql.queryForObject(
                  "SELECT rolsuper FROM pg_roles WHERE rolname=current_user", Boolean.class)),
          "not superuser");
      require(
          Boolean.TRUE.equals(
              sql.queryForObject(
                  "SELECT ssl FROM pg_stat_ssl WHERE pid=pg_backend_pid()", Boolean.class)),
          "current JDBC session uses TLS");
      api.connect(((WebServerApplicationContext) context).getWebServer().getPort());
      String beforeCold = snapshot(sql);
      long coldDelayMillis =
          api.verifyColdJwksFailureAndDelay(
              new PlaceOrder(
                  id(1), "cold-jwks-failure", id(21), Side.BUY, decimal("100"), decimal("1")));
      require(
          snapshot(sql).equals(beforeCold), "cold JWKS failures leave financial tables unchanged");
      String beforeAuth = snapshot(sql);
      api.verifyAuthRejections(
          new PlaceOrder(id(1), "auth-rejected", id(21), Side.BUY, decimal("100"), decimal("1")));
      require(snapshot(sql).equals(beforeAuth), "auth rejection leaves financial tables unchanged");
      require(api.fetchedKeys(), "real HTTPS JWKS fetch");
      String beforeRotation = snapshot(sql);
      api.verifyRotationAndOutage(
          new PlaceOrder(
              id(1), "jwks-unavailable", id(21), Side.BUY, decimal("100"), decimal("1")));
      require(
          snapshot(sql).equals(beforeRotation),
          "JWKS outage and key removal leave financial tables unchanged");
      if (args.length == 2) {
        String beforeExpiry = snapshot(sql);
        api.verifyCacheExpiry(
            new PlaceOrder(id(1), "jwks-expired", id(21), Side.BUY, decimal("100"), decimal("1")));
        require(
            snapshot(sql).equals(beforeExpiry), "expired JWKS leaves financial tables unchanged");
        Files.writeString(
            Path.of(args[1]),
            "cachedBeforeExpiry=true\n"
                + "expiredCacheOutage=401\n"
                + "recoveredSameToken=true\n"
                + "financialTablesUnchanged=true\n"
                + "waitSeconds=305\n");
      }
      String beforeAlert = snapshot(sql);
      api.verifyScheduledAlert(
          sql, new PlaceOrder(id(1), "jwks-alert", id(21), Side.BUY, decimal("100"), decimal("1")));
      require(snapshot(sql).equals(beforeAlert), "alert failures leave financial tables unchanged");
      var buy = new PlaceOrder(id(1), "role-buy", id(21), Side.BUY, decimal("100"), decimal("1"));
      var sell =
          new PlaceOrder(id(2), "role-sell", id(21), Side.SELL, decimal("90"), decimal("0.4"));
      var bought = api.place(buy);
      require("OPEN".equals(bought.status()), "stored buy response");
      api.verifyOrderOwnership(bought.orderId());
      var sold = api.place(sell);
      require("FILLED".equals(sold.status()), "sell filled");
      var cancel = new CancelOrder(id(1), "role-cancel", bought.orderId());
      var canceled = api.cancel(cancel);
      require("CANCELED".equals(canceled.status()), "cancel remainder");
      require(decimal(canceled.filledQuantity()).compareTo(decimal("0.4")) == 0, "filled quantity");
      require(
          decimal(canceled.canceledQuantity()).compareTo(decimal("0.6")) == 0, "canceled quantity");
      require(api.place(buy).equals(bought), "buy retry");
      require(api.place(sell).equals(sold), "sell retry");
      require(api.cancel(cancel).equals(canceled), "cancel retry");
      balance(sql, id(11), "TQUOTE", "999959.96");
      balance(sql, id(11), "TBASE", "0.4");
      balance(sql, id(12), "TBASE", "9999.6");
      balance(sql, id(12), "TQUOTE", "39.96");
      balance(
          sql, UUID.fromString(System.getenv("TITAN_TRADING_FEE_ACCOUNT_ID")), "TQUOTE", "0.08");
      require(count(sql, "commands") == 4, "opening plus three commands");
      require(count(sql, "orders") == 2, "orders");
      require(count(sql, "trades") == 1, "trade");
      require(count(sql, "outbox") == 3, "outbox");
      require(
          sql.queryForObject(
                  "SELECT count(*) FROM exchange.balances WHERE reserved<>0", Integer.class)
              == 0,
          "all reservations released");
      require(
          sql.queryForObject(
                  "SELECT count(*) FROM (SELECT ledger_transaction_id,asset_code FROM"
                      + " exchange.ledger_entries GROUP BY ledger_transaction_id,asset_code HAVING"
                      + " sum(amount)<>0) b",
                  Integer.class)
              == 0,
          "balanced ledger transactions");
      require(
          sql.queryForObject(
                  "SELECT count(*) FROM exchange.balances b LEFT JOIN (SELECT"
                      + " account_id,asset_code,sum(amount) FILTER (WHERE bucket='AVAILABLE') AS"
                      + " available,sum(amount) FILTER (WHERE bucket='RESERVED') AS reserved FROM"
                      + " exchange.ledger_entries GROUP BY account_id,asset_code) l"
                      + " USING(account_id,asset_code) WHERE b.available<>coalesce(l.available,0)"
                      + " OR b.reserved<>coalesce(l.reserved,0)",
                  Integer.class)
              == 0,
          "balances match opening and trading ledger");
      for (String table :
          new String[] {"trades", "account_trades", "ledger_transactions", "ledger_entries"}) {
        require(count(sql, table) > 0, "partition rows: " + table);
        require(
            sql.queryForObject(
                    "SELECT count(*) FROM exchange."
                        + table
                        + " t JOIN pg_class c ON c.oid=t.tableoid WHERE c.relname <> '"
                        + table
                        + "_' || to_char(t.recorded_at AT TIME ZONE 'UTC','YYYY_MM')",
                    Integer.class)
                == 0,
            "monthly destination: " + table);
      }
      String result =
          "commandId="
              + bought.commandId()
              + "\norderId="
              + bought.orderId()
              + "\nsellCommandId="
              + sold.commandId()
              + "\ncancelCommandId="
              + canceled.commandId()
              + "\nrootUuid="
              + bought.rootUuid()
              + "\nuuid="
              + bought.uuid()
              + "\n"
              + "coldJwks503=401\n"
              + "coldJwksDelay=401\n"
              + "coldJwksRecovery=true\n"
              + "coldDelayMillis="
              + coldDelayMillis
              + "\n"
              + "scheduledJwksAlert=true\n"
              + "jwksAlertRetry="
              + Boolean.getBoolean("titan.test.jwks-alert-retry")
              + "\n"
              + "jwksAlertResponseLoss="
              + Boolean.getBoolean("titan.test.jwks-alert-response-loss")
              + "\n"
              + "jwksAlertReceiverRestart="
              + Boolean.getBoolean("titan.test.jwks-alert-receiver-restart")
              + "\n"
              + "jwksAlertDatabaseReceiver="
              + (System.getenv("RECEIVER_DB_SCHEMA") != null)
              + "\n"
              + "jwksAlertConcurrentRequests="
              + Boolean.getBoolean("titan.test.jwks-alert-receiver-restart")
              + "\n"
              + "jwksAlertBodyConflict="
              + Boolean.getBoolean("titan.test.jwks-alert-receiver-restart")
              + "\n"
              + "jwksAlertCooldown=true\n"
              + "jwksAlertRecovery=true\n"
              + "keyRotation=true\n"
              + "removedKeyCached=true\n"
              + "removedKeyAfterRefresh=401\n"
              + "retainedKeysAccepted=true\n"
              + "cachedKeyDuringOutage=true\n"
              + "unknownKeyOutageStatus=401\n"
              + "https=true\n"
              + "jwks=true\n"
              + "authRejected=8\n"
              + "tls=true\n"
              + "commands=4\n"
              + "orders=2\n"
              + "trades=1\n"
              + "outbox=3\n"
              + "epoch="
              + sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class)
              + "\n";
      Files.writeString(Path.of(args[0]), result);
    }
  }

  private static String snapshot(JdbcTemplate sql) {
    // 엔진 시작 이후의 업무 테이블을 비교합니다. 로그·세션 같은 관측 데이터는 제외합니다.
    var result = new StringBuilder();
    for (String table :
        new String[] {
          "commands",
          "command_results",
          "orders",
          "trades",
          "account_trades",
          "balances",
          "ledger_transactions",
          "ledger_entries",
          "outbox",
          "outbox_payloads"
        }) {
      result.append(
          sql.queryForObject(
              "SELECT coalesce(jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text)::text,'[]') "
                  + "FROM exchange."
                  + table
                  + " t",
              String.class));
    }
    return result.toString();
  }

  private static void balance(JdbcTemplate sql, UUID account, String asset, String expected) {
    BigDecimal actual =
        sql.queryForObject(
            "SELECT available FROM exchange.balances WHERE account_id=? AND asset_code=?",
            BigDecimal.class,
            account,
            asset);
    require(actual != null && actual.compareTo(decimal(expected)) == 0, "balance: " + asset);
  }

  private static int count(JdbcTemplate sql, String table) {
    return sql.queryForObject("SELECT count(*) FROM exchange." + table, Integer.class);
  }

  private static UUID id(long value) {
    return new UUID(0, value);
  }

  private static BigDecimal decimal(String value) {
    return new BigDecimal(value);
  }

  private static void require(boolean value, String message) {
    if (!value) throw new IllegalStateException("Role trading check failed: " + message);
  }
}
