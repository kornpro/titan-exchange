package com.titanexchange.settlement;

import com.titanexchange.common.RestClients;
import com.titanexchange.trading.TradingEngine;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;

@Configuration
@ConditionalOnProperty(name = "titan.settlement.worker-enabled", havingValue = "true")
public class SettlementConfiguration {
  @Bean(destroyMethod = "close")
  HttpClient settlementHttpClient() {
    return RestClients.transport(Duration.ofSeconds(3));
  }

  @Bean
  SettlementGateway settlementGateway(
      @Qualifier("settlementHttpClient") HttpClient settlementHttpClient,
      @Value("${titan.settlement.provider-url}") String url,
      @Value("${titan.settlement.key-id}") String key,
      @Value("${titan.settlement.secret}") String secret) {
    return new SettlementHttpGateway(
        url,
        key,
        Base64.getDecoder().decode(secret),
        RestClients.create(settlementHttpClient, Duration.ofSeconds(5)));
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
