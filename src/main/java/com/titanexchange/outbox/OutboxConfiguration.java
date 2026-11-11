package com.titanexchange.outbox;

import com.titanexchange.common.RestClients;
import com.titanexchange.config.HttpsEndpoint;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;

@Configuration
@ConditionalOnProperty(name = "titan.outbox.enabled", havingValue = "true")
public class OutboxConfiguration {
  @Bean(destroyMethod = "close")
  HttpClient outboxHttpClient() {
    return RestClients.transport(Duration.ofSeconds(3));
  }

  @Bean
  OutboxSender outboxSender(
      HttpClient outboxHttpClient,
      @Value("${titan.outbox.order-result-url}") String url,
      @Value("${titan.outbox.bearer-token:}") String token) {
    var uri = HttpsEndpoint.require(url);
    return new OutboxSender(
        RestClients.create(outboxHttpClient, Duration.ofSeconds(5)), uri, token);
  }

  @Bean
  OutboxWorker outboxWorker(
      OutboxStore store, OutboxSender sender, @Value("${titan.outbox.workers:2}") int workers) {
    return new OutboxWorker(store, sender, workers);
  }
}
