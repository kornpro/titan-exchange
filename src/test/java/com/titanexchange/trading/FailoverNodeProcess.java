package com.titanexchange.trading;

import com.titanexchange.TitanExchangeApplication;
import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.transaction.*;

/** 임시 DB와 테스트 명령 파일만 사용하는 장애 실습용 JVM입니다. 운영 API를 추가하지 않습니다. */
public class FailoverNodeProcess {
  public static void main(String[] args) throws Exception {
    String url = System.getenv("DB_URL");
    if (url == null || !java.net.URI.create(url.substring(5)).getPath().equals("/titan_test"))
      throw new IllegalStateException("전용 titan_test DB가 필요합니다.");
    Path directory = Path.of(args[0]);
    Files.createDirectories(directory);
    try (var context =
        SpringApplication.run(
            TitanExchangeApplication.class,
            "--server.port=0",
            "--server.address=0.0.0.0",
            "--server.ssl.enabled=false",
            "--titan.ha.enabled=true",
            "--titan.ha.poll-millis=200",
            "--titan.trading.engine-enabled=true",
            "--titan.trading.fee-account-id=" + new UUID(0, 13),
            "--titan.admin.enabled=false",
            "--titan.security.enabled=false",
            "--titan.outbox.enabled=false",
            "--titan.kafka.enabled=false",
            "--titan.reconciliation.enabled=false",
            "--titan.reconciliation.transfer-enabled=false",
            "--titan.alerts.enabled=false",
            "--titan.deposit.simulator-enabled=false",
            "--titan.withdrawal.simulator-enabled=false",
            "--titan.bitcoin.enabled=false",
            "--titan.bitcoin.collector-enabled=false",
            "--titan.bitcoin.withdrawal-enabled=false")) {
      int port = ((WebServerApplicationContext) context).getWebServer().getPort();
      Files.writeString(directory.resolve("port"), Integer.toString(port));
      var engine = context.getBean(TradingEngine.class);
      while (!Files.exists(directory.resolve("stop"))) {
        try (var requests = Files.list(directory)) {
          for (Path request :
              requests.filter(p -> p.toString().endsWith(".request")).sorted().toList()) {
            var properties = new Properties();
            try (var input = Files.newBufferedReader(request)) {
              properties.load(input);
            }
            Files.delete(request);
            String mode = properties.getProperty("mode", "");
            if (!mode.isBlank())
              context
                  .getBean(ConfigurableTransactionManager.class)
                  .addListener(
                      new TransactionExecutionListener() {
                        private void pause() {
                          try {
                            Files.writeString(directory.resolve("paused"), mode);
                            new CountDownLatch(1).await();
                          } catch (Exception error) {
                            throw new IllegalStateException(error);
                          }
                        }

                        public void beforeCommit(TransactionExecution transaction) {
                          if (mode.equals("before")) pause();
                        }

                        public void afterCommit(
                            TransactionExecution transaction, Throwable failure) {
                          if (mode.equals("after") && failure == null) pause();
                        }
                      });
            Side side = Side.valueOf(properties.getProperty("side"));
            var order =
                new PlaceOrder(
                    new UUID(0, side == Side.BUY ? 1 : 2),
                    properties.getProperty("key"),
                    new UUID(0, 21),
                    side,
                    new BigDecimal(properties.getProperty("price", "100")),
                    BigDecimal.ONE);
            var answer = new Properties();
            try {
              var outcome = engine.submit(order).await(Duration.ofSeconds(20));
              answer.setProperty("command", outcome.commandId().toString());
              answer.setProperty("order", outcome.orderId().toString());
              answer.setProperty("code", outcome.code());
            } catch (Exception error) {
              answer.setProperty("error", error.getClass().getSimpleName());
            }
            Path result =
                directory.resolve(
                    request.getFileName().toString().replace(".request", ".response"));
            Path pending = Path.of(result + ".pending");
            try (var output = Files.newBufferedWriter(pending)) {
              answer.store(output, "Synthetic failover response");
            }
            Files.move(pending, result, StandardCopyOption.ATOMIC_MOVE);
          }
        }
        Thread.sleep(20);
      }
    }
  }
}
