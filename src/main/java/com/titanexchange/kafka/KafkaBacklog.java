package com.titanexchange.kafka;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 발송 대기는 DB 기준으로 판단합니다. 소비 지연과는 다른 제한입니다. */
@Service
public class KafkaBacklog {
  private final KafkaOrderMapper mapper;
  private final boolean enabled;
  private final int limit;

  public KafkaBacklog(
      KafkaOrderMapper mapper,
      @Value("${titan.kafka.enabled:false}") boolean enabled,
      @Value("${titan.kafka.pending-order-limit:10000}") int limit) {
    if (limit < 1 || limit > 100000)
      throw new IllegalArgumentException("Kafka pending limit must be 1..100000");
    this.mapper = mapper;
    this.enabled = enabled;
    this.limit = limit;
  }

  public int limit() {
    return limit;
  }

  public boolean full() {
    return enabled && mapper.pendingLimitReached(limit);
  }
}
