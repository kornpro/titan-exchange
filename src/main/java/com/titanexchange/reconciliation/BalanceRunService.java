package com.titanexchange.reconciliation;

import com.titanexchange.logging.*;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BalanceRunService {
  public static class Conflict extends RuntimeException {}

  private final BalanceCheckService checks;
  private final BalanceRunMapper mapper;
  private final TransactionTemplate transaction;

  public BalanceRunService(
      BalanceCheckService checks, BalanceRunMapper mapper, PlatformTransactionManager manager) {
    this.checks = checks;
    this.mapper = mapper;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(
        org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(5);
  }

  public BalanceRun save(UUID adminId, UUID requestId, UUID accountId, String asset) {
    if (adminId == null
        || requestId == null
        || accountId == null
        || asset == null
        || !asset.matches("[A-Z0-9]{2,20}"))
      throw new IllegalArgumentException("요청 ID와 계정·자산을 확인하세요.");
    if (!mapper.canRun(adminId)) throw new AccessDeniedException("RECONCILIATION_RUN_FORBIDDEN");
    var existing = mapper.request(adminId, requestId);
    if (existing != null) return sameTarget(existing, accountId, asset);
    var parent = MdcScope.current();
    var trace = parent == null ? TraceContext.root() : parent.child();
    try (var ignored = MdcScope.open(trace)) {
      // 화면에서 전달된 금액을 사용하지 않고 별도의 일관된 스냅샷으로 다시 점검합니다.
      var check = checks.check(accountId, asset);
      if (check == null) throw new IllegalArgumentException("해당 계정·자산의 잔고가 없습니다.");
      var available = check.buckets().get(0);
      var reserved = check.buckets().get(1);
      var candidate =
          new BalanceRun(
              UUID.randomUUID().toString(),
              adminId.toString(),
              requestId.toString(),
              accountId.toString(),
              asset,
              check.checkedAt(),
              null,
              check.entryCount(),
              available.expected(),
              available.actual(),
              reserved.expected(),
              reserved.actual(),
              trace.rootUuid(),
              trace.uuid());
      var saved =
          transaction.execute(
              status -> {
                if (!mapper.canRun(adminId))
                  throw new AccessDeniedException("RECONCILIATION_RUN_FORBIDDEN");
                // 충돌 시 앞선 저장의 커밋을 기다리고 최초 결과를 돌려줍니다.
                mapper.insert(candidate);
                return sameTarget(mapper.request(adminId, requestId), accountId, asset);
              });
      LoggerFactory.getLogger(getClass())
          .info("BALANCE_RECONCILIATION_SAVED report_id={} passed={}", saved.id(), saved.passed());
      return saved;
    }
  }

  private BalanceRun sameTarget(BalanceRun run, UUID accountId, String asset) {
    if (!run.accountId().equals(accountId.toString()) || !run.asset().equals(asset))
      throw new Conflict();
    return run;
  }
}
