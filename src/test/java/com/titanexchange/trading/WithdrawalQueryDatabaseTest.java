package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.api.WithdrawalQueryService;
import java.math.BigDecimal;
import java.time.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WithdrawalQueryDatabaseTest extends TradingDatabaseSupport {
  @Autowired WithdrawalQueryService queries;

  @Test
  void sameTimestampCursorPreservesOrderAndOwnerAndSearchConditions() throws Exception {
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    var engine = new TradingEngine(service, dataSource, 100, false);
    engine.start();
    try {
      for (int i = 0; i < 53; i++)
        engine
            .submit(
                new RequestWithdrawal(
                    BUYER_ACTOR, "withdraw-" + i, "TQUOTE", "sim-recipient", "", BigDecimal.ONE))
            .await(Duration.ofSeconds(5));
    } finally {
      engine.stop();
    }
    Instant from = Instant.parse("2026-10-01T00:00:00Z"), to = from.plus(Duration.ofDays(1));
    sql.update("UPDATE exchange.withdrawals SET created_at=?", java.sql.Timestamp.from(from));
    var first = queries.page(BUYER_ACTOR, false, from, to, "REQUESTED", null);
    var second = queries.page(BUYER_ACTOR, false, from, to, "REQUESTED", first.nextCursor());
    assertThat(first.items()).hasSize(50);
    assertThat(first.hasNext()).isTrue();
    assertThat(second.items()).hasSize(3);
    assertThat(second.hasNext()).isFalse();
    var ids = new java.util.ArrayList<String>();
    first.items().forEach(w -> ids.add(w.id()));
    second.items().forEach(w -> ids.add(w.id()));
    assertThat(ids)
        .containsExactlyElementsOf(
            sql.queryForList(
                "SELECT id::text FROM exchange.withdrawals ORDER BY created_at"
                    + " DESC,exchange.withdrawals.id DESC",
                String.class));
    assertThat(queries.page(SELLER_ACTOR, false, from, to, null, null).items()).isEmpty();
    assertThatThrownBy(
            () -> queries.page(SELLER_ACTOR, false, from, to, "REQUESTED", first.nextCursor()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> queries.page(BUYER_ACTOR, false, from, to, "APPROVED", first.nextCursor()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(queries.page(BUYER_ACTOR, true, from, to, null, null).items()).hasSize(50);
    sql.update(
        "UPDATE exchange.withdrawals SET created_at=? WHERE id=CAST(? AS uuid)",
        java.sql.Timestamp.from(to),
        ids.getFirst());
    assertThat(queries.page(BUYER_ACTOR, false, from, to, null, null).items())
        .noneMatch(w -> w.id().equals(ids.getFirst()));
  }
}
