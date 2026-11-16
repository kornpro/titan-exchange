package com.titan.analytics.core;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** 한 번 발생한 사실. 재전송할 때 ID, 시각, 내용은 바꾸지 않습니다. */
public record AnalyticsEvent(
    int schemaVersion,
    UUID eventId,
    Instant occurredAt,
    Instant receivedAt,
    String subject,
    String category,
    String dimension,
    BigDecimal amount,
    String unit,
    UUID rootUuid,
    UUID parentUuid) {
  public AnalyticsEvent {
    if (schemaVersion != 1) throw new IllegalArgumentException("Unsupported event version");
    Objects.requireNonNull(eventId);
    Objects.requireNonNull(occurredAt);
    Objects.requireNonNull(receivedAt);
    Objects.requireNonNull(rootUuid);
    Objects.requireNonNull(parentUuid);
    token(subject);
    token(category);
    token(dimension);
    token(unit);
    if (amount == null
        || amount.signum() < 0
        || amount.scale() > 18
        || amount.precision() - amount.scale() > 20)
      throw new IllegalArgumentException("Amount must fit Decimal(38,18)");
  }

  private static void token(String value) {
    if (value == null || !value.matches("[A-Za-z0-9_.:/-]{1,128}"))
      throw new IllegalArgumentException("Invalid analytics label");
  }
}
