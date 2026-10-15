package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.reconciliation.*;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class BalanceBatchDatabaseTest extends TradingDatabaseSupport {
  @Autowired BalanceBatchService batches;
  @Autowired BalanceBatchMapper mapper;
  @Autowired BalanceCheckService checks;
  @Autowired BalanceCheckMapper checkMapper;

  BalanceBatch latest() {
    return mapper
        .history(
            Instant.parse("2000-01-01T00:00:00Z"),
            Instant.parse("2100-01-01T00:00:00Z"),
            null,
            null)
        .getLast();
  }

  void finish(BalanceBatchService service) {
    for (int i = 0; i < 10; i++) service.tick(3600);
  }

  @Test
  void accountsBeyondInitialUpperBoundWaitForNextCycle() {
    batches.tick(3600);
    var first = latest();
    sql.update(
        "INSERT INTO exchange.balances(account_id,account_kind,asset_code) VALUES"
            + " (?,'FEE','TQUOTE')",
        FEE);
    finish(batches);
    assertThat(latest().checkedCount()).isEqualTo(4);
    batches.tick(0);
    finish(batches);
    assertThat(latest().id()).isNotEqualTo(first.id());
    assertThat(latest().checkedCount()).isEqualTo(5);
  }

  @Test
  void scansOneAtATimeResumesFromDatabaseAndPreservesMismatches() {
    assertThat(batches.tick(3600)).isTrue();
    var first = latest();
    assertThat(first.checkedCount()).isEqualTo(1);
    assertThat(first.status()).isEqualTo("RUNNING");
    var restarted = new BalanceBatchService(mapper, checks, transactionManager);
    finish(restarted);
    var done = latest();
    assertThat(done.id()).isEqualTo(first.id());
    assertThat(done.status()).isEqualTo("COMPLETED");
    assertThat(done.checkedCount()).isEqualTo(4);
    assertThat(done.mismatchCount()).isEqualTo(2);
    assertThat(done.errorCount()).isZero();
    var issues = mapper.issues(done.id(), null, null);
    assertThat(issues).hasSize(2);
    assertThat(issues.getFirst().actualAvailable()).isEqualByComparingTo("1000");
    sql.update("UPDATE exchange.balances SET available=0");
    assertThat(mapper.issues(done.id(), null, null).getFirst().actualAvailable())
        .isEqualByComparingTo("1000");
    assertThat(batches.tick(3600)).isFalse();
    assertThat(batches.tick(0)).isTrue();
    assertThat(latest().id()).isNotEqualTo(first.id());
  }

  @Test
  void failuresAreStoredWithoutInventedAmountsAndDoNotStopOtherTargets() {
    var failingChecks =
        new BalanceCheckService(checkMapper, transactionManager) {
          @Override
          public BalanceCheck check(UUID accountId, String asset) {
            if (accountId.equals(BUYER) && asset.equals("TBASE"))
              throw new org.springframework.dao.QueryTimeoutException("test timeout");
            return super.check(accountId, asset);
          }
        };
    finish(new BalanceBatchService(mapper, failingChecks, transactionManager));
    var batch = latest();
    assertThat(batch.status()).isEqualTo("WITH_ERRORS");
    assertThat(batch.checkedCount()).isEqualTo(4);
    assertThat(batch.errorCount()).isEqualTo(1);
    var error = mapper.issues(batch.id(), null, null).getFirst();
    assertThat(error.outcome()).isEqualTo("ERROR");
    assertThat(error.actualAvailable()).isNull();
    assertThat(error.buckets()).isEmpty();
    assertThat(error.errorCode()).isEqualTo("QueryTimeoutException");
  }

  @Test
  void issueStorageFailureRollsBackCursorAndCanRetry() {
    batches.tick(3600); // BUYER / TBASE는 일치합니다.
    var before = latest();
    var progressBefore =
        sql.queryForObject(
            "SELECT last_progress_at FROM exchange.balance_check_batches WHERE id=?",
            java.sql.Timestamp.class,
            UUID.fromString(before.id()));
    sql.execute(
        "CREATE FUNCTION exchange.reject_batch_issue() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test issue failure'; END $$");
    sql.execute(
        "CREATE TRIGGER reject_batch_issue BEFORE INSERT ON exchange.balance_check_issues FOR EACH"
            + " ROW EXECUTE FUNCTION exchange.reject_batch_issue()");
    try {
      assertThatThrownBy(() -> batches.tick(3600))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
      assertThat(latest().checkedCount()).isEqualTo(before.checkedCount());
      assertThat(
              sql.queryForObject(
                  "SELECT last_progress_at FROM exchange.balance_check_batches WHERE id=?",
                  java.sql.Timestamp.class,
                  UUID.fromString(before.id())))
          .isEqualTo(progressBefore);
      assertThat(latest().afterAsset()).isEqualTo(before.afterAsset());
      assertThat(mapper.issues(before.id(), null, null)).isEmpty();
    } finally {
      sql.execute("DROP TRIGGER reject_batch_issue ON exchange.balance_check_issues");
      sql.execute("DROP FUNCTION exchange.reject_batch_issue()");
    }
    finish(batches);
    assertThat(latest().checkedCount()).isEqualTo(4);
    assertThat(latest().mismatchCount()).isEqualTo(2);
  }

  @Test
  void anotherWorkerCannotAdvanceWhileDatabaseLockIsHeld() throws Exception {
    var acquired = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var holder =
          executor.submit(
              () ->
                  new TransactionTemplate(transactionManager)
                      .execute(
                          status -> {
                            assertThat(mapper.acquire()).isTrue();
                            acquired.countDown();
                            try {
                              if (!release.await(10, TimeUnit.SECONDS))
                                throw new IllegalStateException("lock wait");
                            } catch (InterruptedException error) {
                              throw new IllegalStateException(error);
                            }
                            return true;
                          }));
      try {
        assertThat(acquired.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(batches.tick(3600)).isFalse();
      } finally {
        release.countDown();
      }
      assertThat(holder.get(5, TimeUnit.SECONDS)).isTrue();
    }
    assertThat(batches.tick(3600)).isTrue();
  }

  @Test
  void emptyBalancesCompleteWithoutClaimingAnyCheckedAccounts() {
    sql.execute("DELETE FROM exchange.balances");
    batches.tick(3600);
    assertThat(latest().status()).isEqualTo("COMPLETED");
    assertThat(latest().checkedCount()).isZero();
  }

  @Test
  void batchHistoryPagesEqualTimestampsAndExcludesPeriodBoundaries() {
    var from = Instant.parse("2026-01-15T00:00:00Z");
    var to = from.plusSeconds(1);
    sql.update(
        "INSERT INTO exchange.balance_check_batches"
            + " (id,status,started_at,completed_at,root_uuid)"
            + " SELECT md5('history-' || n)::uuid,'COMPLETED',"
            + " ?::timestamptz + CASE WHEN n=52 THEN interval '-1 microsecond'"
            + " WHEN n=53 THEN interval '1 second' ELSE interval '0 second' END,"
            + " ?::timestamptz,md5('root-' || n)::uuid FROM generate_series(1,53) n",
        java.sql.Timestamp.from(from),
        java.sql.Timestamp.from(to));

    var expected =
        sql.queryForList(
            "SELECT id::text FROM exchange.balance_check_batches"
                + " WHERE started_at >= ? AND started_at < ?"
                + " ORDER BY balance_check_batches.started_at,balance_check_batches.id",
            String.class,
            java.sql.Timestamp.from(from),
            java.sql.Timestamp.from(to));
    var first = mapper.history(from, to, null, null);
    assertThat(first).hasSize(51);
    assertThat(first).extracting(BalanceBatch::id).containsExactlyElementsOf(expected);
    var cursor = first.get(49);
    var next = mapper.history(from, to, cursor.startedAt(), cursor.id());
    assertThat(next).extracting(BalanceBatch::id).containsExactly(expected.get(50));
  }

  @Test
  void issueCursorAndBatchCursorNeverSkipEqualSortValues() {
    finish(batches);
    var batch = latest();
    var first = mapper.issues(batch.id(), null, null).getFirst();
    assertThat(mapper.issues(batch.id(), first.accountId(), first.asset())).hasSize(1);
    sql.update(
        "INSERT INTO exchange.balance_check_issues SELECT batch_id,"
            + " md5(n::text)::uuid,asset_code,outcome,checked_at,entry_count,expected_available,actual_available,expected_reserved,actual_reserved,error_code,uuid"
            + " FROM exchange.balance_check_issues CROSS JOIN generate_series(1,55) AS n WHERE"
            + " account_id=?",
        BUYER);
    var page = mapper.issues(batch.id(), null, null);
    assertThat(page).hasSize(51);
    var cursor = page.get(49);
    var next = mapper.issues(batch.id(), cursor.accountId(), cursor.asset());
    assertThat(next).hasSize(7);
    assertThat(next.getFirst().accountId()).isEqualTo(page.get(50).accountId());
    assertThat(
            mapper.history(
                batch.startedAt(), batch.startedAt().plusSeconds(1), batch.startedAt(), batch.id()))
        .isEmpty();
  }
}
