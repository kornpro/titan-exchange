package com.titanexchange.withdrawalsecurity;

import com.titanexchange.trading.OrderRequestException;
import com.titanexchange.trading.RequestWithdrawal;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** 주소 관리와 금융 관문을 함께 둡니다. 출금 자체는 기존 금융 엔진이 처리합니다. */
@Service
public class WithdrawalAddressService {
  public record Input(
      String asset, String network, String address, String memo, String label, String otp) {
    @Override
    public String toString() {
      return "WithdrawalAddressInput[REDACTED]";
    }
  }

  private final WithdrawalSecurityMapper mapper;
  private final CustomerOtpService otp;
  private final OtpSecretCipher settings;
  private final TransactionTemplate changes;

  public WithdrawalAddressService(
      WithdrawalSecurityMapper mapper,
      CustomerOtpService otp,
      OtpSecretCipher settings,
      PlatformTransactionManager manager) {
    this.mapper = mapper;
    this.otp = otp;
    this.settings = settings;
    this.changes = new TransactionTemplate(manager);
    this.changes.setTimeout(5);
  }

  public boolean enabled() {
    return settings.enabled();
  }

  public boolean confirmed(UUID actor) {
    otp.active(actor);
    return mapper.confirmed(actor);
  }

  public List<WithdrawalSecurityMapper.Address> list(UUID actor) {
    otp.active(actor);
    return mapper.addresses(actor);
  }

  public UUID add(UUID actor, Input input) {
    otp.active(actor);
    // 기존 출금과 정확히 같은 주소/메모 형식을 사용합니다. 대소문자를 임의 변환하지 않습니다.
    new RequestWithdrawal(
        actor, "address-validation", input.asset(), input.address(), input.memo(), BigDecimal.ONE);
    if (input.label() == null || input.label().isBlank() || input.label().length() > 60)
      throw new IllegalArgumentException("주소 이름은 1~60자입니다.");
    var rule = mapper.rule(input.asset());
    if (rule == null || !rule.network().equals(input.network()))
      throw new IllegalArgumentException("활성 출금 네트워크를 확인하세요.");
    otp.verify(actor, input.otp(), false);
    // OTP 트랜잭션의 연결을 반환한 뒤 주소 변경을 시작합니다.
    return changes.execute(status -> register(actor, input));
  }

  private UUID register(UUID actor, Input input) {
    otp.active(actor);
    mapper.ensureOwner(actor);
    mapper.lockOwner(actor);
    if (mapper.allowed(actor, input.asset(), input.network(), input.address(), input.memo())
        != null)
      throw new ResponseStatusException(HttpStatus.CONFLICT, "ADDRESS_ALREADY_REGISTERED");
    if (mapper.addressCount(actor) >= 20)
      throw new ResponseStatusException(HttpStatus.CONFLICT, "ADDRESS_LIMIT_REACHED");
    UUID id = UUID.randomUUID();
    mapper.add(
        id,
        actor,
        input.asset(),
        input.network(),
        input.address(),
        input.memo(),
        input.label(),
        Instant.now().plusSeconds(settings.waitSeconds()));
    otp.event(actor, id, "ADDRESS_REGISTERED");
    return id;
  }

  public void revoke(UUID actor, UUID id, String code) {
    otp.active(actor);
    otp.verify(actor, code, false);
    changes.executeWithoutResult(status -> revokeAddress(actor, id));
  }

  private void revokeAddress(UUID actor, UUID id) {
    otp.active(actor);
    mapper.ensureOwner(actor);
    mapper.lockOwner(actor);
    if (mapper.revoke(actor, id) != 1)
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "ADDRESS_NOT_FOUND");
    otp.event(actor, id, "ADDRESS_REVOKED");
  }

  public Map<String, Object> events(UUID actor, long before) {
    otp.active(actor);
    if (before < 1) throw new IllegalArgumentException("알림 커서 오류");
    var rows = mapper.events(actor, before);
    var items = rows.stream().limit(100).toList();
    boolean next = rows.size() > 100;
    return Map.of("items", items, "hasNext", next, "nextCursor", next ? items.getLast().id() : 0L);
  }

  /** 호출자의 금융 트랜잭션이 확정될 때까지 주소 삭제와 순서를 맞춥니다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void requireAllowed(RequestWithdrawal request) {
    if (!settings.enabled()) return;
    String network = request.asset().equals("RBTC") ? "BITCOIN_REGTEST" : "SIM";
    var address =
        mapper.allowed(
            request.actorId(), request.asset(), network, request.address(), request.memo());
    if (address == null) throw new OrderRequestException("WITHDRAWAL_ADDRESS_NOT_ALLOWED");
    if (address.availableAt().isAfter(Instant.now()))
      throw new OrderRequestException("WITHDRAWAL_ADDRESS_WAITING");
    otp.event(request.actorId(), UUID.fromString(address.id()), "ADDRESS_CHECK_PASSED");
  }
}
