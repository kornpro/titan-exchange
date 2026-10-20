package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.reconciliation.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;

class TransferBatchDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN = uuid(92), ADMIN_ACTOR = uuid(91);
  static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z"), TO = FROM.plusSeconds(86400);
  @Autowired TransferBatchService batches;
  @Autowired TransferBatchMapper mapper;
  @Autowired TransferCheckService checks;
  @Autowired TransferCheckMapper checkMapper;
  @Autowired OrderCheckMapper reservations;
  @Autowired BalanceRunMapper permissions;

  @BeforeEach
  void setup() {
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject) VALUES"
            + " (?,'ADMIN','test','batch-admin')",
        ADMIN_ACTOR);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES (?,?,'operator')",
        ADMIN,
        ADMIN_ACTOR);
    sql.update(
        "INSERT INTO exchange.admin_role_members SELECT ?,id FROM exchange.admin_roles WHERE"
            + " code='OPERATOR'",
        ADMIN);
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT DO"
            + " NOTHING");
  }

  @AfterEach
  void cleanup() {
    sql.execute(
        "DROP TRIGGER IF EXISTS test_fail_transfer_batch ON exchange.transfer_check_batches");
    sql.execute("DROP FUNCTION IF EXISTS exchange.test_fail_transfer_batch()");
  }

  void deposit(int n, Instant time) {
    sql.update(
        "INSERT INTO"
            + " exchange.deposits(id,network_code,asset_code,transaction_hash,event_index,address,memo,amount,confirmations,status,reason_code,root_uuid,parent_uuid,created_at)"
            + " VALUES(?,'SIM','TQUOTE',?,0,'unknown','',20,3,'HELD','UNKNOWN_ADDRESS',?,?,?)",
        uuid(n),
        "tx-" + n,
        uuid(800),
        uuid(800),
        java.sql.Timestamp.from(time));
  }

  TransferBatch start() {
    return batches.start(ADMIN, UUID.randomUUID(), "DEPOSIT", FROM, TO);
  }

  TransferBatch reload(TransferBatch batch) {
    return mapper.find(UUID.fromString(batch.id()));
  }

  void finish(TransferBatchService service, int maximum) {
    for (int i = 0; i < maximum; i++) if (!service.tick()) return;
    throw new AssertionError("점검이 제한된 호출 안에 끝나지 않았습니다.");
  }

  @Test
  void duplicateRequestIsStableAndDifferentPayloadConflicts() {
    UUID request = UUID.randomUUID();
    var trace = com.titanexchange.logging.TraceContext.root();
    TransferBatch first;
    try (var ignored = com.titanexchange.logging.MdcScope.open(trace)) {
      first = batches.start(ADMIN, request, "DEPOSIT", FROM, TO);
    }
    assertThat(first.rootUuid()).isEqualTo(trace.rootUuid());
    assertThat(batches.start(ADMIN, request, "DEPOSIT", FROM, TO).id()).isEqualTo(first.id());
    assertThatThrownBy(() -> batches.start(ADMIN, request, "WITHDRAWAL", FROM, TO))
        .isInstanceOf(TransferBatchService.Conflict.class);
    assertThatThrownBy(() -> batches.start(ADMIN, request, "DEPOSIT", FROM.minusSeconds(1), TO))
        .isInstanceOf(TransferBatchService.Conflict.class);
    assertThatThrownBy(() -> batches.start(ADMIN, UUID.randomUUID(), "OTHER", FROM, TO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                batches.start(
                    ADMIN, UUID.randomUUID(), "DEPOSIT", FROM, FROM.plusSeconds(32 * 86400)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                batches.start(
                    ADMIN,
                    UUID.randomUUID(),
                    "DEPOSIT",
                    Instant.now(),
                    Instant.now().plusSeconds(60)))
        .isInstanceOf(IllegalArgumentException.class);
    sql.update("DELETE FROM exchange.admin_role_members WHERE admin_id=?", ADMIN);
    assertThatThrownBy(() -> batches.start(ADMIN, request, "DEPOSIT", FROM, TO))
        .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    assertThat(count("transfer_check_batches")).isEqualTo(1);
  }

  @Test
  void resumesAndPagesSameTimestampTargetsWithoutLosingSavedReports() {
    for (int i = 1000; i < 1053; i++) deposit(i, FROM);
    deposit(2000, FROM.minusSeconds(1));
    deposit(2001, TO);
    var batch = start();
    assertThat(batches.tick()).isTrue();
    assertThat(reload(batch).checkedCount()).isEqualTo(1);
    assertThat(reload(batch).lastProgressAt()).isNotNull();
    var restarted = new TransferBatchService(mapper, checks, permissions, transactionManager);
    finish(restarted, 60);
    var done = reload(batch);
    assertThat(done.status()).isEqualTo("COMPLETED");
    assertThat(done.checkedCount()).isEqualTo(53);
    var rows = mapper.results(UUID.fromString(batch.id()), null, null, false);
    assertThat(rows).hasSize(51);
    var cursor = rows.get(49);
    var rest =
        mapper.results(
            UUID.fromString(batch.id()),
            cursor.targetCreatedAt(),
            UUID.fromString(cursor.transferId()),
            false);
    assertThat(rest).hasSize(3);
    assertThat(rest)
        .extracting(TransferBatchResult::transferId)
        .doesNotContain(rows.getFirst().transferId());
    assertThat(rows.getFirst().result().status()).isEqualTo("HELD");
    assertThat(rows.getFirst().result().passed()).isTrue();
    assertThat(rows).extracting(TransferBatchResult::uuid).doesNotHaveDuplicates();
    sql.update("UPDATE exchange.deposits SET reason_code='CHANGED' WHERE id=?", uuid(1000));
    assertThat(mapper.results(UUID.fromString(batch.id()), null, null, false).getFirst().report())
        .isEqualTo(rows.getFirst().report());
    assertThat(mapper.results(UUID.fromString(batch.id()), null, null, true)).isEmpty();
    balance(BUYER, "TQUOTE", "1000", "0");
  }

  @Test
  void errorsAndMismatchesAreSavedAndOtherTargetsContinue() {
    deposit(1000, FROM);
    deposit(1001, FROM);
    deposit(1002, FROM);
    var altered =
        new TransferCheckService(
            checkMapper, reservations, transactionManager, "", FEE.toString()) {
          @Override
          public TransferCheck check(String kind, UUID id) {
            if (id.equals(uuid(1000)))
              throw new org.springframework.dao.QueryTimeoutException("test timeout");
            var result = super.check(kind, id);
            if (id.equals(uuid(1001)))
              return new TransferCheck(
                  result.id(),
                  kind,
                  result.status(),
                  result.rootUuid(),
                  result.checkedAt(),
                  List.of(new OrderCheck.Item("테스트 불일치", "0", "1", false)));
            return result;
          }
        };
    var batch = start();
    finish(new TransferBatchService(mapper, altered, permissions, transactionManager), 10);
    var done = reload(batch);
    assertThat(done.status()).isEqualTo("WITH_ERRORS");
    assertThat(done.checkedCount()).isEqualTo(3);
    assertThat(done.errorCount()).isEqualTo(1);
    assertThat(done.mismatchCount()).isEqualTo(1);
    var issues = mapper.results(UUID.fromString(batch.id()), null, null, true);
    assertThat(issues).hasSize(2);
    assertThat(issues.getFirst().report()).isNull();
    assertThat(issues.getFirst().errorCode()).isEqualTo("QueryTimeoutException");
    assertThat(issues.get(1).result().items().getFirst().actual()).isEqualTo("1");
  }

  @Test
  void resultAndCursorRollBackTogetherWhenStorageFails() {
    deposit(1000, FROM);
    var batch = start();
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_transfer_batch() RETURNS trigger LANGUAGE plpgsql AS $$"
            + " BEGIN RAISE EXCEPTION 'intentional batch storage failure'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_transfer_batch BEFORE UPDATE ON exchange.transfer_check_batches"
            + " FOR EACH ROW EXECUTE FUNCTION exchange.test_fail_transfer_batch()");
    assertThatThrownBy(() -> batches.tick())
        .hasStackTraceContaining("intentional batch storage failure");
    assertThat(count("transfer_check_results")).isZero();
    assertThat(reload(batch).checkedCount()).isZero();
    assertThat(reload(batch).afterId()).isNull();
    assertThat(reload(batch).lastProgressAt()).isNull();
    sql.execute("DROP TRIGGER test_fail_transfer_batch ON exchange.transfer_check_batches");
    finish(batches, 5);
    assertThat(reload(batch).checkedCount()).isEqualTo(1);
    assertThat(reload(batch).lastProgressAt()).isNotNull();
    assertThat(count("transfer_check_results")).isEqualTo(1);
  }

  @Test
  void concurrentRequestsAndWorkersDoNotDuplicateResults() throws Exception {
    deposit(1000, FROM);
    deposit(1001, FROM);
    UUID request = UUID.randomUUID();
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a = pool.submit(() -> batches.start(ADMIN, request, "DEPOSIT", FROM, TO));
      var b = pool.submit(() -> batches.start(ADMIN, request, "DEPOSIT", FROM, TO));
      var batch = a.get(10, TimeUnit.SECONDS);
      assertThat(b.get(10, TimeUnit.SECONDS).id()).isEqualTo(batch.id());
      var first = pool.submit(() -> batches.tick());
      var second = pool.submit(() -> batches.tick());
      first.get(10, TimeUnit.SECONDS);
      second.get(10, TimeUnit.SECONDS);
      finish(batches, 5);
      assertThat(reload(batch).checkedCount()).isEqualTo(2);
      assertThat(count("transfer_check_batches")).isEqualTo(1);
      assertThat(count("transfer_check_results")).isEqualTo(2);
    }
  }

  @Test
  void emptyBatchAndHistoryPaginationAreExplicit() {
    for (int i = 0; i < 53; i++) start();
    sql.update(
        "UPDATE exchange.transfer_check_batches SET created_at=?", java.sql.Timestamp.from(FROM));
    var first = mapper.history(new TransferBatchSearch(FROM, TO, null, null));
    assertThat(first).hasSize(51);
    var cursor = first.get(49);
    assertThat(
            mapper.history(
                new TransferBatchSearch(
                    FROM, TO, cursor.createdAt(), UUID.fromString(cursor.id()))))
        .hasSize(3);
    finish(batches, 60);
    var done = reload(first.getFirst());
    assertThat(done.checkedCount()).isZero();
    assertThat(done.statusText()).isEqualTo("종료 · 대상 없음");
  }

  @Test
  void withdrawalBatchUsesExistingReservationChecks() throws Exception {
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
    var engine = new TradingEngine(service, dataSource, 10, false);
    engine.start();
    try {
      var outcome =
          engine
              .submit(
                  new RequestWithdrawal(
                      BUYER_ACTOR,
                      "batch-withdrawal",
                      "TQUOTE",
                      "sim-recipient",
                      "",
                      new BigDecimal("10")))
              .await(Duration.ofSeconds(5));
      assertThat(outcome.status()).isEqualTo("REQUESTED");
      sql.update(
          "UPDATE exchange.withdrawals SET created_at=? WHERE id=?",
          java.sql.Timestamp.from(FROM),
          outcome.withdrawalId());
      var batch = batches.start(ADMIN, UUID.randomUUID(), "WITHDRAWAL", FROM, TO);
      finish(batches, 5);
      assertThat(reload(batch).checkedCount()).isEqualTo(1);
      assertThat(reload(batch).lastProgressAt()).isNotNull();
      assertThat(
              mapper
                  .results(UUID.fromString(batch.id()), null, null, false)
                  .getFirst()
                  .result()
                  .passed())
          .isTrue();
      balance(BUYER, "TQUOTE", "989", "11");
    } finally {
      engine.stop();
    }
  }
}
