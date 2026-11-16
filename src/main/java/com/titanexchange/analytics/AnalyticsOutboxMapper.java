package com.titanexchange.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface AnalyticsOutboxMapper {
  record Pending(
      long sequence,
      UUID eventId,
      Instant occurredAt,
      String principalId,
      String category,
      String dimension,
      BigDecimal amount,
      String unit,
      UUID rootUuid,
      UUID parentUuid) {}

  @Select(
      "SELECT * FROM exchange.analytics_outbox ORDER BY sequence LIMIT 1 FOR UPDATE SKIP LOCKED")
  Pending lockNext();

  @Delete("DELETE FROM exchange.analytics_outbox WHERE sequence=#{sequence}")
  void delivered(long sequence);

  @Select(
      "SELECT count(*) FROM (SELECT sequence FROM exchange.analytics_outbox LIMIT 10001) pending")
  long pendingCount();
}
