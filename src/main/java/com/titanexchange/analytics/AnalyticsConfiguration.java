package com.titanexchange.analytics;

import com.titan.analytics.clickhouse.ClickHouseAnalytics;
import com.titan.analytics.ingestion.EventIngestion;
import com.titan.analytics.kafka.KafkaEventPublisher;
import com.titan.analytics.titan.TitanEvents;
import java.net.URI;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
@ConditionalOnProperty(name = "titan.analytics.enabled", havingValue = "true")
public class AnalyticsConfiguration {
  @Bean
  KafkaEventPublisher analyticsPublisher(
      @Value("${titan.analytics.bootstrap:127.0.0.1:19092}") String bootstrap,
      @Value("${titan.analytics.pipeline:titan-analytics-v1}") String pipeline) {
    return new KafkaEventPublisher(Map.of("bootstrap.servers", bootstrap), pipeline + ".events");
  }

  @Bean
  TitanEvents titanEvents(@Value("${titan.analytics.subject-key}") String key) {
    return new TitanEvents(key);
  }

  @Bean
  EventIngestion analyticsIngestion(KafkaEventPublisher publisher) {
    return new EventIngestion(publisher, Set.of("PAGE_VIEW"), Clock.systemUTC(), 1000);
  }

  @Bean
  AnalyticsRelay analyticsRelay(
      AnalyticsOutboxMapper mapper,
      KafkaEventPublisher publisher,
      TitanEvents events,
      PlatformTransactionManager manager) {
    return new AnalyticsRelay(mapper, publisher, events, new TransactionTemplate(manager));
  }

  @Bean
  ClickHouseAnalytics analyticsStore(
      @Value("${titan.analytics.clickhouse:http://127.0.0.1:18123}") URI endpoint,
      @Value("${titan.analytics.user:analytics}") String user,
      @Value("${titan.analytics.password}") String password) {
    return new ClickHouseAnalytics(endpoint, user, password);
  }
}
