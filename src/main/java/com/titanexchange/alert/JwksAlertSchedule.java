package com.titanexchange.alert;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

public final class JwksAlertSchedule {
  private static final Logger log = LoggerFactory.getLogger(JwksAlertSchedule.class);
  private final JwksFailureMonitor monitor;
  private final OperationalAlertMapper mapper;
  private final TransactionTemplate transaction;

  public JwksAlertSchedule(
      JwksFailureMonitor monitor,
      OperationalAlertMapper mapper,
      PlatformTransactionManager manager) {
    this.monitor = monitor;
    this.mapper = mapper;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(5);
  }

  @Scheduled(fixedDelay = 10000, initialDelay = 10000)
  public void tick() {
    try {
      runOnce();
    } catch (RuntimeException failure) {
      log.error("JWKS_ALERT_STORE_FAILED");
    }
  }

  public void runOnce() {
    var id = monitor.pending();
    if (id == null) return;
    var trace = com.titanexchange.logging.TraceContext.childOf(id, id);
    try (var ignored = com.titanexchange.logging.MdcScope.open(trace)) {
      transaction.executeWithoutResult(status -> mapper.enqueueJwksFailure(id.toString()));
      monitor.stored(id);
      log.warn("JWKS_ALERT_STORED source_id={}", id);
    }
  }
}
