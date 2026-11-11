package com.titanexchange.admin;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
public class AdminOutboxService {
  public static class Conflict extends RuntimeException {}

  private final AdminOutboxMapper mapper;
  private final AdminAuditMapper audit;
  private final TransactionTemplate transaction;
  private final JsonMapper json = JsonSupport.mapper();

  public AdminOutboxService(
      AdminOutboxMapper mapper, AdminAuditMapper audit, PlatformTransactionManager manager) {
    this.mapper = mapper;
    this.audit = audit;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(5);
  }

  public AdminOutboxMapper.Result retry(
      UUID adminId, UUID outboxId, String requestId, String reason, String clientIp) {
    if (requestId == null
        || requestId.isBlank()
        || requestId.length() > 128
        || reason == null
        || reason.isBlank()
        || reason.length() > 1000) throw new IllegalArgumentException("요청 ID와 사유를 확인하세요.");
    TraceContext parent = MdcScope.current();
    TraceContext trace = parent == null ? TraceContext.root() : parent.child();
    try (MdcScope ignored = MdcScope.open(trace)) {
      try {
        return transaction.execute(
            status -> execute(adminId, outboxId, requestId, reason, clientIp, trace));
      } catch (RuntimeException error) {
        boolean rejected = error instanceof Conflict || error instanceof AccessDeniedException;
        recordFailure(
            adminId,
            outboxId,
            reason,
            clientIp,
            trace,
            error instanceof Conflict
                ? "IDEMPOTENCY_KEY_CONFLICT"
                : rejected ? "OUTBOX_RETRY_FORBIDDEN" : "COMMIT_RESULT_UNKNOWN",
            !rejected);
        throw error;
      }
    }
  }

  private AdminOutboxMapper.Result execute(
      UUID adminId,
      UUID outboxId,
      String requestId,
      String reason,
      String clientIp,
      TraceContext trace) {
    if (!mapper.canRetry(adminId)) throw new AccessDeniedException("OUTBOX_RETRY_FORBIDDEN");
    var pending =
        new AdminOutboxMapper.Result(
            requestId,
            outboxId.toString(),
            reason,
            "RETRY_PENDING",
            trace.rootUuid(),
            trace.uuid());
    // 동일 요청은 PK 충돌 시 앞선 트랜잭션의 커밋을 기다린 뒤 그 결과를 읽습니다.
    if (mapper.startRequest(adminId, pending) == 0) {
      var saved = mapper.result(adminId, requestId);
      if (!saved.outboxId().equals(outboxId.toString()) || !saved.reason().equals(reason))
        throw new Conflict();
      if (saved.code().equals("RETRY_PENDING")) throw new IllegalStateException("미확정 재시도 결과");
      return saved;
    }
    var before = mapper.lock(outboxId);
    String code;
    if (before == null) code = "OUTBOX_NOT_FOUND";
    else if (!before.status().equals("FAILED")) code = "OUTBOX_NOT_FAILED";
    else if (before.attemptCount() == Integer.MAX_VALUE) code = "ATTEMPT_LIMIT_REACHED";
    else {
      if (mapper.schedule(outboxId) != 1) throw new IllegalStateException("재발송 예약 실패");
      code = "RETRY_SCHEDULED";
    }
    if (mapper.finishRequest(adminId, requestId, code) != 1)
      throw new IllegalStateException("재시도 결과 저장 실패");
    var after = mapper.find(outboxId);
    audit.insert(
        row(
            adminId,
            outboxId,
            reason,
            clientIp,
            trace,
            code.equals("RETRY_SCHEDULED") ? "SUCCEEDED" : "REJECTED",
            code.equals("RETRY_SCHEDULED") ? null : code,
            before == null ? null : json.writeValueAsString(before),
            after == null ? null : json.writeValueAsString(after)));
    LoggerFactory.getLogger(AdminOutboxService.class)
        .info("OUTBOX_RETRY_STAGED outbox_id={} code={}", outboxId, code);
    return new AdminOutboxMapper.Result(
        requestId, outboxId.toString(), reason, code, trace.rootUuid(), trace.uuid());
  }

  public void recordFailure(
      UUID adminId,
      UUID outboxId,
      String reason,
      String clientIp,
      TraceContext trace,
      String code,
      boolean unknown) {
    try {
      transaction.executeWithoutResult(
          status ->
              audit.insert(
                  row(
                      adminId,
                      outboxId,
                      reason,
                      clientIp,
                      trace,
                      unknown ? "UNKNOWN" : "REJECTED",
                      code,
                      null,
                      null)));
    } catch (RuntimeException error) {
      LoggerFactory.getLogger(AdminOutboxService.class)
          .error(
              "ADMIN_AUDIT_WRITE_FAILED admin_id={} outbox_id={} code={}", adminId, outboxId, code);
    }
  }

  private AdminAuditRow row(
      UUID adminId,
      UUID outboxId,
      String reason,
      String ip,
      TraceContext trace,
      String outcome,
      String code,
      String before,
      String after) {
    return new AdminAuditRow(
        Instant.now(),
        UUID.randomUUID(),
        adminId,
        null,
        outboxId.toString(),
        reason,
        outcome,
        before,
        after,
        code,
        UUID.fromString(trace.rootUuid()),
        UUID.fromString(trace.uuid()),
        trace.parentUuid() == null ? null : UUID.fromString(trace.parentUuid()),
        ip,
        "OUTBOX_RETRY",
        "OUTBOX");
  }
}
