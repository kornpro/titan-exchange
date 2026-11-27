package com.titan.analytics.ingestion;

import com.titan.analytics.core.*;
import java.time.*;
import java.util.*;

/** 인증은 호스트 앱이 담당합니다. 검증을 끝낸 뒤에만 발행합니다. */
public final class EventIngestion {
  private final EventPublisher publisher;
  private final Set<String> allowedCategories;
  private final Clock clock;
  private final int eventsPerSecond;
  private long second = Long.MIN_VALUE;
  private int used;

  public EventIngestion(
      EventPublisher publisher, Set<String> allowedCategories, Clock clock, int eventsPerSecond) {
    if (eventsPerSecond < 1) throw new IllegalArgumentException("Positive rate required");
    this.publisher = Objects.requireNonNull(publisher);
    this.allowedCategories = Set.copyOf(allowedCategories);
    this.clock = Objects.requireNonNull(clock, "Event clock is required");
    if (this.allowedCategories.isEmpty())
      throw new IllegalArgumentException("At least one event category is required");
    this.eventsPerSecond = eventsPerSecond;
  }

  public void accept(List<AnalyticsEvent> events) {
    if (events == null || events.isEmpty() || events.size() > 50)
      throw new IllegalArgumentException("Batch must contain 1..50 events");
    Instant now = clock.instant();
    for (AnalyticsEvent event : events) {
      if (!allowedCategories.contains(event.category()))
        throw new IllegalArgumentException("Unknown event");
      if (event.occurredAt().isBefore(now.minus(Duration.ofHours(24)))
          || event.occurredAt().isAfter(now.plusSeconds(60)))
        throw new IllegalArgumentException("Event time out of bounds");
    }
    reserve(events.size());
    // 일부 발송 후 실패할 수 있습니다. 클라이언트는 전체 배치를 같은 ID로 재시도합니다.
    for (AnalyticsEvent event : events) publisher.publish(event);
  }

  private synchronized void reserve(int count) {
    long now = clock.instant().getEpochSecond();
    if (now != second) {
      second = now;
      used = 0;
    }
    if (used + count > eventsPerSecond) throw new RateExceeded();
    used += count;
  }

  public static final class RateExceeded extends RuntimeException {}
}
