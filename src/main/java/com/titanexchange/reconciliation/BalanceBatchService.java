package com.titanexchange.reconciliation;

import com.titanexchange.logging.*;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 한 번 호출할 때 계정·자산 하나만 처리합니다. 메모리에 작업 목록을 쌓지 않습니다. */
@Service
public class BalanceBatchService {
  private final BalanceBatchMapper mapper;
  private final BalanceCheckService checks;
  private final TransactionTemplate transaction;

  public BalanceBatchService(
      BalanceBatchMapper mapper, BalanceCheckService checks, PlatformTransactionManager manager) {
    this.mapper = mapper;
    this.checks = checks;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(20);
  }

  public boolean tick(int intervalSeconds) {
    if (intervalSeconds < 0) throw new IllegalArgumentException("점검 간격은 음수일 수 없습니다.");
    return Boolean.TRUE.equals(transaction.execute(status -> step(intervalSeconds)));
  }

  private boolean step(int intervalSeconds) {
    // 여러 서버가 실행되어도 같은 DB의 점검은 하나씩만 진행합니다. 커밋/롤백 시 자동 해제됩니다.
    if (!mapper.acquire()) return false;
    var batch = mapper.running();
    if (batch == null) {
      if (!mapper.due(intervalSeconds)) return false;
      var id = UUID.randomUUID().toString();
      var root = TraceContext.root();
      mapper.start(id, root.rootUuid(), mapper.upper());
      afterCommit(root, "BALANCE_BATCH_STARTED batch_id={}", id);
      batch = mapper.find(id);
    }
    var target = mapper.next(batch);
    if (target == null) {
      mapper.complete(batch.id());
      var done =
          TraceContext.childOf(
              UUID.fromString(batch.rootUuid()), UUID.fromString(batch.rootUuid()));
      afterCommit(
          done,
          "BALANCE_BATCH_COMPLETED batch_id={} checked={} mismatches={} errors={}",
          batch.id(),
          batch.checkedCount(),
          batch.mismatchCount(),
          batch.errorCount());
      return true;
    }
    var trace =
        TraceContext.childOf(UUID.fromString(batch.rootUuid()), UUID.fromString(batch.rootUuid()));
    try (var ignored = MdcScope.open(trace)) {
      BalanceCheck result;
      try {
        result = checks.check(UUID.fromString(target.accountId()), target.asset());
        if (result == null) throw new IllegalStateException("BALANCE_NOT_FOUND");
      } catch (RuntimeException error) {
        // 실패는 일치로 취급하지 않습니다. 금액을 추측하지 않고 실패 항목을 남깁니다.
        mapper.issue(
            new BalanceIssue(
                batch.id(),
                target.accountId(),
                target.asset(),
                "ERROR",
                Instant.now(),
                null,
                null,
                null,
                null,
                null,
                error.getClass().getSimpleName(),
                trace.uuid()));
        mapper.advance(batch.id(), target, 0, 1);
        afterCommit(
            trace,
            "BALANCE_BATCH_ITEM_ERROR batch_id={} account_id={} asset={}",
            batch.id(),
            target.accountId(),
            target.asset());
        return true;
      }
      if (!result.passed()) {
        var available = result.buckets().get(0);
        var reserved = result.buckets().get(1);
        mapper.issue(
            new BalanceIssue(
                batch.id(),
                target.accountId(),
                target.asset(),
                "MISMATCH",
                result.checkedAt(),
                result.entryCount(),
                available.expected(),
                available.actual(),
                reserved.expected(),
                reserved.actual(),
                null,
                trace.uuid()));
      }
      // 결과 보존과 커서 이동이 함께 커밋됩니다. 저장 실패 시 같은 항목부터 재시도합니다.
      mapper.advance(batch.id(), target, result.passed() ? 0 : 1, 0);
      afterCommit(
          trace,
          "BALANCE_BATCH_ITEM_CHECKED batch_id={} account_id={} asset={} passed={}",
          batch.id(),
          target.accountId(),
          target.asset(),
          result.passed());
      return true;
    }
  }

  private void afterCommit(TraceContext trace, String message, Object... arguments) {
    org.springframework.transaction.support.TransactionSynchronizationManager
        .registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
              @Override
              public void afterCommit() {
                try (var ignored = MdcScope.open(trace)) {
                  LoggerFactory.getLogger(BalanceBatchService.class).info(message, arguments);
                }
              }
            });
  }
}
