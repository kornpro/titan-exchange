package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.assertThat;

import com.titanexchange.matching.Side;
import com.titanexchange.reconciliation.OrderCheck;
import com.titanexchange.reconciliation.OrderCheckService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class OrderCheckDatabaseTest extends TradingDatabaseSupport {
  @Autowired OrderCheckService checks;
  @Autowired com.titanexchange.reconciliation.OrderCheckMapper mapper;

  @Test
  void checksOpenPartialFilledAndCanceledOrdersWithoutChangingBalances() throws Exception {
    var buy = place(BUYER_ACTOR, "check-buy", Side.BUY, "100", "1");
    assertThat(checks.check(buy.orderId()).passed()).isTrue();
    place(SELLER_ACTOR, "check-sell", Side.SELL, "100", "0.25");
    assertThat(checks.check(buy.orderId()).passed()).isTrue();
    place(SELLER_ACTOR, "check-sell-rest", Side.SELL, "100", "0.75");
    assertThat(checks.check(buy.orderId()).passed()).isTrue();
    balance(BUYER, "TQUOTE", "900", "0");
    var open = place(BUYER_ACTOR, "check-cancel", Side.BUY, "90", "1");
    var engine = new TradingEngine(service, dataSource, 10, false);
    engine.start();
    try {
      engine
          .submit(new CancelOrder(BUYER_ACTOR, "cancel-check", open.orderId()))
          .await(java.time.Duration.ofSeconds(5));
    } finally {
      engine.stop();
    }
    assertThat(checks.check(open.orderId()).passed()).isTrue();
    balance(BUYER, "TQUOTE", "900", "0");
  }

  @Test
  void usesOrderRuleAndRoundsFeeDown() {
    sql.execute("UPDATE exchange.market_rules SET fee_rate=0.001 WHERE version=1");
    var buy = place(BUYER_ACTOR, "fee-check", Side.BUY, "99", "0.13");
    assertThat(checks.check(buy.orderId()).passed()).isTrue();
    assertThat(item(checks.check(buy.orderId()), "주문 예약 금액").expected()).isEqualTo("12.88");
    sql.execute(
        "INSERT INTO exchange.market_rules SELECT"
            + " market_id,2,price_tick,quantity_step,min_order_amount,max_order_amount,max_order_quantity,0.02,created_at"
            + " FROM exchange.market_rules WHERE version=1");
    sql.execute("UPDATE exchange.markets SET current_rule_version=2");
    assertThat(checks.check(buy.orderId()).passed()).isTrue();
  }

  @Test
  void detectsFilledQuantityEvenWhenOrderInternalSumIsValid() {
    var buy = place(BUYER_ACTOR, "wrong-filled", Side.BUY, "100", "1");
    sql.update(
        "UPDATE exchange.orders SET filled_quantity=0.1,remaining_quantity=0.9,"
            + "status='PARTIALLY_FILLED' WHERE id=?",
        buy.orderId());
    var report = checks.check(buy.orderId());
    assertThat(report.passed()).isFalse();
    assertThat(item(report, "누적 체결 수량").passed()).isFalse();
    assertThat(item(report, "주문 예약 금액").passed()).isFalse();
  }

  @Test
  void includesOtherOrdersWhenComparingAccountReservation() {
    var buy = place(BUYER_ACTOR, "reservation-one", Side.BUY, "100", "1");
    place(BUYER_ACTOR, "reservation-two", Side.BUY, "90", "2");
    assertThat(checks.check(buy.orderId()).passed()).isTrue();
    sql.update(
        "UPDATE exchange.balances SET reserved=reserved+1 WHERE account_id=? AND"
            + " asset_code='TQUOTE'",
        BUYER);
    assertThat(item(checks.check(buy.orderId()), "계정 예약 잔고 (같은 자산의 모든 주문)").passed()).isFalse();
  }

  @Test
  void detectsMissingAndEmptySettlement() {
    UUID order = matched();
    sql.execute(
        "DELETE FROM exchange.ledger_entries WHERE ledger_transaction_id IN "
            + "(SELECT id FROM exchange.ledger_transactions WHERE type='TRADE_SETTLEMENT')");
    assertThat(item(checks.check(order), "항목이 없거나 자산별 합계가 0이 아닌 정산 원장 수").actual()).isEqualTo("1");
    sql.execute("DELETE FROM exchange.ledger_transactions WHERE type='TRADE_SETTLEMENT'");
    assertThat(item(checks.check(order), "원장 연결이 없거나 여러 개인 체결 수").actual()).isEqualTo("1");
  }

  @Test
  void detectsDuplicateSettlementAndUnbalancedEntries() {
    UUID order = matched();
    sql.execute(
        "UPDATE exchange.ledger_entries SET amount=amount+1 WHERE amount>0 AND asset_code='TBASE'");
    assertThat(item(checks.check(order), "항목이 없거나 자산별 합계가 0이 아닌 정산 원장 수").actual()).isEqualTo("1");
    sql.execute(
        "INSERT INTO"
            + " exchange.ledger_transactions(recorded_at,id,command_id,operation_index,trade_id,type)"
            + " SELECT recorded_at,gen_random_uuid(),command_id,999,trade_id,type FROM"
            + " exchange.ledger_transactions WHERE type='TRADE_SETTLEMENT'");
    assertThat(item(checks.check(order), "원장 연결이 없거나 여러 개인 체결 수").actual()).isEqualTo("1");
  }

  @Test
  void concurrentCommitDoesNotMixSnapshotValues() {
    var buy = place(BUYER_ACTOR, "snapshot", Side.BUY, "100", "1");
    var changingMapper =
        new com.titanexchange.reconciliation.OrderCheckMapper() {
          public Order findOrder(UUID id) {
            var order = mapper.findOrder(id);
            // 첫 조회 뒤 다른 연결에서 커밋합니다. 뒤의 잔고 조회는 이전 스냅샷을 읽어야 합니다.
            java.util.concurrent.CompletableFuture.runAsync(
                    () ->
                        sql.update(
                            "UPDATE exchange.balances SET reserved=reserved+1 WHERE account_id=?"
                                + " AND asset_code='TQUOTE'",
                            BUYER))
                .join();
            return order;
          }

          public TradeTotals tradeTotals(UUID id, java.time.Instant from) {
            return mapper.tradeTotals(id, from);
          }

          public long mismatchedSettlements(UUID id, java.time.Instant from, String feeAccount) {
            return mapper.mismatchedSettlements(id, from, feeAccount);
          }

          public java.math.BigDecimal reservedBalance(String account, String asset) {
            return mapper.reservedBalance(account, asset);
          }

          public java.math.BigDecimal reservedOrders(String account, String asset) {
            return mapper.reservedOrders(account, asset);
          }
        };
    var concurrentCheck = new OrderCheckService(changingMapper, transactionManager, FEE.toString());
    assertThat(concurrentCheck.check(buy.orderId()).passed()).isTrue();
    assertThat(checks.check(buy.orderId()).passed()).isFalse();
  }

  @Test
  void detectsWrongRecipientEvenWhenAssetTotalsAreZero() {
    UUID order = matched();
    sql.update(
        "UPDATE exchange.ledger_entries SET account_id=? WHERE asset_code='TBASE' AND amount>0",
        SELLER);
    var report = checks.check(order);
    assertThat(item(report, "항목이 없거나 자산별 합계가 0이 아닌 정산 원장 수").passed()).isTrue();
    assertThat(item(report, "계정·자산·잔고 구분·금액이 다른 체결 수").actual()).isEqualTo("1");
  }

  @Test
  void detectsBalancedWrongAmountsAndWrongBucket() {
    UUID order = matched();
    sql.execute(
        "UPDATE exchange.ledger_entries SET amount=amount*2 WHERE asset_code='TBASE' AND"
            + " ledger_transaction_id IN (SELECT id FROM exchange.ledger_transactions WHERE"
            + " type='TRADE_SETTLEMENT')");
    assertThat(item(checks.check(order), "계정·자산·잔고 구분·금액이 다른 체결 수").actual()).isEqualTo("1");
    sql.execute(
        "UPDATE exchange.ledger_entries SET amount=amount/2 WHERE asset_code='TBASE' AND"
            + " ledger_transaction_id IN (SELECT id FROM exchange.ledger_transactions WHERE"
            + " type='TRADE_SETTLEMENT')");
    sql.execute(
        "UPDATE exchange.ledger_entries SET bucket='RESERVED' WHERE asset_code='TBASE' AND"
            + " amount>0");
    assertThat(item(checks.check(order), "계정·자산·잔고 구분·금액이 다른 체결 수").actual()).isEqualTo("1");
  }

  @Test
  void checksNonzeroFeesAndTheirRecipient() {
    sql.execute("UPDATE exchange.market_rules SET fee_rate=0.01 WHERE version=1");
    UUID order = matched();
    sql.update(
        "UPDATE exchange.ledger_entries SET account_id=? WHERE account_id=? AND"
            + " asset_code='TQUOTE'",
        SELLER,
        FEE);
    assertThat(item(checks.check(order), "계정·자산·잔고 구분·금액이 다른 체결 수").actual()).isEqualTo("1");
  }

  @Test
  void extraBalancedEntriesAreNotHiddenBySummingThem() {
    UUID order = matched();
    sql.execute(
        "INSERT INTO"
            + " exchange.ledger_entries(recorded_at,id,ledger_transaction_id,entry_index,account_id,asset_code,bucket,amount)"
            + " SELECT"
            + " recorded_at,gen_random_uuid(),ledger_transaction_id,entry_index+100,account_id,asset_code,bucket,amount"
            + " FROM exchange.ledger_entries WHERE ledger_transaction_id IN (SELECT id FROM"
            + " exchange.ledger_transactions WHERE type='TRADE_SETTLEMENT')");
    assertThat(item(checks.check(order), "항목이 없거나 자산별 합계가 0이 아닌 정산 원장 수").passed()).isTrue();
    assertThat(item(checks.check(order), "계정·자산·잔고 구분·금액이 다른 체결 수").actual()).isEqualTo("1");
  }

  @Test
  void unknownOrderHasNoNormalReport() {
    assertThat(checks.check(uuid(999))).isNull();
  }

  private UUID matched() {
    var buy = place(BUYER_ACTOR, "matched-buy", Side.BUY, "100", "1");
    var sell = place(SELLER_ACTOR, "matched-sell", Side.SELL, "100", "1");
    assertThat(checks.check(buy.orderId()).passed()).isTrue();
    assertThat(checks.check(sell.orderId()).passed()).isTrue();
    return buy.orderId();
  }

  private OrderCheck.Item item(OrderCheck report, String name) {
    return report.items().stream()
        .filter(item -> item.name().equals(name))
        .findFirst()
        .orElseThrow();
  }
}
