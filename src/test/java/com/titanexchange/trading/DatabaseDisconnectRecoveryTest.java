package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

class DatabaseDisconnectRecoveryTest extends TradingDatabaseSupport {
  @Test
  void lostConnectionBeforeSettlementCommitRollsBackAndRecoversWithoutDoubleTrade()
      throws Exception {
    var manager = (ConfigurableTransactionManager) transactionManager;
    var previousListeners = new ArrayList<>(manager.getTransactionExecutionListeners());
    var atCommit = new CountDownLatch(1);
    var continueCommit = new CountDownLatch(1);
    var backendPid = new AtomicInteger();
    var armed = new AtomicBoolean(true);
    var engines = new ArrayList<TradingEngine>();
    try {
      TradingEngine first = start(engines);
      var sell =
          first
              .submit(order(SELLER_ACTOR, "resting-sell", Side.SELL, "90", "0.4"))
              .await(Duration.ofSeconds(10));
      assertThat(sell.status()).isEqualTo("OPEN");
      long sequence =
          sql.queryForObject("SELECT last_command_sequence FROM exchange.engine_state", Long.class);
      int ledgerRows = count("ledger_entries");

      // 체결·정산 SQL이 모두 실행된 뒤 COMMIT을 보내기 직전에만 멈춥니다.
      manager.addListener(
          new TransactionExecutionListener() {
            @Override
            public void beforeCommit(TransactionExecution transaction) {
              if (!armed.compareAndSet(true, false)) return;
              // 이 콜백은 거래 스레드에서 실행되므로 실제 주문 트랜잭션의 연결을 사용합니다.
              assertThat(count("trades")).isEqualTo(1);
              balance(BUYER, "TQUOTE", "904", "60");
              backendPid.set(sql.queryForObject("SELECT pg_backend_pid()", Integer.class));
              atCommit.countDown();
              try {
                if (!continueCommit.await(10, TimeUnit.SECONDS))
                  throw new IllegalStateException("연결 중단 대기 시간 초과");
              } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(error);
              }
            }
          });
      var buy = order(BUYER_ACTOR, "retry-buy", Side.BUY, "100", "1");
      var interrupted = first.submit(buy);
      assertThat(atCommit.await(10, TimeUnit.SECONDS)).as("정산 후 커밋 직전 도달").isTrue();
      // 부모 테스트의 별도 연결에서 특정 테스트 거래 연결만 실제 종료합니다.
      assertThat(
              sql.queryForObject(
                  "SELECT pg_terminate_backend(pid) FROM pg_stat_activity"
                      + " WHERE pid=? AND datname=current_database() AND pid<>pg_backend_pid()",
                  Boolean.class,
                  backendPid.get()))
          .isTrue();
      continueCommit.countDown();
      assertThatThrownBy(() -> interrupted.await(Duration.ofSeconds(10)))
          .isInstanceOf(java.util.concurrent.ExecutionException.class);
      waitForFailure(first);
      assertThatThrownBy(
              () ->
                  first
                      .submit(order(BUYER_ACTOR, "while-failed", Side.BUY, "100", "1"))
                      .await(Duration.ofSeconds(2)))
          .hasRootCauseMessage("ENGINE_NOT_READY");
      first.stop();
      manager.setTransactionExecutionListeners(previousListeners);

      // 먼저 저장한 매도 주문만 남고, 중단된 매수·체결·정산은 전부 롤백되어야 합니다.
      assertThat(count("commands")).isEqualTo(1);
      assertThat(count("orders")).isEqualTo(1);
      assertThat(count("trades")).isZero();
      assertThat(count("ledger_entries")).isEqualTo(ledgerRows);
      assertThat(count("outbox")).isEqualTo(1);
      assertThat(
              sql.queryForObject(
                  "SELECT last_command_sequence FROM exchange.engine_state", Long.class))
          .isEqualTo(sequence);
      balance(BUYER, "TQUOTE", "1000", "0");
      balance(SELLER, "TBASE", "9.6", "0.4");
      assertLedgerAndReservations();

      TradingEngine recovered = start(engines);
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
      continueCommit.countDown();
      for (TradingEngine engine : engines) engine.stop();
      manager.setTransactionExecutionListeners(previousListeners);
    }
  }

  private TradingEngine start(List<TradingEngine> engines) {
    var engine = new TradingEngine(service, dataSource, 10, false);
    engines.add(engine);
    engine.start();
    return engine;
  }

  private PlaceOrder order(
      java.util.UUID actor, String key, Side side, String price, String quantity) {
    return new PlaceOrder(
        actor, key, MARKET, side, new BigDecimal(price), new BigDecimal(quantity));
  }

  private void waitForFailure(TradingEngine engine) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (engine.state() != TradingEngine.State.FAILED && System.nanoTime() < deadline)
      Thread.sleep(10);
    assertThat(engine.state()).isEqualTo(TradingEngine.State.FAILED);
  }
}
