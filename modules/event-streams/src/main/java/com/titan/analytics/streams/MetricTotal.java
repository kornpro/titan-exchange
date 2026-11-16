package com.titan.analytics.streams;

import com.titan.analytics.core.AnalyticsEvent;
import java.math.BigDecimal;
import java.util.UUID;

/** 추적 정보는 이 집계를 마지막으로 갱신한 사건입니다. 전체 원인 목록을 뜻하지 않습니다. */
public record MetricTotal(long count, BigDecimal amount, UUID rootUuid, UUID parentUuid) {
  public static MetricTotal empty() {
    return new MetricTotal(0, BigDecimal.ZERO, null, null);
  }

  public MetricTotal add(AnalyticsEvent event) {
    return new MetricTotal(
        Math.addExact(count, 1), amount.add(event.amount()), event.rootUuid(), event.parentUuid());
  }
}
