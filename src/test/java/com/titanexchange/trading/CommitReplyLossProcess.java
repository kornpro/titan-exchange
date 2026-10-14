package com.titanexchange.trading;

import com.titanexchange.TitanExchangeApplication;
import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.boot.SpringApplication;

/** 운영 엔진이 실제 JDBC 응답 유실을 처리하도록 실행하는 테스트 전용 JVM. */
public class CommitReplyLossProcess {
  public static void main(String[] args) throws Exception {
    String url = System.getenv("TEST_DB_URL");
    if (url == null || !java.net.URI.create(url.substring(5)).getPath().equals("/titan_test"))
      throw new IllegalStateException("전용 titan_test DB가 필요합니다.");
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
        var buy = order(1, "lost-reply-buy", Side.BUY, "100", "1");
        if (args[0].equals("interrupt")) {
          engine
              .submit(order(2, "resting-sell", Side.SELL, "90", "0.4"))
              .await(Duration.ofSeconds(10));
          System.out.println("COMMIT_PROXY_READY");
          System.out.flush();
          if (System.in.read() != '\n') throw new IllegalStateException("테스트 시작 신호 없음");
          try {
            engine.submit(buy).await(Duration.ofSeconds(15));
            throw new IllegalStateException("유실된 커밋 응답을 성공으로 처리했습니다.");
          } catch (ExecutionException expected) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (engine.state() != TradingEngine.State.FAILED && System.nanoTime() < deadline)
              Thread.sleep(10);
            if (engine.state() != TradingEngine.State.FAILED)
              throw new IllegalStateException("엔진이 복구 대기 상태가 아닙니다.");
          }
        } else {
          var result = engine.submit(buy).await(Duration.ofSeconds(10));
          if (!result.status().equals("PARTIALLY_FILLED")
              || !engine.submit(buy).await(Duration.ofSeconds(10)).equals(result))
            throw new IllegalStateException("기존 주문 결과 복구 실패");
          // 복원된 남은 매수 수량 0.6도 실제로 체결할 수 있어야 합니다.
          engine
              .submit(order(2, "remaining-sell", Side.SELL, "100", "0.6"))
              .await(Duration.ofSeconds(10));
        }
      } finally {
        engine.stop();
      }
    }
  }

  private static PlaceOrder order(int actor, String key, Side side, String price, String quantity) {
    return new PlaceOrder(
        new UUID(0, actor),
        key,
        new UUID(0, 21),
        side,
        new BigDecimal(price),
        new BigDecimal(quantity));
  }
}
