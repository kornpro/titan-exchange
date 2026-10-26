package com.titanexchange.alert;

import com.titanexchange.config.HttpsEndpoint;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "titan.alerts.enabled", havingValue = "true")
public class OperationalAlertConfiguration {
  @Bean
  @ConditionalOnProperty(name = "titan.security.enabled", havingValue = "true")
  JwksAlertSchedule jwksAlertSchedule(
      JwksFailureMonitor monitor,
      OperationalAlertMapper mapper,
      PlatformTransactionManager manager) {
    return new JwksAlertSchedule(monitor, mapper, manager);
  }

  @Bean(destroyMethod = "close")
  HttpClient operationalAlertHttpClient() {
    return HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  @Bean
  OperationalAlertDelivery operationalAlertDelivery(
      HttpClient operationalAlertHttpClient,
      @Value("${titan.alerts.url:}") String url,
      @Value("${titan.alerts.bearer-token:}") String token) {
    var uri = HttpsEndpoint.require(url);
    var factory = new JdkClientHttpRequestFactory(operationalAlertHttpClient);
    factory.setReadTimeout(Duration.ofSeconds(5));
    return new OperationalAlertDelivery(
        RestClient.builder().requestFactory(factory).build(), uri, token);
  }

  @Bean
  OperationalAlertSchedule operationalAlertSchedule(
      OperationalAlertMapper mapper,
      OperationalAlertDelivery delivery,
      PlatformTransactionManager manager,
      @Value("${titan.reconciliation.stale-seconds:300}") int staleSeconds) {
    return new OperationalAlertSchedule(mapper, delivery, manager, staleSeconds);
  }
}
