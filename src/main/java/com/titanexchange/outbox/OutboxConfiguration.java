package com.titanexchange.outbox;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@ConditionalOnProperty(name = "titan.outbox.enabled", havingValue = "true")
public class OutboxConfiguration {
  @Bean(destroyMethod = "close")
  HttpClient outboxHttpClient() {
    return HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  @Bean
  OutboxSender outboxSender(
      HttpClient outboxHttpClient,
      @Value("${titan.outbox.order-result-url}") String url,
      @Value("${titan.outbox.bearer-token:}") String token) {
    URI uri = URI.create(url);
    if (!"https".equals(uri.getScheme())
        || uri.getHost() == null
        || uri.getUserInfo() != null
        || uri.getFragment() != null)
      throw new IllegalArgumentException("ORDER_RESULT 발송 대상은 서버 설정의 HTTPS 주소여야 합니다.");
    var factory = new JdkClientHttpRequestFactory(outboxHttpClient);
    factory.setReadTimeout(Duration.ofSeconds(5));
    return new OutboxSender(RestClient.builder().requestFactory(factory).build(), uri, token);
  }

  @Bean
  OutboxWorker outboxWorker(
      OutboxStore store, OutboxSender sender, @Value("${titan.outbox.workers:2}") int workers) {
    return new OutboxWorker(store, sender, workers);
  }
}
