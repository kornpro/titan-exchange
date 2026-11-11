package com.titanexchange.reconciliation;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.logging.*;
import java.time.Instant;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.json.JsonMapper;

/** 회차는 DB에 남기고, 한 번 호출할 때 입출금 한 건만 처리합니다. */
@Service
public class TransferBatchService {
  public static class Conflict extends RuntimeException {}

  private final TransferBatchMapper mapper;
  private final TransferCheckService checks;
  private final BalanceRunMapper permissions;
  private final TransactionTemplate transaction;
  private final JsonMapper json = JsonSupport.mapper();

  public TransferBatchService(
      TransferBatchMapper mapper,
      TransferCheckService checks,
      BalanceRunMapper permissions,
      PlatformTransactionManager manager) {
    this.mapper = mapper;
    this.checks = checks;
    this.permissions = permissions;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(20);
  }

  public TransferBatch start(UUID adminId, UUID requestId, String kind, Instant from, Instant to) {
    new TransferBatchSearch(from, to, null, null);
    if (adminId == null
        || requestId == null
        || kind == null
        || !Set.of("DEPOSIT", "WITHDRAWAL").contains(kind)
        || to.isAfter(Instant.now())) {
      throw new IllegalArgumentException("구분·요청 ID와 현재까지의 기간을 확인하세요.");
    }
    return transaction.execute(
        status -> {
          if (!permissions.canRun(adminId))
            throw new AccessDeniedException("RECONCILIATION_RUN_FORBIDDEN");
          var existing = mapper.request(adminId, requestId);
          if (existing != null) return sameRequest(existing, kind, from, to);
          // 관리자 요청의 흐름을 이어받고 개별 항목은 별도 실행 UUID를 사용합니다.
          var parent = MdcScope.current();
          var root = parent == null ? TraceContext.root() : parent.child();
          mapper.insert(
              UUID.randomUUID(),
              adminId,
              requestId,
              kind,
              from,
              to,
              UUID.fromString(root.rootUuid()));
          var saved = sameRequest(mapper.request(adminId, requestId), kind, from, to);
          afterCommit(
              TraceContext.childOf(
                  UUID.fromString(saved.rootUuid()), UUID.fromString(saved.rootUuid())),
              "TRANSFER_BATCH_REQUEST_SAVED batch_id={}",
              saved.id());
          return saved;
        });
  }

  public boolean tick() {
    return Boolean.TRUE.equals(transaction.execute(status -> step()));
  }

  private boolean step() {
    // 여러 작업자가 실행되어도 같은 회차·항목을 동시에 진행하지 않습니다.
    if (!mapper.acquire()) return false;
    var batch = mapper.pending();
    if (batch == null) return false;
    var trace =
        TraceContext.childOf(UUID.fromString(batch.rootUuid()), UUID.fromString(batch.rootUuid()));
    var target = mapper.next(batch);
    if (target == null) {
      mapper.complete(batch.id());
      afterCommit(
          trace,
          "TRANSFER_BATCH_COMPLETED batch_id={} checked={} mismatches={} errors={}",
          batch.id(),
          batch.checkedCount(),
          batch.mismatchCount(),
          batch.errorCount());
      return true;
    }
    try (var ignored = MdcScope.open(trace)) {
      TransferCheck check = null;
      String errorCode = null;
      try {
        check = checks.check(batch.kind(), UUID.fromString(target.id()));
        if (check == null) throw new IllegalStateException("TRANSFER_NOT_FOUND");
      } catch (RuntimeException error) {
        // 금액을 추측하지 않습니다. 검사 실패를 별도로 저장하고 다음 항목으로 갑니다.
        errorCode = error.getClass().getSimpleName();
      }
      String outcome = errorCode != null ? "ERROR" : check.passed() ? "MATCH" : "MISMATCH";
      var result =
          new TransferBatchResult(
              batch.id(),
              target.id(),
              target.createdAt(),
              outcome,
              errorCode == null ? check.checkedAt() : Instant.now(),
              errorCode == null ? json.writeValueAsString(check) : null,
              errorCode,
              trace.uuid());
      // 저장이 실패하면 커서도 롤백됩니다. 다음 호출에서 같은 항목을 다시 점검합니다.
      mapper.save(result);
      mapper.advance(
          batch.id(), target, outcome.equals("MISMATCH") ? 1 : 0, outcome.equals("ERROR") ? 1 : 0);
      afterCommit(
          trace,
          "TRANSFER_BATCH_ITEM_SAVED batch_id={} transfer_id={} outcome={}",
          batch.id(),
          target.id(),
          outcome);
      return true;
    }
  }

  private TransferBatch sameRequest(TransferBatch batch, String kind, Instant from, Instant to) {
    if (!batch.kind().equals(kind) || !batch.fromTime().equals(from) || !batch.toTime().equals(to))
      throw new Conflict();
    return batch;
  }

  private void afterCommit(TraceContext trace, String message, Object... args) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            try (var ignored = MdcScope.open(trace)) {
              LoggerFactory.getLogger(TransferBatchService.class).info(message, args);
            }
          }
        });
  }
}
