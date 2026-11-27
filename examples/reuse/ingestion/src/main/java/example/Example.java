package example;

import com.titan.analytics.core.AnalyticsEvent;
import com.titan.analytics.ingestion.EventIngestion;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;

public class Example {
  public static void main(String[] args) {
    var now = Instant.parse("2026-11-27T00:00:00Z");
    var sent = new ArrayList<AnalyticsEvent>();
    var service = new EventIngestion(sent::add, Set.of("PURCHASE"), Clock.fixed(now, ZoneOffset.UTC), 10);
    var id = UUID.randomUUID();
    var event = new AnalyticsEvent(
        1, id, now, now, "shop-customer", "PURCHASE", "BOOK", BigDecimal.TEN, "KRW", id, id);
    service.accept(List.of(event));
    if (sent.size() != 1) throw new AssertionError("capture");
    System.out.println("PASS: shopping event, fixed clock, no exchange/Kafka/DB");
  }
}
