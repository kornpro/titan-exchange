package com.titanexchange.settlement;

import com.titanexchange.trading.TradingEngine;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@ConditionalOnProperty(name = "titan.settlement.worker-enabled", havingValue = "true")
public class SettlementConfiguration {
  @Bean(destroyMethod = "close")
  HttpClient settlementHttpClient() {
    return HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  @Bean
  SettlementGateway settlementGateway(
      @Qualifier("settlementHttpClient") HttpClient settlementHttpClient,
      @Value("${titan.settlement.provider-url}") String url,
      @Value("${titan.settlement.key-id}") String key,
      @Value("${titan.settlement.secret}") String secret) {
    var factory = new JdkClientHttpRequestFactory(settlementHttpClient);
    factory.setReadTimeout(Duration.ofSeconds(5));
    return new SettlementHttpGateway(
        url,
        key,
        Base64.getDecoder().decode(secret),
        RestClient.builder().requestFactory(factory).build());
  }

  @Bean
  SettlementWorker settlementWorker(
      TradingEngine engine,
      SettlementMapper mapper,
      SettlementGateway gateway,
      @Value("${titan.settlement.system-actor-id}") UUID actor,
      @Value("${titan.settlement.workers:1}") int workers) {
    return new SettlementWorker(engine, mapper, gateway, actor, workers);
  }
}
