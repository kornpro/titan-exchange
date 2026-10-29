package com.titanexchange.bitcoin;

import static com.titanexchange.bitcoin.BitcoinWalletCheck.Status.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.LoggerFactory;

/** 노드와 DB를 각각 두 번 읽고, 변한 값이나 처리 시차가 있으면 일치 판정을 보류합니다. */
public class BitcoinWalletCheckService {
  private final BitcoinRpc rpc;
  private final BitcoinWalletCheckMapper mapper;
  private final UUID clearingAccount;
  private final java.util.function.Supplier<BigDecimal> openingSource;

  public BitcoinWalletCheckService(
      BitcoinRpc rpc, BitcoinWalletCheckMapper mapper, String clearingAccount, String opening) {
    this(rpc, mapper, clearingAccount, fixedOpening(opening));
  }

  public BitcoinWalletCheckService(
      BitcoinRpc rpc,
      BitcoinWalletCheckMapper mapper,
      String clearingAccount,
      java.util.function.Supplier<BigDecimal> openingSource) {
    this.rpc = rpc;
    this.mapper = mapper;
    this.clearingAccount = clearingAccount.isBlank() ? null : UUID.fromString(clearingAccount);
    this.openingSource = openingSource;
  }

  private static java.util.function.Supplier<BigDecimal> fixedOpening(String value) {
    BigDecimal amount = value.isBlank() ? null : BitcoinWalletOpeningService.parseAmount(value);
    return () -> amount;
  }

  public BitcoinWalletCheck check() {
    BitcoinWalletCheck result;
    try {
      result = inspect(openingSource.get());
    } catch (RuntimeException error) {
      LoggerFactory.getLogger(getClass())
          .warn("BITCOIN_WALLET_CHECK_UNAVAILABLE type={}", error.getClass().getSimpleName());
      result = result(UNAVAILABLE, "노드·DB 연결과 설정을 확인하세요. 일치 여부를 판단하지 않았습니다.", null, null, null);
    }
    LoggerFactory.getLogger(getClass())
        .info("BITCOIN_WALLET_CHECK_FINISHED status={}", result.status());
    return result;
  }

  private BitcoinWalletCheck inspect(BigDecimal opening) {
    if (clearingAccount == null)
      return result(UNAVAILABLE, "청산 계정 설정이 필요합니다.", null, null, opening);
    var before = mapper.read(clearingAccount);
    var first = rpc.walletBalance();
    var second = rpc.walletBalance();
    String tip = rpc.currentTip();
    var after = mapper.read(clearingAccount);
    if (before == null || after == null || !after.configured())
      return result(UNAVAILABLE, "활성 청산 계정과 처리 위치가 필요합니다.", second, after, opening);
    if (!before.equals(after) || !first.equals(second) || !second.block().equals(tip))
      return result(
          IN_PROGRESS, "관측 중 값이 바뀌었거나 지갑이 최신 블록을 처리 중입니다. 다시 조회하세요.", second, after, opening);
    if (!java.util.Objects.equals(opening, openingSource.get()))
      return result(IN_PROGRESS, "확인하는 동안 시작 자금 설정이 바뀌었습니다. 다시 조회하세요.", second, after, opening);
    if (after.review())
      return result(REVIEW_REQUIRED, "보류 입금·체인 재구성·비용 원장 연결을 점검하세요.", second, after, opening);
    if (after.pending() || second.pending().signum() != 0 || !after.scanBlock().equals(tip))
      return result(
          IN_PROGRESS, "입출금 확정이나 수집·정산이 진행 중입니다. 차액을 확정 오류로 판단하지 않습니다.", second, after, opening);
    if (opening == null)
      return result(
          BASELINE_REQUIRED,
          "원장 밖 초기 자금·채굴 보상 근거를 확인하고 기준액을 설정하세요. 현재 차액을 자동 채택하지 않습니다.",
          second,
          after,
          opening);
    BigDecimal expected = opening.subtract(after.clearing());
    boolean matched = second.total().compareTo(expected) == 0;
    return result(
        matched ? MATCH : MISMATCH,
        matched ? "관측 시점의 지갑 총액과 내부 청산 잔고가 일치합니다." : "차액이 있습니다. 초기 자금·수동 전송·미수집 입금·원장을 조사하세요.",
        second,
        after,
        opening);
  }

  private BitcoinWalletCheck result(
      BitcoinWalletCheck.Status status,
      String message,
      BitcoinRpc.WalletBalance wallet,
      BitcoinWalletCheckMapper.Frame frame,
      BigDecimal opening) {
    BigDecimal clearing = frame == null ? null : frame.clearing();
    BigDecimal expected = opening == null || clearing == null ? null : opening.subtract(clearing);
    BigDecimal difference =
        wallet == null || expected == null ? null : wallet.total().subtract(expected);
    return new BitcoinWalletCheck(
        status, Instant.now(), message, wallet, opening, clearing, expected, difference);
  }
}
