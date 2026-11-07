package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

class TradingShutdownDatabaseTest extends TradingDatabaseSupport {
  @Test
  void shutdownFinishesActiveCommitRejectsWaitingRequestsAndKeepsOwnership() throws Exception {
    var engine = new TradingEngine(service, dataSource, 10, false);
    var contender = new TradingEngine(service, dataSource, 10, false);
    var manager = (ConfigurableTransactionManager) transactionManager;
    var previousListeners = new ArrayList<>(manager.getTransactionExecutionListeners());
    var atCommit = new CountDownLatch(1);
    var releaseCommit = new CountDownLatch(1);
    var armed = new AtomicBoolean(true);
    var executor = Executors.newSingleThreadExecutor();
    try {
      engine.start();
      engine.submit(order(SELLER_ACTOR, "sell", Side.SELL)).await(Duration.ofSeconds(10));
      // 실제 정산 SQL 실행 후, 커밋 직전에서 기다려 종료와의 경합을 재현합니다.
      manager.addListener(
          new TransactionExecutionListener() {
            @Override
            public void beforeCommit(TransactionExecution transaction) {
              if (!armed.compareAndSet(true, false)) return;
              atCommit.countDown();
              try {
                if (!releaseCommit.await(15, TimeUnit.SECONDS))
                  throw new IllegalStateException("커밋 해제 대기 시간 초과");
              } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("진행 중 거래가 interrupt됨", error);
              }
            }
          });
      var request = order(BUYER_ACTOR, "active-buy", Side.BUY);
      var active = engine.submit(request);
      assertThat(atCommit.await(10, TimeUnit.SECONDS)).isTrue();
      var queuedRequest = order(BUYER_ACTOR, "waiting-buy", Side.BUY);
      var queued = engine.submit(queuedRequest);
      assertThat(engine.queuedCommands()).isEqualTo(1);
      var stopping = executor.submit(() -> engine.stop());
      waitForStopping(engine);
      assertThat(new TradingEngineHealthIndicator(engine).health().getStatus())
          .isEqualTo(Status.OUT_OF_SERVICE);
      rejected(queued);
      rejected(engine.submit(order(BUYER_ACTOR, "late-buy", Side.BUY)));
      assertThat(stopping.isDone()).isFalse();
      assertThat(active.isDone()).isFalse();
      assertThatThrownBy(contender::start)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("ENGINE_ALREADY_OWNED");
      // 별도 연결에서는 매수·체결이 아직 확정되어 보이지 않아야 합니다.
      assertThat(count("commands")).isEqualTo(1);
      assertThat(count("trades")).isZero();
      releaseCommit.countDown();
      var result = active.await(Duration.ofSeconds(10));
      assertThat(result.status()).isEqualTo("FILLED");
      stopping.get(10, TimeUnit.SECONDS);
      assertThat(engine.state()).isEqualTo(TradingEngine.State.STOPPED);
      assertThat(engine.queuedCommands()).isZero();
      assertThat(
              sql.queryForObject(
                  "SELECT owner_uuid FROM exchange.engine_state WHERE id=1", String.class))
          .isNull();
      assertThat(count("commands")).isEqualTo(2);
      assertThat(count("trades")).isEqualTo(1);
      assertThat(count("outbox")).isEqualTo(2);
      balance(BUYER, "TQUOTE", "900", "0");
      balance(BUYER, "TBASE", "1", "0");
      balance(SELLER, "TBASE", "9", "0");
      balance(SELLER, "TQUOTE", "100", "0");
      assertLedgerAndReservations();
      manager.setTransactionExecutionListeners(previousListeners);
      contender.start();
      assertThat(contender.submit(request).await(Duration.ofSeconds(10))).isEqualTo(result);
      assertThat(count("trades")).isEqualTo(1);
      assertThat(count("commands")).isEqualTo(2);
      // 실행 전 거절된 요청은 저장되지 않았으므로 같은 키로 정상 접수할 수 있습니다.
      assertThat(contender.submit(queuedRequest).await(Duration.ofSeconds(10)).status())
          .isEqualTo("OPEN");
      assertThat(count("commands")).isEqualTo(3);
      assertThat(count("trades")).isEqualTo(1);
      balance(BUYER, "TQUOTE", "800", "100");
      assertLedgerAndReservations();
    } finally {
      releaseCommit.countDown();
      executor.shutdown();
      try {
        engine.stop();
        contender.stop();
        assertThat(executor.awaitTermination(25, TimeUnit.SECONDS)).isTrue();
      } finally {
        manager.setTransactionExecutionListeners(previousListeners);
      }
    }
  }

  private PlaceOrder order(java.util.UUID actor, String key, Side side) {
    return new PlaceOrder(actor, key, MARKET, side, new BigDecimal("100"), BigDecimal.ONE);
  }

  private void rejected(OrderTicket ticket) {
    assertThatThrownBy(() -> ticket.await(Duration.ofSeconds(5)))
        .hasRootCauseMessage("ENGINE_NOT_READY");
  }

  private void waitForStopping(TradingEngine engine) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (engine.state() != TradingEngine.State.STOPPING && System.nanoTime() < deadline)
      Thread.sleep(10);
    assertThat(engine.state()).isEqualTo(TradingEngine.State.STOPPING);
  }
}
