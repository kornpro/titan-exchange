package com.titanexchange.alert;

import java.net.URI;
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
    URI uri = URI.create(url);
    if (!"https".equals(uri.getScheme())
        || uri.getHost() == null
        || uri.getUserInfo() != null
        || uri.getFragment() != null) {
      throw new IllegalArgumentException("경보 수신 주소는 서버 설정의 HTTPS 주소여야 합니다.");
    }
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
