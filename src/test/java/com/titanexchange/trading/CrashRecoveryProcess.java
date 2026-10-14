package com.titanexchange.trading;

import com.titanexchange.TitanExchangeApplication;
import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

/** 강제 종료 테스트에서만 실행하는 자식 JVM입니다. 운영 코드에는 중단 훅을 넣지 않습니다. */
public class CrashRecoveryProcess {
  public static void main(String[] args) throws Exception {
    String url = System.getenv("TEST_DB_URL");
    if (url == null || !java.net.URI.create(url.substring(5)).getPath().equals("/titan_test")) {
      throw new IllegalStateException("전용 titan_test DB가 필요합니다.");
    }
    try (var context =
        SpringApplication.run(
            TitanExchangeApplication.class,
            "--server.port=0",
            "--server.ssl.enabled=false",
            "--titan.trading.engine-enabled=false",
            "--titan.admin.enabled=false",
            "--titan.security.enabled=false",
            "--titan.outbox.enabled=false",
            "--titan.reconciliation.enabled=false",
            "--titan.trading.fee-account-id=" + new UUID(0, 13))) {
      var engine =
          new TradingEngine(
              context.getBean(OrderTransactionService.class),
              context.getBean(DataSource.class),
              10,
              false);
      engine.start();
      try {
        // 시작 복구 트랜잭션이 끝난 뒤, 다음 주문의 커밋 경계에만 대기 지점을 둡니다.
        if (!args[0].equals("recover")) {
          context
              .getBean(ConfigurableTransactionManager.class)
              .addListener(
                  new TransactionExecutionListener() {
                    @Override
                    public void beforeCommit(TransactionExecution transaction) {
                      if (args[0].equals("before-commit")) pause("CRASH_TEST_BEFORE_COMMIT");
                    }

                    @Override
                    public void afterCommit(TransactionExecution transaction, Throwable failure) {
                      if (args[0].equals("after-commit") && failure == null)
                        pause("CRASH_TEST_AFTER_COMMIT");
                    }
                  });
        }
        engine.submit(order(1, "crash-buy", Side.BUY, "100")).await(Duration.ofSeconds(30));
        engine.submit(order(2, "recovery-sell", Side.SELL, "90")).await(Duration.ofSeconds(30));
      } finally {
        engine.stop();
      }
    }
  }

  private static void pause(String marker) {
    System.out.println(marker);
    System.out.flush();
    try {
      // 부모 테스트가 이 자식 JVM만 강제 종료합니다. 종료 훅은 실행되지 않습니다.
      new java.util.concurrent.CountDownLatch(1).await();
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("중단 지점 대기 실패", error);
    }
  }

  private static PlaceOrder order(int actor, String key, Side side, String price) {
    return new PlaceOrder(
        new UUID(0, actor), key, new UUID(0, 21), side, new BigDecimal(price), BigDecimal.ONE);
  }
}
