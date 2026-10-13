package com.titanexchange.reconciliation;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "titan.reconciliation.enabled", havingValue = "true")
public class BalanceBatchSchedule {
  private final BalanceBatchService service;
  private final int intervalSeconds;
  private final int itemsPerTick;

  public BalanceBatchSchedule(
      BalanceBatchService service,
      @Value("${titan.reconciliation.interval-seconds:3600}") int intervalSeconds,
      @Value("${titan.reconciliation.items-per-tick:50}") int itemsPerTick) {
    if (intervalSeconds < 60) throw new IllegalArgumentException("정기 점검 간격은 60초 이상이어야 합니다.");
    if (itemsPerTick < 1 || itemsPerTick > 1000)
      throw new IllegalArgumentException("한 번에 진행할 항목은 1~1000개입니다.");
    this.itemsPerTick = itemsPerTick;
    this.service = service;
    this.intervalSeconds = intervalSeconds;
  }

  @Scheduled(fixedDelay = 1000, initialDelay = 1000)
  public void tick() {
    try {
      for (int i = 0; i < itemsPerTick; i++) {
        if (Thread.currentThread().isInterrupted() || !service.tick(intervalSeconds)) break;
      }
    } catch (RuntimeException error) {
      LoggerFactory.getLogger(getClass())
          .error("BALANCE_BATCH_STORAGE_ERROR type={}", error.getClass().getSimpleName());
    }
  }
}
