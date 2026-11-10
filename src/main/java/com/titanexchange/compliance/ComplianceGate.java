package com.titanexchange.compliance;

import com.titanexchange.trading.OrderRequestException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 새 금융 접수 직전에 호출합니다. 외부 기관 조회나 송금은 하지 않습니다. */
@Service
public class ComplianceGate {
  private final boolean enabled;
  private final ComplianceCases cases;
  private final ComplianceMapper mapper;

  public ComplianceGate(
      @Value("${titan.compliance.enabled:false}") boolean enabled,
      ComplianceCases cases,
      ComplianceMapper mapper) {
    this.enabled = enabled;
    this.cases = cases;
    this.mapper = mapper;
  }

  public boolean enabled() {
    return enabled;
  }

  public void identity(UUID actor, String request, String hash) {
    require(actor, "IDENTITY", request, hash, null, null);
  }

  public void require(
      UUID actor, String kind, String request, String hash, String asset, BigDecimal amount) {
    if (!enabled) return;
    UUID id = cases.prepare(actor, kind, request, hash, asset, amount);
    // 이 공유 잠금은 호출자의 금융 커밋까지 유지합니다. 검토/긴급 차단과 실행의 순서를 고정합니다.
    var subject = mapper.readSubject(actor);
    boolean verified =
        subject != null
            && subject.status().equals("VERIFIED")
            && subject.validUntil() != null
            && subject.validUntil().isAfter(Instant.now());
    if (!verified) deny(id, "COMPLIANCE_IDENTITY_REQUIRED");
    if (kind.equals("IDENTITY")) return;
    var c = id == null ? null : mapper.readCase(id);
    boolean allowed =
        c != null
            && c.kind().equals(kind)
            && c.fingerprint().equals(hash)
            && c.policyVersion().equals(ComplianceCases.POLICY)
            && c.subjectRevision() == subject.revision()
            && c.status().equals("APPROVED")
            && c.validUntil() != null
            && c.validUntil().isAfter(Instant.now());
    if (!allowed) deny(id, "COMPLIANCE_REVIEW_REQUIRED");
    // 이 이벤트는 접수 통제 통과이며 송금 완료가 아닙니다. 실제 성공은 금융 명령/원장을 확인합니다.
    cases.audit(actor, id, null, "ADMISSION_ALLOWED", "모의 확인 후 신규 접수 허용");
  }

  private static void deny(UUID id, String code) {
    LoggerFactory.getLogger(ComplianceGate.class)
        .info("COMPLIANCE_HELD case_id={} code={}", id, code);
    throw new OrderRequestException(code);
  }

  public static String digest(String input) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
