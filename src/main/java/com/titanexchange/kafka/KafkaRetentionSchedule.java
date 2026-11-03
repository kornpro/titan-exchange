package com.titanexchange.kafka;

import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "titan.kafka.retention-enabled", havingValue = "true")
public class KafkaRetentionSchedule {
  private static final Logger log = LoggerFactory.getLogger(KafkaRetentionSchedule.class);
  private final KafkaRetentionService service;

  public KafkaRetentionSchedule(KafkaRetentionService service) {
    this.service = service;
  }

  @Scheduled(fixedDelay = 60000, initialDelay = 60000)
  public void tick() {
    try (var ignored = MdcScope.open(TraceContext.root())) {
      try {
        log.info("KAFKA_RETENTION_BATCH affected_count={}", service.runBatch());
      } catch (RuntimeException error) {
        log.error("KAFKA_RETENTION_FAILED type={}", error.getClass().getSimpleName());
      }
    }
  }
}
