package com.titanexchange.reconciliation;

import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.*;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "titan.reconciliation.transfer-enabled", havingValue = "true")
public class TransferBatchSchedule {
  private final TransferBatchService service;

  public TransferBatchSchedule(TransferBatchService service) {
    this.service = service;
  }

  // 한 번에 한 건을 처리해 DB 부하를 제한합니다. 회차는 관리자가 명시적으로 요청합니다.
  @Scheduled(fixedDelay = 1000, initialDelay = 1000)
  public void tick() {
    try {
      service.tick();
    } catch (RuntimeException error) {
      LoggerFactory.getLogger(getClass())
          .error("TRANSFER_BATCH_STORAGE_ERROR type={}", error.getClass().getSimpleName());
    }
  }
}
