package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.config.ReferenceAudit;
import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class ReferenceIntegrityDatabaseTest extends TradingDatabaseSupport {
  @Autowired ReferenceAudit audit;
  @Autowired TradingMapper mapper;

  @Test
  void noForeignKeysRemainButPrimaryKeysAndReferenceDefinitionsRemain() {
    assertThat(sql.queryForObject("""
        SELECT count(*) FROM pg_constraint c JOIN pg_namespace n ON n.oid=c.connamespace
        WHERE n.nspname='exchange' AND c.contype='f'
        """, Integer.class)).isZero();
    assertThat(sql.queryForObject("SELECT count(*) FROM exchange.reference_rules", Integer.class))
        .isEqualTo(147);
    assertThat(sql.queryForObject("""
        SELECT count(*) FROM pg_constraint WHERE conrelid='exchange.orders'::regclass AND contype='p'
        """, Integer.class)).isEqualTo(1);
  }

  @Test
  void missingReferenceIsDetectedInBoundedPagesAndNullReferencesAreAllowed() {
    var first = place(BUYER_ACTOR,"reference-1",Side.BUY,"100","1");
    place(BUYER_ACTOR,"reference-2",Side.BUY,"100","1");
    sql.update("UPDATE exchange.orders SET market_id=? WHERE id=?",uuid(999),first.orderId());
    String rule = rule("orders","markets");
    String cursor=null;
    long rows=0, missing=0;
    for (int i=0;i<3;i++) {
      var page=JsonSupport.mapper().readTree(sql.queryForObject(
          "SELECT exchange.check_reference_page(?,?::jsonb,1)::text",String.class,rule,cursor));
      rows+=page.get("rows").asLong(); missing+=page.get("missing").asLong();
      cursor=page.get("cursor").isNull()?null:page.get("cursor").toString();
      if (page.get("rows").asLong()==0) break;
    }
    assertThat(rows).isEqualTo(2);
    assertThat(missing).isEqualTo(1);
    var accounts=JsonSupport.mapper().readTree(sql.queryForObject(
        "SELECT exchange.check_reference_page(?,NULL,100)::text",String.class,rule("accounts","principals")));
    assertThat(accounts.get("missing").asLong()).isZero();
  }

  @Test
  void auditPersistsBrokenStateAndRepairRequiresCompletedScan() {
    var order=place(BUYER_ACTOR,"reference-audit",Side.BUY,"100","1");
    sql.update("UPDATE exchange.orders SET market_id=? WHERE id=?",uuid(999),order.orderId());
    String rule=rule("orders","markets");
    selectNext(rule);
    audit.runOnce();
    assertThat(status(rule)).isEqualTo("BROKEN");
    sql.update("UPDATE exchange.orders SET market_id=? WHERE id=?",MARKET,order.orderId());
    selectNext(rule);
    audit.runOnce();
    assertThat(status(rule)).isEqualTo("OK");
  }

  @Test
  void invalidAuditSqlIsRecordedAsErrorAndNotOk() {
    String rule=rule("orders","markets");
    String original=sql.queryForObject("SELECT page_sql FROM exchange.reference_rules WHERE name=?",String.class,rule);
    try {
      sql.update("UPDATE exchange.reference_rules SET page_sql='SELECT 1/0' WHERE name=?",rule);
      selectNext(rule);
      audit.runOnce();
      assertThat(status(rule)).isEqualTo("ERROR");
    } finally {
      sql.update("UPDATE exchange.reference_rules SET page_sql=? WHERE name=?",original,rule);
    }
  }

  @Test
  void missingAssetIsRejectedBeforeLedgerOrBalanceCreation() {
    assertThat(mapper.ensureBalance(BUYER,"MISSING")).isZero();
    var now=Instant.now();
    var command=new TradingRows.Command(uuid(91),BUYER_ACTOR,"missing","0".repeat(64),1,
        uuid(92),uuid(93),null,now,now);
    var transaction=new TransactionTemplate(transactionManager);
    assertThatThrownBy(() -> transaction.executeWithoutResult(status -> ledger.post(command,1,
        "ORDER_RESERVE",null,null,List.of(
        new LedgerWriter.Entry(BUYER,"MISSING",LedgerWriter.Bucket.AVAILABLE,BigDecimal.ONE),
        new LedgerWriter.Entry(BUYER,"MISSING",LedgerWriter.Bucket.RESERVED,BigDecimal.ONE.negate())))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(sql.queryForObject("SELECT count(*) FROM exchange.ledger_transactions",Integer.class)).isZero();
  }

  @Test
  void wrongCommandTimeCannotCreateLedgerRowsAfterForeignKeysAreRemoved() {
    place(BUYER_ACTOR,"reference-command",Side.BUY,"100","1");
    var id=sql.queryForObject("SELECT id FROM exchange.commands WHERE request_id='reference-command'",java.util.UUID.class);
    var command=new TradingRows.Command(id,BUYER_ACTOR,"reference-command","0".repeat(64),1,
        uuid(92),uuid(93),null,Instant.now(),Instant.parse("2001-01-01T00:00:00Z"));
    int before=sql.queryForObject("SELECT count(*) FROM exchange.ledger_transactions",Integer.class);
    assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status ->
        ledger.post(command,2,"ORDER_RESERVE",null,null,List.of(
            new LedgerWriter.Entry(BUYER,"TQUOTE",LedgerWriter.Bucket.AVAILABLE,BigDecimal.ONE.negate()),
            new LedgerWriter.Entry(BUYER,"TQUOTE",LedgerWriter.Bucket.RESERVED,BigDecimal.ONE)))))
        .isInstanceOf(IllegalStateException.class);
    assertThat(sql.queryForObject("SELECT count(*) FROM exchange.ledger_transactions",Integer.class)).isEqualTo(before);
  }

  private String rule(String child,String parent) {
    return sql.queryForObject("SELECT name FROM exchange.reference_rules WHERE child_table=? AND parent_table=?",
        String.class,child,parent);
  }
  private void selectNext(String rule) {
    sql.update("UPDATE exchange.reference_audit_state SET last_checked_at=clock_timestamp()");
    sql.update("UPDATE exchange.reference_audit_state SET last_checked_at=NULL WHERE rule_name=?",rule);
  }
  private String status(String rule) {
    return sql.queryForObject("SELECT status FROM exchange.reference_audit_state WHERE rule_name=?",String.class,rule);
  }
}
