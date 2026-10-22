package com.titanexchange.trading;

import com.titanexchange.TitanExchangeApplication;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.transaction.*;

/** 테스트 전용 JVM. 운영 코드에는 커밋 대기 지점을 추가하지 않습니다. */
public class GracefulShutdownProcess {
  public static void main(String[] args) throws Exception {
    String url = System.getenv("TEST_DB_URL");
    if (url == null || !java.net.URI.create(url.substring(5)).getPath().equals("/titan_test"))
      throw new IllegalStateException("전용 titan_test DB가 필요합니다.");
    Path directory = Path.of(args[0]);
    var app =
        new SpringApplication(
            TitanExchangeApplication.class, OrderApiDatabaseTest.JwtTestConfiguration.class);
    var context =
        app.run(
            "--server.port=0",
            "--spring.lifecycle.timeout-per-shutdown-phase="
                + (args[1].endsWith("timeout") ? "1s" : "30s"),
            "--server.address=127.0.0.1",
            "--server.ssl.enabled=false",
            "--titan.trading.engine-enabled=true",
            "--titan.trading.response-wait-millis=10000",
            "--titan.trading.fee-account-id=" + new UUID(0, 13),
            "--titan.security.enabled=true",
            "--titan.security.issuer=https://issuer.test",
            "--titan.security.jwk-set-uri=https://issuer.test/jwks",
            "--titan.security.audience=titan-test",
            "--titan.admin.enabled=false",
            "--titan.outbox.enabled=false",
            "--titan.reconciliation.enabled=false",
            "--titan.reconciliation.transfer-enabled=false",
            "--titan.alerts.enabled=false",
            "--titan.deposit.simulator-enabled=false",
            "--titan.withdrawal.simulator-enabled=false");
    if (!args[1].equals("normal")) {
      context
          .getBean(ConfigurableTransactionManager.class)
          .addListener(
              new TransactionExecutionListener() {
                @Override
                public void beforeCommit(TransactionExecution transaction) {
                  try {
                    Files.writeString(directory.resolve("at-commit"), "ready");
                    long deadline =
                        System.nanoTime()
                            + TimeUnit.SECONDS.toNanos(args[1].equals("engine-timeout") ? 120 : 20);
                    while (!Files.exists(directory.resolve("release"))) {
                      if (context.getBean(TradingEngine.class).state()
                          == TradingEngine.State.STOPPING)
                        Files.writeString(directory.resolve("engine-stopping"), "ready");
                      if (System.nanoTime() >= deadline)
                        throw new IllegalStateException("커밋 대기 초과");
                      Thread.sleep(10);
                    }
                  } catch (Exception error) {
                    throw new IllegalStateException("테스트 커밋 대기 실패", error);
                  }
                }
              });
    }
    Files.writeString(
        directory.resolve("token"),
        OrderApiDatabaseTest.token("buyer", "orders:write orders:read"));
    Files.writeString(
        directory.resolve("port"),
        Integer.toString(((WebServerApplicationContext) context).getWebServer().getPort()));
    // JVM의 실제 SIGTERM 종료 훅이 Spring context를 닫도록 프로세스를 유지합니다.
    new CountDownLatch(1).await();
  }
}
