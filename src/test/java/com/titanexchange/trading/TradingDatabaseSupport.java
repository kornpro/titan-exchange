package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@Tag("database")
abstract class TradingDatabaseSupport {
  protected static final UUID BUYER_ACTOR = uuid(1);
  protected static final UUID SELLER_ACTOR = uuid(2);
  protected static final UUID BUYER = uuid(11);
  protected static final UUID SELLER = uuid(12);
  protected static final UUID FEE = uuid(13);
  protected static final UUID MARKET = uuid(21);
  @Autowired OrderTransactionService service;
  @Autowired LedgerWriter ledger;
  @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
  @Autowired DataSource dataSource;
  protected JdbcTemplate sql;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("titan.reference-audit.enabled", () -> "false");
    String url = System.getenv("TEST_DB_URL");
    if (url == null || !java.net.URI.create(url.substring(5)).getPath().equals("/titan_test")) {
      throw new IllegalStateException("전용 titan_test DB가 필요합니다.");
    }
    registry.add("spring.datasource.url", () -> url);
    registry.add("spring.datasource.username", () -> System.getenv("TEST_DB_USER"));
    registry.add(
        "spring.datasource.password", () -> System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
    registry.add("titan.trading.fee-account-id", FEE::toString);
  }

  @BeforeEach
  void prepare() {
    sql = new JdbcTemplate(dataSource);
    clean();
    // 기본 파티션은 이 전용 테스트 DB에서만 사용합니다. 운영은 월별 사전 생성입니다.
    for (String table :
        new String[] {
          "trades",
          "account_trades",
          "ledger_transactions",
          "ledger_entries",
          "transaction_events",
          "admin_audit_logs"
        }) {
      sql.execute(
          "CREATE TABLE IF NOT EXISTS exchange."
              + table
              + "_test_default PARTITION OF exchange."
              + table
              + " DEFAULT");
    }
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES (?,"
            + " 'CUSTOMER','test','buyer'), (?, 'CUSTOMER','test','seller')",
        BUYER_ACTOR,
        SELLER_ACTOR);
    sql.update(
        "INSERT INTO exchange.accounts(id,principal_id,kind,status) VALUES"
            + " (?,?,'CUSTOMER','ACTIVE'),(?,?,'CUSTOMER','ACTIVE'),(?,NULL,'FEE','ACTIVE')",
        BUYER,
        BUYER_ACTOR,
        SELLER,
        SELLER_ACTOR,
        FEE);
    sql.execute("INSERT INTO exchange.assets VALUES ('TBASE',2,TRUE),('TQUOTE',2,TRUE)");
    sql.execute(
        "BEGIN; INSERT INTO"
            + " exchange.markets(id,symbol,base_asset,quote_asset,status,current_rule_version)"
            + " VALUES ('"
            + MARKET
            + "','TBASE-TQUOTE','TBASE','TQUOTE','OPEN',1); INSERT INTO"
            + " exchange.market_rules(market_id,version,price_tick,quantity_step,min_order_amount,max_order_amount,max_order_quantity,fee_rate)"
            + " VALUES ('"
            + MARKET
            + "',1,1,0.01,0.01,100000000,1000000,0); COMMIT;");
    sql.update(
        "INSERT INTO exchange.balances(account_id,account_kind,asset_code,available) VALUES"
            + " (?,'CUSTOMER','TQUOTE',1000),(?,'CUSTOMER','TBASE',0),(?,'CUSTOMER','TBASE',10),(?,'CUSTOMER','TQUOTE',0)",
        BUYER,
        BUYER,
        SELLER,
        SELLER);
  }

  @AfterEach
  void clean() {
    if (sql == null) return;
    sql.execute("TRUNCATE exchange.history_deliveries,exchange.history_topology");
    sql.execute("DROP TRIGGER IF EXISTS test_fail_audit ON exchange.admin_audit_logs");
    sql.execute("DROP FUNCTION IF EXISTS exchange.test_fail_audit()");
    sql.execute("DROP TRIGGER IF EXISTS test_fail_outbox ON exchange.outbox");
    sql.execute("DROP FUNCTION IF EXISTS exchange.test_fail_outbox()");
    // 외래 키 CASCADE에 의존하지 않고 보존된 관계 목록으로 시험 자료의 범위를 명시합니다.
    String cleanup = sql.queryForObject("""
        WITH RECURSIVE affected(name) AS (
          SELECT unnest(ARRAY['order_replay_journal','order_replay_snapshot','kafka_order_receipts',
                             'balance_check_batches','principals','assets','commands'])
          UNION
          SELECT r.child_table FROM exchange.reference_rules r JOIN affected a ON r.parent_table=a.name
        ) SELECT 'TRUNCATE '||string_agg(format('exchange.%I',name),',') FROM affected
        """, String.class);
    sql.execute(cleanup);
    sql.execute("UPDATE exchange.reference_audit_state SET cursor_key=NULL,cycle_errors=0,status='PENDING',last_checked_at=NULL,last_completed_at=NULL,sample_key=NULL,error_type=NULL");
    sql.execute("UPDATE exchange.kafka_order_checkpoint SET last_sequence=0 WHERE id=1");
    sql.execute(
        "UPDATE exchange.engine_state SET last_command_sequence=0, owner_uuid=NULL WHERE id=1");
  }

  protected OrderOutcome place(UUID actor, String key, Side side, String price, String quantity) {
    return service.place(
        new PlaceOrder(actor, key, MARKET, side, new BigDecimal(price), new BigDecimal(quantity)));
  }

  protected void balance(UUID account, String asset, String available, String reserved) {
    assertThat(
            sql.queryForObject(
                "SELECT available FROM exchange.balances WHERE account_id=? AND asset_code=?",
                BigDecimal.class,
                account,
                asset))
        .isEqualByComparingTo(available);
    assertThat(
            sql.queryForObject(
                "SELECT reserved FROM exchange.balances WHERE account_id=? AND asset_code=?",
                BigDecimal.class,
                account,
                asset))
        .isEqualByComparingTo(reserved);
  }

  protected void assertLedgerAndReservations() {
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM (SELECT ledger_transaction_id,asset_code FROM"
                    + " exchange.ledger_entries GROUP BY ledger_transaction_id,asset_code HAVING"
                    + " sum(amount)<>0) broken",
                Integer.class))
        .isZero();
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.balances b WHERE b.reserved <> COALESCE((SELECT"
                    + " sum(o.reserved_amount) FROM exchange.orders o WHERE"
                    + " o.account_id=b.account_id AND o.reserved_asset=b.asset_code),0) +"
                    + " COALESCE((SELECT sum(w.reserved_amount) FROM exchange.withdrawals w WHERE"
                    + " w.account_id=b.account_id AND w.asset_code=b.asset_code),0)",
                Integer.class))
        .isZero();
  }

  protected int count(String table) {
    return sql.queryForObject("SELECT count(*) FROM exchange." + table, Integer.class);
  }

  protected static UUID uuid(int value) {
    return new UUID(0, value);
  }
}
