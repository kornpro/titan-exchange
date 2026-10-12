package com.titanexchange.reconciliation;

import java.util.List;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BalanceCheckService {
  private final BalanceCheckMapper mapper;
  private final TransactionTemplate snapshot;

  public BalanceCheckService(BalanceCheckMapper mapper, PlatformTransactionManager manager) {
    this.mapper = mapper;
    snapshot = new TransactionTemplate(manager);
    snapshot.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    snapshot.setReadOnly(true);
    snapshot.setTimeout(10);
  }

  public BalanceCheck check(UUID accountId, String asset) {
    if (accountId == null || asset == null || !asset.matches("[A-Z0-9]{2,20}")) {
      throw new IllegalArgumentException("계정 ID와 자산 코드를 확인하세요.");
    }
    return snapshot.execute(status -> compare(accountId, asset));
  }

  private BalanceCheck compare(UUID accountId, String asset) {
    var balance = mapper.balance(accountId, asset);
    if (balance == null) return null;
    var totals = mapper.totals(accountId, asset);
    var result =
        new BalanceCheck(
            accountId.toString(),
            asset,
            balance.checkedAt(),
            totals.entryCount(),
            List.of(
                new BalanceCheck.Bucket("사용 가능", totals.available(), balance.available()),
                new BalanceCheck.Bucket("예약", totals.reserved(), balance.reserved())));
    LoggerFactory.getLogger(BalanceCheckService.class)
        .info(
            "BALANCE_RECONCILIATION_FINISHED account_id={} asset={} entry_count={} passed={}",
            accountId,
            asset,
            totals.entryCount(),
            result.passed());
    return result;
  }
}
