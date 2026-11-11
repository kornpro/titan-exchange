package com.titanexchange.partner;

import com.titanexchange.common.RestClients;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;

@Configuration
@ConditionalOnProperty(name = "titan.partner.callbacks-enabled", havingValue = "true")
public class PartnerCallbackConfiguration {
  @Bean(destroyMethod = "close")
  HttpClient partnerCallbackHttpClient() {
    return RestClients.transport(Duration.ofSeconds(3));
  }

  @Bean
  PartnerCallbackSender partnerCallbackSender(
      PartnerCallbackKeys keys, @Qualifier("partnerCallbackHttpClient") HttpClient client) {
    return new PartnerCallbackSender(keys, RestClients.create(client, Duration.ofSeconds(5)));
  }

  @Bean
  PartnerCallbackWorker partnerCallbackWorker(
      PartnerCallbackStore store,
      PartnerCallbackSender sender,
      @Value("${titan.partner.workers:2}") int workers) {
    return new PartnerCallbackWorker(store, sender, workers);
  }
}
