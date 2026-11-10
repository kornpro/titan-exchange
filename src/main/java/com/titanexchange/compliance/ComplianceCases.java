package com.titanexchange.compliance;

import com.titanexchange.trading.OrderRequestException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** 보류 사건은 금융 트랜잭션이 거절돼도 남아야 합니다. 금융 성공을 기록하는 곳이 아닙니다. */
@Service
public class ComplianceCases {
  public static final String POLICY = "SIM-IDENTITY-TRANSFER-v1";
  private final ComplianceMapper mapper;

  public ComplianceCases(ComplianceMapper mapper) {
    this.mapper = mapper;
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 5)
  public UUID prepare(
      UUID actor,
      String kind,
      String request,
      String fingerprint,
      String asset,
      BigDecimal amount) {
    if (!mapper.customer(actor)) throw new OrderRequestException("COMPLIANCE_CUSTOMER_REQUIRED");
    mapper.ensure(actor);
    var subject = mapper.lockSubject(actor);
    if (subject.status().equals("BLOCKED")) throw new OrderRequestException("COMPLIANCE_BLOCKED");
    if (!subject.status().equals("VERIFIED")
        || subject.validUntil() == null
        || !subject.validUntil().isAfter(Instant.now())) {
      // 여러 주문이 들어와도 신원 확인 사건은 현재 주체 버전마다 한 개입니다.
      return open(
          actor,
          "IDENTITY",
          "identity-" + subject.revision(),
          ComplianceGate.digest(actor.toString()),
          null,
          null,
          subject.revision());
    }
    if (kind.equals("IDENTITY")) return null;
    return open(actor, kind, request, fingerprint, asset, amount, subject.revision());
  }

  private UUID open(
      UUID actor,
      String kind,
      String request,
      String hash,
      String asset,
      BigDecimal amount,
      long revision) {
    if (mapper.changed(actor, kind, request, hash))
      throw new OrderRequestException("COMPLIANCE_REQUEST_CHANGED");
    var existing = mapper.find(actor, kind, request, revision);
    if (existing != null) return UUID.fromString(existing.id());
    if (mapper.pending(actor) >= 1000) throw new OrderRequestException("COMPLIANCE_BACKLOG_FULL");
    UUID id = UUID.randomUUID();
    mapper.insert(id, actor, kind, request, hash, POLICY, revision, asset, amount);
    audit(actor, id, null, "CASE_OPENED", "모의 접수 전 확인 필요");
    return id;
  }

  public void audit(UUID actor, UUID id, UUID admin, String event, String reason) {
    mapper.audit(actor, id, admin, event, reason, POLICY, MDC.get("root_uuid"), MDC.get("uuid"));
  }
}
