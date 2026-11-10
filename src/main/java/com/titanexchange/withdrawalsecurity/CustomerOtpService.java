package com.titanexchange.withdrawalsecurity;

import java.time.Instant;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** OTP 소비는 주소 변경의 롤백과 별개로 확정합니다. 실패 횟수도 롤백하지 않습니다. */
@Service
public class CustomerOtpService {
  public record Enrollment(String secret, Instant expiresAt) {
    @Override
    public String toString() {
      return "Enrollment[REDACTED]";
    }
  }

  public static final class Rejected extends ResponseStatusException {
    Rejected(HttpStatus status, String code) {
      super(status, code);
    }
  }

  private final WithdrawalSecurityMapper mapper;
  private final OtpSecretCipher cipher;

  public CustomerOtpService(WithdrawalSecurityMapper mapper, OtpSecretCipher cipher) {
    this.mapper = mapper;
    this.cipher = cipher;
  }

  public void active(UUID actor) {
    if (!cipher.enabled())
      throw new ResponseStatusException(
          HttpStatus.SERVICE_UNAVAILABLE, "WITHDRAWAL_SECURITY_DISABLED");
    if (!mapper.active(actor))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "CUSTOMER_NOT_ACTIVE");
  }

  @Transactional(timeout = 5)
  public Enrollment begin(UUID actor) {
    active(actor);
    mapper.ensureOwner(actor);
    mapper.lockOwner(actor);
    var old = mapper.lockOtp(actor);
    Instant now = Instant.now();
    if (old != null && old.confirmed())
      throw new ResponseStatusException(HttpStatus.CONFLICT, "OTP_ALREADY_ENABLED");
    if (old != null && old.createdAt().plusSeconds(60).isAfter(now))
      throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "OTP_SETUP_WAIT");
    String secret = Totp.newSecret();
    Instant expires = now.plusSeconds(600);
    mapper.enroll(actor, cipher.encrypt(actor, secret), expires);
    event(actor, null, "OTP_SETUP_STARTED");
    return new Enrollment(secret, expires);
  }

  @Transactional(
      propagation = Propagation.REQUIRES_NEW,
      timeout = 5,
      noRollbackFor = Rejected.class)
  public void verify(UUID actor, String code, boolean enrollment) {
    active(actor);
    var row = mapper.lockOtp(actor);
    Instant now = Instant.now();
    if (row == null
        || (enrollment ? row.confirmed() || !row.expiresAt().isAfter(now) : !row.confirmed()))
      throw new Rejected(HttpStatus.CONFLICT, "OTP_SETUP_REQUIRED_OR_CLOSED");
    boolean window = row.failureUntil() != null && row.failureUntil().isAfter(now);
    if (window && row.failures() >= 5)
      throw new Rejected(HttpStatus.TOO_MANY_REQUESTS, "OTP_RETRY_AFTER_LOCK");
    long step =
        Totp.match(
            cipher.decrypt(actor, row.encryptedSecret()),
            code,
            now.getEpochSecond() / 30,
            row.lastStep());
    if (step < 0) {
      int failures = window ? row.failures() + 1 : 1;
      mapper.failed(actor, failures, window ? row.failureUntil() : now.plusSeconds(900));
      event(actor, null, failures >= 5 ? "OTP_TEMPORARILY_LOCKED" : "OTP_REJECTED");
      throw new Rejected(HttpStatus.FORBIDDEN, "OTP_INVALID_OR_USED");
    }
    mapper.accepted(actor, step);
    event(actor, null, enrollment ? "OTP_ENABLED" : "OTP_VERIFIED");
  }

  void event(UUID actor, UUID address, String event) {
    mapper.event(actor, address, event, MDC.get("root_uuid"), MDC.get("uuid"));
  }
}
