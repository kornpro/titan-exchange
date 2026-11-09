package com.titanexchange.ramp;

import com.titanexchange.trading.TradingEngine;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@ConditionalOnProperty(name = "titan.ramp.worker-enabled", havingValue = "true")
public class RampConfiguration {
  @Bean(destroyMethod = "close")
  HttpClient rampHttpClient() {
    return HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  @Bean
  RampGateway rampGateway(
      @Qualifier("rampHttpClient") HttpClient http,
      @Value("${titan.ramp.provider-url}") String url,
      @Value("${titan.ramp.key-id}") String key,
      @Value("${titan.ramp.secret}") String secret) {
    var factory = new JdkClientHttpRequestFactory(http);
    factory.setReadTimeout(Duration.ofSeconds(5));
    return new RampHttpGateway(
        url,
        key,
        Base64.getDecoder().decode(secret),
        RestClient.builder().requestFactory(factory).build());
  }

  @Bean
  RampWorker rampWorker(
      TradingEngine engine,
      RampMapper mapper,
      RampGateway gateway,
      @Value("${titan.ramp.system-actor-id}") UUID actor,
      @Value("${titan.ramp.workers:1}") int count) {
    return new RampWorker(engine, mapper, gateway, actor, count);
  }
}
