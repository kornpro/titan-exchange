package com.titanexchange.partner;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@ConditionalOnProperty(name = "titan.partner.callbacks-enabled", havingValue = "true")
public class PartnerCallbackConfiguration {
  @Bean(destroyMethod = "close")
  HttpClient partnerCallbackHttpClient() {
    return HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  @Bean
  PartnerCallbackSender partnerCallbackSender(
      PartnerCallbackKeys keys, @Qualifier("partnerCallbackHttpClient") HttpClient client) {
    var factory = new JdkClientHttpRequestFactory(client);
    factory.setReadTimeout(Duration.ofSeconds(5));
    return new PartnerCallbackSender(keys, RestClient.builder().requestFactory(factory).build());
  }

  @Bean
  PartnerCallbackWorker partnerCallbackWorker(
      PartnerCallbackStore store,
      PartnerCallbackSender sender,
      @Value("${titan.partner.workers:2}") int workers) {
    return new PartnerCallbackWorker(store, sender, workers);
  }
}
