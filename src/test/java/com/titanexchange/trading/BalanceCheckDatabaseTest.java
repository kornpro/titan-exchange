package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import com.titanexchange.reconciliation.BalanceCheckMapper;
import com.titanexchange.reconciliation.BalanceCheckService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class BalanceCheckDatabaseTest extends TradingDatabaseSupport {
  @Autowired BalanceCheckService checks;
  @Autowired BalanceCheckMapper mapper;

  private void knownDemo() {
    sql.update(
        "UPDATE exchange.principals SET"
            + " issuer='https://localhost:18444/realms/titan-demo',subject=? WHERE id=?",
        "10000000-0000-0000-0000-000000000001",
        BUYER_ACTOR);
    sql.update(
        "UPDATE exchange.principals SET"
            + " issuer='https://localhost:18444/realms/titan-demo',subject=? WHERE id=?",
        "10000000-0000-0000-0000-000000000002",
        SELLER_ACTOR);
    sql.update(
        "UPDATE exchange.balances SET available=1000000 WHERE account_id=? AND asset_code='TQUOTE'",
        BUYER);
    sql.update(
        "UPDATE exchange.balances SET available=10000 WHERE account_id=? AND asset_code='TBASE'",
        SELLER);
  }

  private void opening() throws Exception {
    sql.execute(Files.readString(Path.of("dev/opening-ledger.sql")));
  }

  @Test
  void recordsKnownOpeningOnceWithoutChangingCustomerBalances() throws Exception {
    knownDemo();
    assertThat(checks.check(BUYER, "TQUOTE").passed()).isFalse();
    opening();
    var first = checks.check(BUYER, "TQUOTE");
    assertThat(first.passed()).isTrue();
    assertThat(first.entryCount()).isEqualTo(1);
    assertThat(checks.check(uuid(14), "TQUOTE").passed()).isTrue();
    balance(BUYER, "TQUOTE", "1000000", "0");
    balance(uuid(14), "TQUOTE", "-1000000", "0");
    int commands = count("commands");
    int entries = count("ledger_entries");
    opening();
    assertThat(count("commands")).isEqualTo(commands);
    assertThat(count("ledger_entries")).isEqualTo(entries);
    assertLedgerAndReservations();
    assertThat(
            sql.queryForObject(
                "SELECT sum(available+reserved) FROM exchange.balances WHERE asset_code='TQUOTE'",
                java.math.BigDecimal.class))
        .isEqualByComparingTo("0");
  }

  @Test
  void upgradesExistingTradesAndKeepsEngineSequenceAndReservations() throws Exception {
    knownDemo();
    var buy = place(BUYER_ACTOR, "legacy-buy", Side.BUY, "100", "2");
    place(SELLER_ACTOR, "legacy-sell", Side.SELL, "100", "0.5");
    long before =
        sql.queryForObject("SELECT last_command_sequence FROM exchange.engine_state", Long.class);
    opening();
    balance(BUYER, "TQUOTE", "999800", "150");
    assertThat(checks.check(BUYER, "TQUOTE").passed()).isTrue();
    assertThat(checks.check(SELLER, "TBASE").passed()).isTrue();
    assertThat(
            sql.queryForObject(
                "SELECT last_command_sequence FROM exchange.engine_state", Long.class))
        .isEqualTo(before + 1);
    place(SELLER_ACTOR, "after-opening", Side.SELL, "100", "0.5");
    assertThat(checks.check(BUYER, "TQUOTE").passed()).isTrue();
    assertThat(checks.check(BUYER, "TBASE").passed()).isTrue();
  }

  @Test
  void refusesUnknownMoneyWithoutAddingAdjustmentOrPartialOpening() throws Exception {
    knownDemo();
    sql.update(
        "UPDATE exchange.balances SET available=available+1 WHERE account_id=? AND"
            + " asset_code='TQUOTE'",
        BUYER);
    assertThatThrownBy(this::opening).hasMessageContaining("Opening evidence does not match");
    assertThat(count("commands")).isZero();
    assertThat(count("ledger_entries")).isZero();
    assertThat(count("accounts")).isEqualTo(3);
    balance(BUYER, "TQUOTE", "1000001", "0");
  }

  @Test
  void refusesDifferentIdentitiesAndExistingFundingIdentity() throws Exception {
    assertThatThrownBy(this::opening).hasMessageContaining("Known demo customer identities");
    knownDemo();
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES (?,'TEST_FUNDING','ACTIVE')",
        uuid(14));
    assertThatThrownBy(this::opening).hasMessageContaining("Opening identity already exists");
    assertThat(count("commands")).isZero();
  }

  @Test
  void rollbackIncludesBothAssetsWhenSecondAssetWriteFails() throws Exception {
    knownDemo();
    try {
      sql.execute(
          "CREATE FUNCTION exchange.test_fail_opening() RETURNS trigger LANGUAGE plpgsql AS $$"
              + " BEGIN IF NEW.account_id='00000000-0000-0000-0000-00000000000e' AND"
              + " NEW.asset_code='TBASE' THEN RAISE EXCEPTION 'test opening rollback'; END IF;"
              + " RETURN NEW; END $$");
      sql.execute(
          "CREATE TRIGGER test_fail_opening BEFORE INSERT ON exchange.balances FOR EACH ROW EXECUTE"
              + " FUNCTION exchange.test_fail_opening()");
      assertThatThrownBy(this::opening).hasMessageContaining("test opening rollback");
      assertThat(count("ledger_entries")).isZero();
      assertThat(count("commands")).isZero();
      assertThat(count("accounts")).isEqualTo(3);
      assertThat(
              sql.queryForObject(
                  "SELECT last_command_sequence FROM exchange.engine_state", Long.class))
          .isZero();
    } finally {
      sql.execute("DROP TRIGGER IF EXISTS test_fail_opening ON exchange.balances");
      sql.execute("DROP FUNCTION IF EXISTS exchange.test_fail_opening()");
    }
  }

  @Test
  void detectsAvailableAndReservedDifferencesSeparatelyAndDoesNotRepairThem() throws Exception {
    knownDemo();
    opening();
    sql.update(
        "UPDATE exchange.balances SET available=available-1,reserved=reserved+1 WHERE account_id=?"
            + " AND asset_code='TQUOTE'",
        BUYER);
    var result = checks.check(BUYER, "TQUOTE");
    assertThat(result.passed()).isFalse();
    assertThat(result.buckets().get(0).differenceText()).isEqualTo("-1");
    assertThat(result.buckets().get(1).differenceText()).isEqualTo("1");
    opening(); // 시작을 반복해도 원래 숫자를 다시 맞추지 않습니다.
    balance(BUYER, "TQUOTE", "999999", "1");
  }

  @Test
  void emptyHistoryIsExplicitAndUnknownBalanceIsNotAValidReport() {
    var zero = checks.check(BUYER, "TBASE");
    assertThat(zero.passed()).isTrue();
    assertThat(zero.entryCount()).isZero();
    assertThat(checks.check(BUYER, "TQUOTE").passed()).isFalse();
    assertThat(checks.check(uuid(999), "TBASE")).isNull();
    assertThatThrownBy(() -> checks.check(BUYER, "TBASE' OR 1=1"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void concurrentCommitDoesNotMixBalanceWithNewerLedger() throws Exception {
    knownDemo();
    opening();
    var changingMapper =
        new BalanceCheckMapper() {
          public Balance balance(UUID accountId, String asset) {
            var row = mapper.balance(accountId, asset);
            java.util.concurrent.CompletableFuture.runAsync(
                    () ->
                        sql.update(
                            "UPDATE exchange.ledger_entries SET amount=amount+1 WHERE account_id=?"
                                + " AND asset_code='TQUOTE'",
                            BUYER))
                .join();
            return row;
          }

          public Totals totals(UUID accountId, String asset) {
            return mapper.totals(accountId, asset);
          }
        };
    assertThat(
            new BalanceCheckService(changingMapper, transactionManager)
                .check(BUYER, "TQUOTE")
                .passed())
        .isTrue();
    assertThat(checks.check(BUYER, "TQUOTE").passed()).isFalse();
  }
}
