package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 실제 PostgreSQL의 유일 제약 대기와 롤백을 여러 연결로 검증합니다. */
@Tag("database")
class AlertInboxDatabaseTest {
  private DriverManagerDataSource dataSource;
  private JdbcTemplate sql;
  private String schema;
  private DatabaseAlertInbox receiver;

  @BeforeEach
  void prepare() {
    String url = System.getenv("TEST_DB_URL");
    if (url == null || !java.net.URI.create(url.substring(5)).getPath().equals("/titan_test")) {
      throw new IllegalStateException("전용 titan_test DB가 필요합니다.");
    }
    dataSource =
        new DriverManagerDataSource(
            url,
            System.getenv("TEST_DB_USER"),
            System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
    sql = new JdbcTemplate(dataSource);
    schema = "receiver_test_" + UUID.randomUUID().toString().replace("-", "");
    sql.execute("CREATE SCHEMA " + schema);
    sql.execute(
        "CREATE TABLE " + schema + ".inbox(request_id uuid PRIMARY KEY, body text NOT NULL)");
    sql.execute(
        "CREATE TABLE "
            + schema
            + ".effects(id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,"
            + " request_id uuid NOT NULL REFERENCES "
            + schema
            + ".inbox(request_id), body text NOT NULL)");
    receiver = new DatabaseAlertInbox(dataSource, schema);
  }

  @AfterEach
  void clean() {
    if (schema != null) sql.execute("DROP SCHEMA " + schema + " CASCADE");
  }

  @Test
  void sameBodyAcrossFourConnectionsCreatesOneEffectAndSurvivesNewReceiver() throws Exception {
    UUID key = UUID.randomUUID();
    var results = concurrently(key, List.of("A", "A", "A", "A"));
    assertThat(results)
        .containsExactlyInAnyOrder(
            DatabaseAlertInbox.Result.CREATED,
            DatabaseAlertInbox.Result.DUPLICATE,
            DatabaseAlertInbox.Result.DUPLICATE,
            DatabaseAlertInbox.Result.DUPLICATE);
    assertThat(new DatabaseAlertInbox(dataSource, schema).receive(key, "A"))
        .isEqualTo(DatabaseAlertInbox.Result.DUPLICATE);
    assertStored(key, "A");
  }

  @Test
  void competingBodiesKeepOnlyTheWinningBody() throws Exception {
    UUID key = UUID.randomUUID();
    var bodies = List.of("A", "B", "A", "B");
    var results = concurrently(key, bodies);
    String winner = sql.queryForObject("SELECT body FROM " + schema + ".inbox", String.class);
    assertThat(results)
        .containsExactlyInAnyOrder(
            DatabaseAlertInbox.Result.CREATED,
            DatabaseAlertInbox.Result.DUPLICATE,
            DatabaseAlertInbox.Result.CONFLICT,
            DatabaseAlertInbox.Result.CONFLICT);
    for (int i = 0; i < bodies.size(); i++) {
      if (!bodies.get(i).equals(winner))
        assertThat(results.get(i)).isEqualTo(DatabaseAlertInbox.Result.CONFLICT);
    }
    assertStored(key, winner);
  }

  @Test
  void failureAfterInboxInsertRollsBackBothTablesAndAllowsRetry() {
    verifyRollback(true);
  }

  @Test
  void failureAfterBusinessWriteRollsBackBothTablesAndAllowsRetry() {
    verifyRollback(false);
  }

  private void verifyRollback(boolean failAfterClaim) {
    UUID key = UUID.randomUUID();
    Runnable fail =
        () -> {
          throw new IllegalStateException("injected failure");
        };
    Runnable proceed = () -> {};
    assertThatThrownBy(
            () ->
                receiver.receive(
                    key, "A", failAfterClaim ? fail : proceed, failAfterClaim ? proceed : fail))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("injected failure");
    assertThat(count("inbox")).isZero();
    assertThat(count("effects")).isZero();
    assertThat(receiver.receive(key, "A")).isEqualTo(DatabaseAlertInbox.Result.CREATED);
    assertStored(key, "A");
  }

  @Test
  void waitingConnectionTakesOverAfterFirstTransactionRollsBack() throws Exception {
    UUID key = UUID.randomUUID();
    var claimed = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var waiterPid = new CompletableFuture<Integer>();
    try (var workers = Executors.newFixedThreadPool(2)) {
      var first =
          workers.submit(
              () ->
                  receiver.receive(
                      key,
                      "A",
                      () -> {
                        claimed.countDown();
                        await(release);
                        throw new IllegalStateException("first transaction rolled back");
                      },
                      () -> {}));
      try {
        assertThat(claimed.await(10, TimeUnit.SECONDS)).isTrue();
        var second =
            workers.submit(
                () ->
                    new TransactionTemplate(new JdbcTransactionManager(dataSource))
                        .execute(
                            status -> {
                              waiterPid.complete(
                                  sql.queryForObject("SELECT pg_backend_pid()", Integer.class));
                              return new DatabaseAlertInbox(dataSource, schema).receive(key, "B");
                            }));
        int pid = waiterPid.get(10, TimeUnit.SECONDS);
        waitForDatabaseLock(pid);
        // 첫 트랜잭션의 커밋 전 변경은 다른 연결에서 보이지 않습니다.
        assertThat(count("inbox")).isZero();
        assertThat(count("effects")).isZero();
        release.countDown();
        assertThatThrownBy(() -> first.get(10, TimeUnit.SECONDS))
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(IllegalStateException.class);
        assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(DatabaseAlertInbox.Result.CREATED);
        assertStored(key, "B");
      } finally {
        release.countDown();
      }
    }
  }

  private List<DatabaseAlertInbox.Result> concurrently(UUID key, List<String> bodies)
      throws Exception {
    var ready = new CyclicBarrier(4);
    var pids = ConcurrentHashMap.<Integer>newKeySet();
    try (var workers = Executors.newFixedThreadPool(4)) {
      var pending = new ArrayList<Future<DatabaseAlertInbox.Result>>();
      for (String body : bodies) {
        pending.add(
            workers.submit(
                () ->
                    new TransactionTemplate(new JdbcTransactionManager(dataSource))
                        .execute(
                            status -> {
                              pids.add(
                                  sql.queryForObject("SELECT pg_backend_pid()", Integer.class));
                              try {
                                ready.await(10, TimeUnit.SECONDS);
                              } catch (Exception e) {
                                throw new IllegalStateException("connections did not arrive", e);
                              }
                              return new DatabaseAlertInbox(dataSource, schema).receive(key, body);
                            })));
      }
      var results = new ArrayList<DatabaseAlertInbox.Result>();
      for (var future : pending) results.add(future.get(20, TimeUnit.SECONDS));
      assertThat(pids).hasSize(4);
      return results;
    }
  }

  private void waitForDatabaseLock(int pid) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      Boolean blocked =
          sql.queryForObject("SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean.class, pid);
      if (Boolean.TRUE.equals(blocked)) return;
      Thread.sleep(20);
    }
    throw new IllegalStateException("second connection did not wait for the database lock");
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("release timed out");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted", e);
    }
  }

  private int count(String table) {
    return sql.queryForObject("SELECT count(*) FROM " + schema + "." + table, Integer.class);
  }

  private void assertStored(UUID key, String body) {
    assertThat(count("inbox")).isEqualTo(1);
    assertThat(count("effects")).isEqualTo(1);
    assertThat(
            sql.queryForObject(
                "SELECT body FROM " + schema + ".inbox WHERE request_id=?", String.class, key))
        .isEqualTo(body);
    assertThat(
            sql.queryForObject(
                "SELECT body FROM " + schema + ".effects WHERE request_id=?", String.class, key))
        .isEqualTo(body);
  }
}
