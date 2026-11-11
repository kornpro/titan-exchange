package com.titanexchange.compliance;

import com.titanexchange.common.JsonSupport;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/** 자료 준비자와 최종 판단자를 분리합니다. 모의 참조만 받고 개인정보 원문은 받지 않습니다. */
@Service
public class ComplianceReviewService {
  public record Evidence(
      String subjectType,
      String identityRef,
      String ownerRef,
      String sanctions,
      String counterpartyRef,
      String travel,
      String transferRef,
      String fingerprint) {}

  private final ComplianceMapper mapper;
  private final ComplianceCases cases;
  private final JsonMapper json = JsonSupport.mapper();

  public ComplianceReviewService(ComplianceMapper mapper, ComplianceCases cases) {
    this.mapper = mapper;
    this.cases = cases;
  }

  public void permission(UUID admin, String permission) {
    if (!mapper.allowed(admin, permission))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "COMPLIANCE_PERMISSION_REQUIRED");
  }

  private void reason(String value) {
    if (value == null || value.isBlank() || value.length() > 300)
      throw new IllegalArgumentException("사유는 1~300자입니다. 개인정보를 입력하지 마세요.");
  }

  private static void ref(String value) {
    if (value == null || !value.matches("sim-[a-z0-9-]{1,90}"))
      throw new IllegalArgumentException("sim-으로 시작하는 모의 참조만 허용합니다.");
  }

  private ComplianceMapper.CaseRow lock(UUID id) {
    String actor = mapper.actor(id);
    if (actor == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "CASE_NOT_FOUND");
    mapper.lockSubject(UUID.fromString(actor));
    return mapper.lockCase(id);
  }

  private void revision(ComplianceMapper.CaseRow row, long expected) {
    if (row.revision() != expected)
      throw new ResponseStatusException(HttpStatus.CONFLICT, "CASE_CHANGED");
    if (!Set.of("PENDING", "READY").contains(row.status()))
      throw new ResponseStatusException(HttpStatus.CONFLICT, "CASE_CLOSED");
  }

  @Transactional(timeout = 5)
  public void evidence(UUID admin, UUID id, long expected, Evidence proof, String reason) {
    permission(admin, "COMPLIANCE_PREPARE");
    reason(reason);
    var c = lock(id);
    revision(c, expected);
    if (proof == null
        || proof.subjectType() == null
        || !Set.of("PERSON", "BUSINESS").contains(proof.subjectType()))
      throw new IllegalArgumentException("PERSON/BUSINESS 확인 필요");
    ref(proof.identityRef());
    if (!c.fingerprint().equals(proof.fingerprint()))
      throw new IllegalArgumentException("증빙 대상 해시가 사건과 다릅니다.");
    if (proof.ownerRef() != null) ref(proof.ownerRef());
    if (proof.counterpartyRef() != null) ref(proof.counterpartyRef());
    if (proof.transferRef() != null) ref(proof.transferRef());
    if (c.kind().equals("IDENTITY") && !"NOT_APPLICABLE".equals(proof.travel()))
      throw new IllegalArgumentException("신원 확인의 정보전송 상태는 NOT_APPLICABLE입니다.");
    if (mapper.business(UUID.fromString(c.actorId())) && !proof.subjectType().equals("BUSINESS"))
      throw new IllegalArgumentException("파트너는 사업자 확인이 필요합니다.");
    if (proof.subjectType().equals("BUSINESS")) ref(proof.ownerRef());
    if (proof.sanctions() == null
        || !Set.of("CLEAR", "HIT", "UNAVAILABLE").contains(proof.sanctions()))
      throw new IllegalArgumentException("모의 점검 상태 오류");
    boolean ready = proof.sanctions().equals("CLEAR");
    if (!c.kind().equals("IDENTITY")) {
      ref(proof.counterpartyRef());
      ref(proof.transferRef());
      if (proof.travel() == null
          || !Set.of("MATCH", "MISMATCH", "UNAVAILABLE").contains(proof.travel()))
        throw new IllegalArgumentException("모의 정보 확인 상태 오류");
      ready &= proof.travel().equals("MATCH");
    }
    mapper.evidence(id, admin, json.writeValueAsString(proof), ready ? "READY" : "PENDING");
    cases.audit(UUID.fromString(c.actorId()), id, admin, "EVIDENCE_PREPARED", reason);
  }

  @Transactional(timeout = 5)
  public void decide(
      UUID admin, UUID id, long expected, boolean approve, int validMinutes, String reason) {
    permission(admin, "COMPLIANCE_DECIDE");
    reason(reason);
    var c = lock(id);
    revision(c, expected);
    if (c.maker() == null || c.maker().equals(admin.toString()))
      throw new ResponseStatusException(HttpStatus.CONFLICT, "DIFFERENT_REVIEWER_REQUIRED");
    if (approve && !c.status().equals("READY"))
      throw new ResponseStatusException(HttpStatus.CONFLICT, "EVIDENCE_NOT_CLEAR");
    int max = c.kind().equals("IDENTITY") ? 43200 : 60;
    if (validMinutes < 1 || validMinutes > max)
      throw new IllegalArgumentException("유효 시간은 분 단위이며 사건별 상한을 넘을 수 없습니다.");
    var subject = mapper.lockSubject(UUID.fromString(c.actorId()));
    if (subject.revision() != c.subjectRevision() || subject.status().equals("BLOCKED"))
      throw new ResponseStatusException(HttpStatus.CONFLICT, "SUBJECT_CHANGED");
    Instant until = Instant.now().plusSeconds(validMinutes * 60L);
    mapper.decision(id, admin, approve ? "APPROVED" : "REJECTED", until);
    if (c.kind().equals("IDENTITY"))
      mapper.subject(
          UUID.fromString(c.actorId()), approve ? "VERIFIED" : "BLOCKED", approve ? until : null);
    cases.audit(UUID.fromString(c.actorId()), id, admin, approve ? "APPROVED" : "REJECTED", reason);
  }

  @Transactional(timeout = 5)
  public void block(UUID admin, UUID actor, String reason) {
    permission(admin, "COMPLIANCE_BLOCK");
    reason(reason);
    if (!mapper.customer(actor)) throw new IllegalArgumentException("고객 주체가 필요합니다.");
    mapper.ensure(actor);
    mapper.lockSubject(actor);
    mapper.subject(actor, "BLOCKED", null);
    cases.audit(actor, null, admin, "SUBJECT_BLOCKED", reason);
  }

  @Transactional(timeout = 5)
  public void reopen(UUID admin, UUID actor, String reason) {
    permission(admin, "COMPLIANCE_BLOCK");
    reason(reason);
    if (!mapper.customer(actor)) throw new IllegalArgumentException("고객 주체가 필요합니다.");
    mapper.ensure(actor);
    mapper.lockSubject(actor);
    mapper.subject(actor, "UNVERIFIED", null);
    cases.audit(actor, null, admin, "REVERIFICATION_REQUIRED", reason);
  }

  @Transactional(timeout = 5)
  public ComplianceMapper.CaseRow detail(UUID admin, UUID id) {
    permission(admin, "COMPLIANCE_READ");
    var c = mapper.readCase(id);
    if (c == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "CASE_NOT_FOUND");
    cases.audit(UUID.fromString(c.actorId()), id, admin, "EVIDENCE_VIEWED", "모의 사건 상세 조회");
    return c;
  }

  public Map<String, Object> list(UUID admin, Instant from, Instant to, UUID after) {
    permission(admin, "COMPLIANCE_READ");
    if (from == null
        || to == null
        || !to.isAfter(from)
        || Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0)
      throw new IllegalArgumentException("조회 기간은 최대31일입니다.");
    if (after != null && mapper.actor(after) == null) throw new IllegalArgumentException("커서 오류");
    var rows = mapper.list(from, to, after);
    boolean next = rows.size() > 100;
    var items = rows.stream().limit(100).map(json::readTree).toList();
    return Map.of(
        "items",
        items,
        "hasNext",
        next,
        "nextCursor",
        next ? items.getLast().get("id").asString() : "");
  }

  @Transactional(timeout = 5)
  public Map<String, Object> history(UUID admin, UUID id, long after) {
    detail(admin, id);
    if (after < 0) throw new IllegalArgumentException("커서 오류");
    var rows = mapper.history(id, after);
    boolean next = rows.size() > 100;
    var items = rows.stream().limit(100).map(json::readTree).toList();
    return Map.of(
        "items",
        items,
        "hasNext",
        next,
        "nextCursor",
        next ? items.getLast().get("id").asLong() : 0);
  }
}
