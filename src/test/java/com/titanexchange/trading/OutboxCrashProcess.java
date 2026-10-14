package com.titanexchange.trading;

import com.titanexchange.TitanExchangeApplication;
import com.titanexchange.outbox.OutboxSender;
import com.titanexchange.outbox.OutboxStore;
import com.titanexchange.outbox.OutboxWorker;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.SpringApplication;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 실제 발송 코드를 실행하는 테스트 전용 JVM입니다. */
public class OutboxCrashProcess {
  public static void main(String[] args) throws Exception {
    String url = System.getenv("TEST_DB_URL");
    if (url == null || !java.net.URI.create(url.substring(5)).getPath().equals("/titan_test")) {
      throw new IllegalStateException("전용 titan_test DB가 필요합니다.");
    }
    URI endpoint = URI.create(args[0]);
    if (!endpoint.getHost().equals("127.0.0.1")) {
      throw new IllegalArgumentException("테스트 수신기는 로컬 주소만 사용합니다.");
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
                "--titan.reconciliation.enabled=false");
        var http =
            HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()) {
      var factory = new JdkClientHttpRequestFactory(http);
      factory.setReadTimeout(Duration.ofSeconds(30));
      var sender =
          new OutboxSender(RestClient.builder().requestFactory(factory).build(), endpoint, "");
      var worker = new OutboxWorker(context.getBean(OutboxStore.class), sender, 1);
      // 만료 복구 후 실제 재시도 대기 시간(첫 시도는 5초)을 그대로 기다립니다.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
      while (System.nanoTime() < deadline) {
        if (worker.runOnce()) return;
        Thread.sleep(50);
      }
      throw new IllegalStateException("발송할 작업을 찾지 못했습니다.");
    }
  }
}
