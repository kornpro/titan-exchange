package com.titanexchange.analytics;

import com.titan.analytics.core.EventPublisher;
import com.titan.analytics.titan.TitanEvents;
import com.titanexchange.common.PollingWorkers;
import com.titanexchange.logging.*;
import org.slf4j.*;
import org.springframework.context.SmartLifecycle;
import org.springframework.transaction.support.TransactionTemplate;

/** 분석 outbox 행만 잠급니다. Kafka 확인 후 삭제하며 금융 원장에는 쓰지 않습니다. */
public final class AnalyticsRelay implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(AnalyticsRelay.class);
  private final AnalyticsOutboxMapper mapper;
  private final EventPublisher publisher;
  private final TitanEvents events;
  private final TransactionTemplate transaction;
  private final PollingWorkers workers;

  public AnalyticsRelay(
      AnalyticsOutboxMapper mapper,
      EventPublisher publisher,
      TitanEvents events,
      TransactionTemplate transaction) {
    this.mapper = mapper;
    this.publisher = publisher;
    this.events = events;
    this.transaction = transaction;
    workers = new PollingWorkers("analytics-relay", 1, this::runOnce, log);
  }

  public boolean runOnce() {
    return Boolean.TRUE.equals(
        transaction.execute(
            status -> {
              var row = mapper.lockNext();
              if (row == null) return false;
              var trace = TraceContext.childOf(row.rootUuid(), row.parentUuid());
              try (var ignored = MdcScope.open(trace)) {
                log.info("ANALYTICS_PUBLISH_STARTED event_id={}", row.eventId());
                var event =
                    events.business(
                        row.eventId(),
                        row.occurredAt(),
                        row.principalId(),
                        row.category(),
                        row.dimension(),
                        row.amount(),
                        row.unit(),
                        row.rootUuid(),
                        java.util.UUID.fromString(trace.uuid()));
                publisher.publish(event);
                mapper.delivered(row.sequence());
                log.info("ANALYTICS_PUBLISH_CONFIRMED event_id={}", row.eventId());
              }
              return true;
            }));
  }

  public boolean isRunning() {
    return workers.isRunning();
  }

  public void start() {
    workers.start();
  }

  public void stop() {
    workers.stop();
  }
}
