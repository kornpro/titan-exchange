package com.titanexchange.bitcoin;

import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 비교할 기준만 저장합니다. 노드의 돈이나 고객 잔고·원장은 수정하지 않습니다. */
public class BitcoinWalletOpeningService {
  public static class Conflict extends RuntimeException {}

  private final BitcoinWalletOpeningMapper mapper;
  private final TransactionTemplate transaction;
  private final String wallet;
  private final String account;
  private final BigDecimal configuredAmount;

  public BitcoinWalletOpeningService(
      BitcoinWalletOpeningMapper mapper,
      PlatformTransactionManager manager,
      String wallet,
      String account,
      String configuredAmount) {
    this.mapper = mapper;
    this.wallet = wallet;
    this.account = account.isBlank() ? null : UUID.fromString(account).toString();
    this.configuredAmount = configuredAmount.isBlank() ? null : parseAmount(configuredAmount);
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(5);
  }

  public boolean available() {
    return account != null;
  }

  public BitcoinWalletOpening current() {
    return available() ? mapper.current(wallet, account) : null;
  }

  public BigDecimal configuredAmount() {
    return configuredAmount;
  }

  public BigDecimal effectiveAmount() {
    var saved = current();
    return saved == null ? configuredAmount : saved.amount();
  }

  public List<BitcoinWalletOpening> history(Long before) {
    if (before != null && before <= 0) throw new IllegalArgumentException();
    return available() ? mapper.history(wallet, account, before) : List.of();
  }

  public BitcoinWalletOpening save(
      UUID admin,
      UUID request,
      long previousId,
      String amount,
      String evidence,
      String reason,
      boolean confirmed) {
    if (!available() || admin == null || request == null || previousId < 0 || !confirmed)
      throw new IllegalArgumentException("대상 설정과 근거 확인 표시가 필요합니다.");
    var value = parseAmount(amount);
    var evidenceText = requiredText(evidence, 2000);
    var reasonText = requiredText(reason, 1000);
    var parent = MdcScope.current();
    var trace = parent == null ? TraceContext.root() : parent.child();
    var candidate =
        new BitcoinWalletOpening(
            0,
            wallet,
            account,
            previousId,
            value,
            evidenceText,
            reasonText,
            admin.toString(),
            request.toString(),
            null,
            trace.rootUuid(),
            trace.uuid());
    try (var ignored = MdcScope.open(trace)) {
      var saved = transaction.execute(status -> saveLocked(candidate));
      LoggerFactory.getLogger(getClass())
          .info("BITCOIN_WALLET_OPENING_SAVED opening_id={} admin_id={}", saved.id(), admin);
      return saved;
    }
  }

  private BitcoinWalletOpening saveLocked(BitcoinWalletOpening candidate) {
    // 빈 상태의 최초 등록도 직렬화합니다. 잠금은 이 짧은 DB 트랜잭션 안에서만 유지합니다.
    mapper.lock();
    if (!mapper.canWrite(candidate.adminId()))
      throw new AccessDeniedException("BITCOIN_OPENING_WRITE");
    if (!mapper.validAccount(account)) throw new IllegalArgumentException("활성 청산 계정이 필요합니다.");
    var retried = mapper.request(candidate.adminId(), candidate.requestId());
    if (retried != null) {
      if (!sameRequest(retried, candidate)) throw new Conflict();
      return retried;
    }
    var current = mapper.current(wallet, account);
    long currentId = current == null ? 0 : current.id();
    if (currentId != candidate.previousId()) throw new Conflict();
    mapper.insert(candidate);
    return mapper.request(candidate.adminId(), candidate.requestId());
  }

  private boolean sameRequest(BitcoinWalletOpening saved, BitcoinWalletOpening candidate) {
    return saved.walletKey().equals(candidate.walletKey())
        && saved.clearingAccountId().equals(candidate.clearingAccountId())
        && saved.previousId() == candidate.previousId()
        && saved.amount().compareTo(candidate.amount()) == 0
        && saved.evidence().equals(candidate.evidence())
        && saved.reason().equals(candidate.reason());
  }

  public static BigDecimal parseAmount(String text) {
    if (text == null || !text.matches("[0-9]{1,20}(\\.[0-9]{1,8})?"))
      throw new IllegalArgumentException("금액은 0 이상, 정수 20자리·소수 8자리 이내로 입력하세요.");
    return new BigDecimal(text);
  }

  private String requiredText(String text, int maximum) {
    if (text == null || text.isBlank() || text.length() > maximum || text.indexOf(0) >= 0)
      throw new IllegalArgumentException("근거와 이유를 길이 제한 안에서 입력하세요.");
    return text.strip();
  }
}
