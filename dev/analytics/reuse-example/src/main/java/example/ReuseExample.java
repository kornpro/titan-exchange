package example;

import com.titan.analytics.core.AnalyticsEvent;
import com.titan.analytics.ingestion.EventIngestion;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Titan 프로젝트 의존성 없이 로컬 Maven JAR 두 개만 사용하는 예입니다. */
public final class ReuseExample {
  public static void main(String[] args) {
    List<AnalyticsEvent> accepted = new ArrayList<>();
    var ingestion = new EventIngestion(accepted::add, Set.of("PURCHASE"), Clock.systemUTC(), 10);
    UUID id = UUID.randomUUID();
    Instant now = Instant.now();
    ingestion.accept(
        List.of(
            new AnalyticsEvent(
                1,
                id,
                now,
                now,
                "customer-1",
                "PURCHASE",
                "BOOK",
                new BigDecimal("10000"),
                "KRW",
                id,
                id)));
    if (accepted.size() != 1) throw new IllegalStateException("Expected one purchase");
    System.out.println("Independent Maven JAR reuse: PASS");
  }
}
