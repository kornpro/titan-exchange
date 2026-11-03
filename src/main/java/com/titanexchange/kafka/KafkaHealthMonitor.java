package com.titanexchange.kafka;

import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(
    name = {"titan.kafka.enabled", "titan.kafka.monitor-enabled"},
    havingValue = "true")
public class KafkaHealthMonitor {
  private static final Logger log = LoggerFactory.getLogger(KafkaHealthMonitor.class);
  private final KafkaIncidentService incidents;
  private final KafkaBacklog backlog;
  private final KafkaConsumerProgress progress;
  private String previous;
  private long nextReminder;

  public KafkaHealthMonitor(
      KafkaBacklog backlog, KafkaConsumerProgress progress, KafkaIncidentService incidents) {
    this.backlog = backlog;
    this.incidents = incidents;
    this.progress = progress;
  }

  @Scheduled(fixedDelay = 10000, initialDelay = 10000)
  public void tick() {
    check();
  }

  /** 상태 변화는 즉시, 계속되는 상태는 5분마다 로그로 남깁니다. */
  public synchronized String check() {
    try (var ignored = MdcScope.open(TraceContext.root())) {
      java.time.Instant observedAt = java.time.Instant.now();
      String state;
      try {
        boolean full = backlog.full();
        String consumer = progress.read().state();
        state = (full ? "BACKLOG_FULL" : "BACKLOG_BELOW_LIMIT") + "/" + consumer;
      } catch (RuntimeException error) {
        state = "CHECK_FAILED";
      }
      long now = System.nanoTime();
      if (!state.equals(previous) || now >= nextReminder) {
        if (state.equals("BACKLOG_BELOW_LIMIT/WITHIN_THRESHOLD"))
          log.info(
              "KAFKA_HEALTH_OBSERVED state={} previous={} pending_limit={}",
              state,
              previous,
              backlog.limit());
        else
          log.warn(
              "KAFKA_HEALTH_ATTENTION state={} previous={} pending_limit={}",
              state,
              previous,
              backlog.limit());
        previous = state;
        nextReminder = now + Duration.ofMinutes(5).toNanos();
      }
      try {
        incidents.observe(state, observedAt);
      } catch (RuntimeException error) {
        log.error("KAFKA_HEALTH_ALERT_STORE_FAILED type={}", error.getClass().getSimpleName());
      }
      return state;
    }
  }
}
