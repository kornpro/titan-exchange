package com.titanexchange.alert;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

public class OperationalAlertSchedule {
  private static final Logger log = LoggerFactory.getLogger(OperationalAlertSchedule.class);
  private final OperationalAlertMapper mapper;
  private final OperationalAlertDelivery delivery;
  private final TransactionTemplate transaction;
  private final int staleSeconds;

  public OperationalAlertSchedule(
      OperationalAlertMapper mapper,
      OperationalAlertDelivery delivery,
      PlatformTransactionManager manager,
      int staleSeconds) {
    if (staleSeconds < 60) throw new IllegalArgumentException("정체 판단은 60초 이상입니다.");
    this.mapper = mapper;
    this.delivery = delivery;
    this.staleSeconds = staleSeconds;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(5);
  }

  @Scheduled(fixedDelay = 10000, initialDelay = 10000)
  public void tick() {
    try {
      runOnce();
    } catch (RuntimeException error) {
      log.error("OPERATIONAL_ALERT_CHECK_FAILED type={}", error.getClass().getSimpleName());
    }
  }

  public void runOnce() {
    transaction.executeWithoutResult(status -> mapper.detect(staleSeconds));
    OperationalAlert alert = transaction.execute(status -> mapper.claim());
    if (alert == null) return;
    if (delivery.send(alert)) {
      transaction.executeWithoutResult(status -> mapper.finish(alert));
    }
  }
}
