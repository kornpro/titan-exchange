package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import com.titanexchange.reconciliation.OrderCheckService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** 입출금 API를 대신하는 테스트 fixture입니다. 실제 입출금 서비스는 후속 단계입니다. */
class TransferFoundationDatabaseTest extends TradingDatabaseSupport {
  @Autowired TradingMapper mapper;
  @Autowired OrderCheckService checks;
  static final UUID CLEARING = uuid(80);

  @BeforeEach
  void transferRules() {
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code) VALUES ('SIM') ON CONFLICT DO NOTHING");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    sql.update(
        "INSERT INTO exchange.accounts(id,kind,status) VALUES (?,'EXTERNAL_CLEARING','ACTIVE')",
        CLEARING);
  }

  TradingRows.Command command(String type) {
    UUID id = UUID.randomUUID();
    Instant now =
        sql.queryForObject("SELECT transaction_timestamp()", java.sql.Timestamp.class).toInstant();
    long sequence =
        sql.queryForObject(
            "SELECT COALESCE(max(command_sequence),0)+1 FROM exchange.commands", Long.class);
    sql.update(
        "INSERT INTO"
            + " exchange.commands(id,actor_id,request_id,command_type,payload_hash,command_sequence,status,result_code,result_http_status,root_uuid,execution_uuid,received_at,recorded_at)"
            + " VALUES (?,?,?,? ,?,?,'SUCCEEDED','TEST',200,?,?,?,?)",
        id,
        BUYER_ACTOR,
        id.toString(),
        type,
        "0".repeat(64),
        sequence,
        id,
        id,
        java.sql.Timestamp.from(now),
        java.sql.Timestamp.from(now));
    sql.update("UPDATE exchange.engine_state SET last_command_sequence=? WHERE id=1", sequence);
    return new TradingRows.Command(
        id, BUYER_ACTOR, id.toString(), "0".repeat(64), sequence, id, id, null, now, now, type);
  }

  LedgerWriter.Entry entry(UUID account, LedgerWriter.Bucket bucket, String amount) {
    return new LedgerWriter.Entry(account, "TQUOTE", bucket, new BigDecimal(amount));
  }

  UUID reserveWithdrawal() {
    return new TransactionTemplate(transactionManager)
        .execute(
            status -> {
              var command = command("REQUEST_WITHDRAWAL");
              UUID id = UUID.randomUUID();
              ledger.post(
                  command,
                  1,
                  "WITHDRAWAL_RESERVE",
                  null,
                  null,
                  List.of(
                      entry(BUYER, LedgerWriter.Bucket.AVAILABLE, "-11"),
                      entry(BUYER, LedgerWriter.Bucket.RESERVED, "11")));
              sql.update(
                  "INSERT INTO"
                      + " exchange.withdrawals(id,account_id,asset_code,network_code,rule_version,address,amount,fee,reserved_amount,status,request_command_id,last_command_id,transfer_key,root_uuid,parent_uuid)"
                      + " VALUES"
                      + " (?,?,'TQUOTE','SIM',1,'sim-destination',10,1,11,'REQUESTED',?,?,?,?,?)",
                  id,
                  BUYER,
                  command.id(),
                  command.id(),
                  UUID.randomUUID(),
                  command.rootUuid(),
                  command.executionUuid());
              return id;
            });
  }

  @Test
  void withdrawalReservationSurvivesRecoveryWithAndWithoutOpenOrders() throws Exception {
    reserveWithdrawal();
    balance(BUYER, "TQUOTE", "989", "11");
    recover();
    var buy = place(BUYER_ACTOR, "with-withdrawal", Side.BUY, "100", "1");
    balance(BUYER, "TQUOTE", "889", "111");
    assertThat(checks.check(buy.orderId()).passed()).isTrue();
    assertLedgerAndReservations();
    recover();
    sql.update(
        "UPDATE exchange.balances SET reserved=reserved+1 WHERE account_id=? AND"
            + " asset_code='TQUOTE'",
        BUYER);
    assertThat(mapper.hasReservationMismatch()).isTrue();
    assertThat(checks.check(buy.orderId()).passed()).isFalse();
  }

  void recover() throws Exception {
    assertThat(mapper.hasReservationMismatch()).isFalse();
    var engine = new TradingEngine(service, dataSource, 10, false);
    try {
      engine.start();
      assertThat(engine.state()).isEqualTo(TradingEngine.State.RUNNING);
    } finally {
      engine.stop();
    }
  }

  @Test
  void clearingCanRecordDepositButCustomerCannotBecomeNegative() {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              ledger.post(
                  command("CREDIT_DEPOSIT"),
                  1,
                  "DEPOSIT_CREDIT",
                  null,
                  null,
                  List.of(
                      entry(CLEARING, LedgerWriter.Bucket.AVAILABLE, "-20"),
                      entry(BUYER, LedgerWriter.Bucket.AVAILABLE, "20")));
            });
    balance(CLEARING, "TQUOTE", "-20", "0");
    balance(BUYER, "TQUOTE", "1020", "0");
    assertThatThrownBy(
            () ->
                new TransactionTemplate(transactionManager)
                    .executeWithoutResult(
                        status -> {
                          ledger.post(
                              command("REQUEST_WITHDRAWAL"),
                              1,
                              "WITHDRAWAL_RESERVE",
                              null,
                              null,
                              List.of(
                                  entry(BUYER, LedgerWriter.Bucket.AVAILABLE, "-1021"),
                                  entry(BUYER, LedgerWriter.Bucket.RESERVED, "1021")));
                        }))
        .isInstanceOf(IllegalStateException.class);
    balance(BUYER, "TQUOTE", "1020", "0");
    assertThat(count("commands")).isEqualTo(1);
    assertThat(count("ledger_transactions")).isEqualTo(1);
    assertThatThrownBy(
            () ->
                sql.update(
                    "UPDATE exchange.balances SET available=-1 WHERE account_id=? AND"
                        + " asset_code='TQUOTE'",
                    BUYER))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    assertThatThrownBy(
            () ->
                sql.update(
                    "UPDATE exchange.balances SET reserved=1 WHERE account_id=? AND"
                        + " asset_code='TQUOTE'",
                    CLEARING))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  }

  @Test
  void confirmationMovesReservedMoneyAndFeeAtomically() {
    UUID id = reserveWithdrawal();
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              var command = command("RECORD_WITHDRAWAL_RESULT");
              ledger.post(
                  command,
                  1,
                  "WITHDRAWAL_SETTLE",
                  null,
                  null,
                  List.of(
                      entry(BUYER, LedgerWriter.Bucket.RESERVED, "-11"),
                      entry(CLEARING, LedgerWriter.Bucket.AVAILABLE, "10"),
                      entry(FEE, LedgerWriter.Bucket.AVAILABLE, "1")));
              sql.update(
                  "UPDATE exchange.withdrawals SET"
                      + " status='CONFIRMED',reserved_amount=0,provider_transaction_id='sim-tx',completed_at=CURRENT_TIMESTAMP,last_command_id=?"
                      + " WHERE id=?",
                  command.id(),
                  id);
            });
    balance(BUYER, "TQUOTE", "989", "0");
    balance(CLEARING, "TQUOTE", "10", "0");
    balance(FEE, "TQUOTE", "1", "0");
    assertLedgerAndReservations();
  }

  @Test
  void invalidTerminalStateRollsBackLedgerAndBalanceTogether() {
    UUID id = reserveWithdrawal();
    assertThatThrownBy(
            () ->
                new TransactionTemplate(transactionManager)
                    .executeWithoutResult(
                        status -> {
                          ledger.post(
                              command("CANCEL_WITHDRAWAL"),
                              1,
                              "WITHDRAWAL_RELEASE",
                              null,
                              null,
                              List.of(
                                  entry(BUYER, LedgerWriter.Bucket.RESERVED, "-11"),
                                  entry(BUYER, LedgerWriter.Bucket.AVAILABLE, "11")));
                          // 예약량과 종결 시각을 함께 변경하지 않으면 DB가 거절합니다.
                          sql.update(
                              "UPDATE exchange.withdrawals SET status='CANCELED' WHERE id=?", id);
                        }))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    balance(BUYER, "TQUOTE", "989", "11");
    assertThat(count("commands")).isEqualTo(1);
    assertThat(count("ledger_transactions")).isEqualTo(1);
    assertLedgerAndReservations();
  }

  @Test
  void depositEventPositionIsUniqueAndCreditRequiresAnOwner() {
    String insert =
        "INSERT INTO"
            + " exchange.deposits(id,network_code,asset_code,transaction_hash,event_index,address,amount,status,reason_code,root_uuid,parent_uuid)"
            + " VALUES"
            + " (gen_random_uuid(),'SIM','TQUOTE','tx',?,'unknown',20,'HELD','ADDRESS_UNKNOWN',gen_random_uuid(),gen_random_uuid())";
    sql.update(insert, 0);
    assertThatThrownBy(() -> sql.update(insert, 0))
        .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    sql.update(insert, 1);
    var command = command("CREDIT_DEPOSIT");
    assertThatThrownBy(
            () ->
                sql.update(
                    "UPDATE exchange.deposits SET status='CREDITED',credit_command_id=? WHERE"
                        + " event_index=0",
                    command.id()))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    assertThat(count("deposits")).isEqualTo(2);
  }
}
