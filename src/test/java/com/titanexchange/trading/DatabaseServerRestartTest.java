package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

@Tag("server-restart")
class DatabaseServerRestartTest extends TradingDatabaseSupport {
  @Test
  void databaseCrashKeepsCommittedOrderAndRollsBackUncommittedSettlement() throws Exception {
    Path signals = Path.of(System.getenv("TITAN_RESTART_DIRECTORY"));
    var manager = (ConfigurableTransactionManager) transactionManager;
    var original = new ArrayList<>(manager.getTransactionExecutionListeners());
    var release = new CountDownLatch(1);
    TradingEngine first = new TradingEngine(service, dataSource, 10, false);
    TradingEngine recovered = new TradingEngine(service, dataSource, 10, false);
    try {
      first.start();
      var sell =
          first
              .submit(order(SELLER_ACTOR, "resting-sell", Side.SELL, "90", "0.4"))
              .await(Duration.ofSeconds(10));
      long epoch = sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class);
      long sequence =
          sql.queryForObject("SELECT last_command_sequence FROM exchange.engine_state", Long.class);
      int ledgerRows = count("ledger_entries");
      manager.addListener(
          new TransactionExecutionListener() {
            @Override
            public void beforeCommit(TransactionExecution transaction) {
              assertThat(count("trades")).isEqualTo(1);
              balance(BUYER, "TQUOTE", "904", "60");
              try {
                Files.createFile(signals.resolve("before-commit"));
                if (!release.await(60, TimeUnit.SECONDS))
                  throw new IllegalStateException("DB 종료 대기 시간 초과");
              } catch (Exception error) {
                throw new IllegalStateException(error);
              }
            }
          });
      var buy = order(BUYER_ACTOR, "retry-buy", Side.BUY, "100", "1");
      var pending = first.submit(buy);
      waitForFile(signals.resolve("database-stopped"));
      release.countDown();
      assertThatThrownBy(() -> pending.await(Duration.ofSeconds(15)))
          .isInstanceOf(java.util.concurrent.ExecutionException.class);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (first.state() != TradingEngine.State.FAILED && System.nanoTime() < deadline)
        Thread.sleep(10);
      assertThat(first.state()).isEqualTo(TradingEngine.State.FAILED);
      assertThatThrownBy(() -> first.submit(buy).await(Duration.ofSeconds(2)))
          .hasRootCauseMessage("ENGINE_NOT_READY");
      first.stop();
      manager.setTransactionExecutionListeners(original);
      Files.createFile(signals.resolve("engine-failed"));
      waitForFile(signals.resolve("database-ready"));

      // 재시작 후 실제 접속과 데이터 조회가 가능한지 확인합니다.
      waitForDatabase();
      assertThat(count("commands")).isEqualTo(1);
      assertThat(count("orders")).isEqualTo(1);
      assertThat(count("trades")).isZero();
      assertThat(count("outbox")).isEqualTo(1);
      assertThat(count("ledger_entries")).isEqualTo(ledgerRows);
      assertThat(sql.queryForObject("SELECT id::text FROM exchange.commands", String.class))
          .isEqualTo(sell.commandId().toString());
      assertThat(
              sql.queryForObject(
                  "SELECT last_command_sequence FROM exchange.engine_state", Long.class))
          .isEqualTo(sequence);
      balance(BUYER, "TQUOTE", "1000", "0");
      balance(SELLER, "TBASE", "9.6", "0.4");
      assertLedgerAndReservations();

      recovered.start();
      assertThat(sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class))
          .isGreaterThan(epoch);
      var result = recovered.submit(buy).await(Duration.ofSeconds(10));
      assertThat(result.status()).isEqualTo("PARTIALLY_FILLED");
      assertThat(recovered.submit(buy).await(Duration.ofSeconds(10))).isEqualTo(result);
      assertThat(count("commands")).isEqualTo(2);
      assertThat(count("orders")).isEqualTo(2);
      assertThat(count("trades")).isEqualTo(1);
      assertThat(count("outbox")).isEqualTo(2);
      balance(BUYER, "TQUOTE", "904", "60");
      balance(BUYER, "TBASE", "0.4", "0");
      balance(SELLER, "TQUOTE", "36", "0");
      balance(SELLER, "TBASE", "9.6", "0");
      assertLedgerAndReservations();
    } finally {
      release.countDown();
      manager.setTransactionExecutionListeners(original);
      first.stop();
      recovered.stop();
    }
  }

  private void waitForDatabase() throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (true) {
      try {
        assertThat(sql.queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
        return;
      } catch (org.springframework.dao.DataAccessException error) {
        if (System.nanoTime() >= deadline) throw error;
        Thread.sleep(100);
      }
    }
  }

  private void waitForFile(Path file) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (!Files.exists(file) && System.nanoTime() < deadline) Thread.sleep(50);
    assertThat(Files.exists(file)).as("실행 도구의 신호: " + file.getFileName()).isTrue();
  }

  private PlaceOrder order(
      java.util.UUID actor, String key, Side side, String price, String quantity) {
    return new PlaceOrder(
        actor, key, MARKET, side, new BigDecimal(price), new BigDecimal(quantity));
  }
}
