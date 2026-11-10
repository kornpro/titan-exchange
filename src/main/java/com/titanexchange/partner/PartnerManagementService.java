package com.titanexchange.partner;

import com.titanexchange.compliance.ComplianceGate;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** 설정 변경과 감사 기록은 한 트랜잭션입니다. 자금은 이 관리 기능에서 만들지 않습니다. */
@Service
public class PartnerManagementService {
  public record Created(UUID partnerId, UUID actorId, UUID accountId) {}

  public record Issued(UUID keyId, String token, Instant validUntil) {}

  private final ComplianceGate compliance;
  private final PartnerMapper mapper;
  private final PartnerCallbackKeys callbacks;

  public PartnerManagementService(
      PartnerMapper mapper, PartnerCallbackKeys callbacks, ComplianceGate compliance) {
    this.compliance = compliance;
    this.mapper = mapper;
    this.callbacks = callbacks;
  }

  private void authorize(UUID admin, String reason) {
    if (!mapper.canManage(admin))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "PARTNER_MANAGE_REQUIRED");
    if (reason == null || reason.isBlank() || reason.length() > 300)
      throw new IllegalArgumentException("변경 사유는 1~300자입니다.");
  }

  private UUID lock(UUID id) {
    String actor = mapper.lockPartner(id);
    if (actor == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "PARTNER_NOT_FOUND");
    return UUID.fromString(actor);
  }

  @Transactional
  public Created create(UUID admin, String code, int limit, String url, String key, String reason) {
    authorize(admin, reason);
    if (code == null || !code.matches("[a-z0-9-]{3,40}") || limit < 1 || limit > 10000)
      throw new IllegalArgumentException("파트너 코드와 분당 한도를 확인하세요.");
    callbacks.endpoint(url);
    callbacks.key(key);
    UUID partner = UUID.randomUUID(), actor = UUID.randomUUID(), account = UUID.randomUUID();
    mapper.principal(actor, code);
    mapper.account(account, actor);
    mapper.insertPartner(partner, code, actor, limit, url, key);
    mapper.audit(partner, admin, "CREATE", reason);
    return new Created(partner, actor, account);
  }

  @Transactional
  public Issued issue(
      UUID admin, UUID partner, boolean read, boolean write, int days, String reason) {
    return issue(admin, partner, read, write, false, days, reason);
  }

  @Transactional
  public Issued issue(
      UUID admin,
      UUID partner,
      boolean read,
      boolean write,
      boolean settle,
      int days,
      String reason) {
    return issue(admin, partner, read, write, settle, false, days, reason);
  }

  @Transactional
  public Issued issue(
      UUID admin,
      UUID partner,
      boolean read,
      boolean write,
      boolean settle,
      boolean ramp,
      int days,
      String reason) {
    authorize(admin, reason);
    if (settle && !mapper.canIssueSettlement(admin))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "SETTLEMENT_MANAGE_REQUIRED");
    if (ramp && !mapper.canIssueRamp(admin))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "RAMP_MANAGE_REQUIRED");
    UUID actor = lock(partner);
    if (write || settle || ramp)
      compliance.identity(actor, "key-issue", ComplianceGate.digest(actor.toString()));
    if ((!read && !write && !settle && !ramp) || days < 1 || days > 90)
      throw new IllegalArgumentException("권한과 1~90일 유효기간이 필요합니다.");
    byte[] secret = new byte[32];
    new SecureRandom().nextBytes(secret);
    UUID id = UUID.randomUUID();
    String token = id + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    Instant until = Instant.now().plusSeconds(days * 86400L);
    mapper.insertKey(id, partner, PartnerApiFilter.hash(token), read, write, until);
    mapper.settlementScope(id, settle);
    mapper.rampScope(id, ramp);
    mapper.audit(partner, admin, "ISSUE_KEY", reason);
    return new Issued(id, token, until);
  }

  @Transactional
  public void revoke(UUID admin, UUID partner, UUID key, String reason) {
    authorize(admin, reason);
    lock(partner);
    if (mapper.revoke(partner, key) != 1)
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "KEY_NOT_FOUND");
    mapper.audit(partner, admin, "REVOKE_KEY", reason);
  }

  @Transactional
  public void enabled(UUID admin, UUID partner, boolean enabled, String reason) {
    authorize(admin, reason);
    UUID actor = lock(partner);
    mapper.actorEnabled(actor, enabled);
    mapper.enabled(partner, enabled);
    mapper.audit(partner, admin, enabled ? "ENABLE" : "DISABLE", reason);
  }

  @Transactional
  public void rotateCallback(UUID admin, UUID partner, String key, String reason) {
    authorize(admin, reason);
    lock(partner);
    callbacks.key(key);
    mapper.callbackKey(partner, key);
    mapper.audit(partner, admin, "ROTATE_CALLBACK", reason);
  }

  @Transactional
  public void retry(UUID admin, UUID partner, UUID command, String reason) {
    authorize(admin, reason);
    lock(partner);
    if (mapper.retry(partner, command) != 1)
      throw new ResponseStatusException(HttpStatus.CONFLICT, "FAILED_DELIVERY_REQUIRED");
    mapper.audit(partner, admin, "RETRY_CALLBACK", reason);
  }
}
