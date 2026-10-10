package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.api.*;
import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class BalanceDatabaseTest extends TradingDatabaseSupport {
  @Autowired BalanceQueryService balances;

  @Test
  void cursorPagesIncludeZeroBalancesAndExcludeOtherCustomers() {
    var first = balances.findPage(BUYER_ACTOR, null, 1);
    assertThat(first.items()).extracting(BalanceSummary::asset).containsExactly("TBASE");
    assertThat(new BigDecimal(first.items().getFirst().total())).isZero();
    assertThat(first.hasNext()).isTrue();
    var next = balances.findPage(BUYER_ACTOR, first.nextCursor(), 1);
    assertThat(next.items()).extracting(BalanceSummary::asset).containsExactly("TQUOTE");
    assertThat(new BigDecimal(next.items().getFirst().total())).isEqualByComparingTo("1000");
    assertThat(next.hasNext()).isFalse();
    assertThat(next.nextCursor()).isNull();
    assertThat(balances.findPage(BUYER_ACTOR, "ZZZZ", 50).items()).isEmpty();
    assertThat(balances.findPage(uuid(999), null, 50).items()).isEmpty();
    sql.update("UPDATE exchange.principals SET enabled=false WHERE id=?", BUYER_ACTOR);
    assertThat(balances.findPage(BUYER_ACTOR, null, 50).items()).isEmpty();
  }

  @Test
  void reservationFillAndCancellationAreVisibleAsCommittedBalances() throws Exception {
    var order = place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    check("900", "100", "1000");
    place(SELLER_ACTOR, "sell", Side.SELL, "90", "0.4");
    // 매수 주문이 먼저 있었으므로 체결 가격은 100입니다.
    check("900", "60", "960");
    var engine = new TradingEngine(service, dataSource, 10, false);
    try {
      engine.start();
      engine
          .submit(new CancelOrder(BUYER_ACTOR, "cancel", order.orderId()))
          .await(Duration.ofSeconds(5));
      check("960", "0", "960");
    } finally {
      engine.stop();
    }
    sql.update("UPDATE exchange.accounts SET status='TRADING_BLOCKED' WHERE id=?", BUYER);
    sql.execute("UPDATE exchange.assets SET enabled=false WHERE code='TQUOTE'");
    check("960", "0", "960");
    assertLedgerAndReservations();
  }

  @Test
  void invalidCursorAndSizeAreRejected() {
    assertThatThrownBy(() -> balances.findPage(BUYER_ACTOR, "bad cursor", 50))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> balances.findPage(BUYER_ACTOR, null, 201))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> balances.findPage(BUYER_ACTOR, null, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  void check(String available, String reserved, String total) {
    var row = balances.findPage(BUYER_ACTOR, "TBASE", 50).items().getFirst();
    assertThat(new BigDecimal(row.available())).isEqualByComparingTo(available);
    assertThat(new BigDecimal(row.reserved())).isEqualByComparingTo(reserved);
    assertThat(new BigDecimal(row.total())).isEqualByComparingTo(total);
  }
}
