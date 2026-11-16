package com.titan.analytics.ingestion;

import static org.junit.jupiter.api.Assertions.*;

import com.titan.analytics.core.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class EventIngestionTest {
  Instant now = Instant.parse("2026-11-16T00:00:00Z");

  AnalyticsEvent event(String category, Instant at) {
    UUID id = UUID.randomUUID();
    return new AnalyticsEvent(
        1, id, at, now, "customer", category, "PAGE", BigDecimal.ZERO, "NONE", id, id);
  }

  @Test
  void validatesEntireBatchBeforeAnyPublish() {
    var sent = new ArrayList<AnalyticsEvent>();
    var ingestion =
        new EventIngestion(sent::add, Set.of("VIEW"), Clock.fixed(now, ZoneOffset.UTC), 10);
    assertThrows(
        IllegalArgumentException.class,
        () -> ingestion.accept(List.of(event("VIEW", now), event("SECRET", now))));
    assertTrue(sent.isEmpty());
  }

  @Test
  void rejectsStaleEventsAndLimitsRate() {
    var sent = new ArrayList<AnalyticsEvent>();
    var ingestion =
        new EventIngestion(sent::add, Set.of("VIEW"), Clock.fixed(now, ZoneOffset.UTC), 1);
    assertThrows(
        IllegalArgumentException.class,
        () -> ingestion.accept(List.of(event("VIEW", now.minusSeconds(90000)))));
    ingestion.accept(List.of(event("VIEW", now)));
    assertThrows(
        EventIngestion.RateExceeded.class, () -> ingestion.accept(List.of(event("VIEW", now))));
    assertEquals(1, sent.size());
  }

  @Test
  void neverAcknowledgesUnconfirmedPublish() {
    var ingestion =
        new EventIngestion(
            event -> {
              throw new IllegalStateException();
            },
            Set.of("VIEW"),
            Clock.fixed(now, ZoneOffset.UTC),
            1);
    assertThrows(IllegalStateException.class, () -> ingestion.accept(List.of(event("VIEW", now))));
  }
}
