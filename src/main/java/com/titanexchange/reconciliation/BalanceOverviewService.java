package com.titanexchange.reconciliation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BalanceOverviewService {
  private final BalanceOverviewMapper mapper;
  private final TransactionTemplate snapshot;
  private final int staleSeconds;
  private final boolean enabled;

  public BalanceOverviewService(
      BalanceOverviewMapper mapper,
      PlatformTransactionManager manager,
      @Value("${titan.reconciliation.stale-seconds:300}") int staleSeconds,
      @Value("${titan.reconciliation.enabled:false}") boolean enabled) {
    if (staleSeconds < 60) throw new IllegalArgumentException("진행 정체 판단 시간은 60초 이상입니다.");
    this.mapper = mapper;
    this.staleSeconds = staleSeconds;
    this.enabled = enabled;
    snapshot = new TransactionTemplate(manager);
    snapshot.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    snapshot.setReadOnly(true);
    snapshot.setTimeout(5);
  }

  public BalanceOverview read() {
    return snapshot.execute(
        status ->
            new BalanceOverview(
                mapper.now(), mapper.running(), mapper.completed(), staleSeconds, enabled));
  }
}
