package com.titanexchange.bitcoin;

import static com.titanexchange.bitcoin.BitcoinWalletCheck.Status.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BitcoinWalletCheckServiceTest {
  private final BitcoinRpc rpc = mock(BitcoinRpc.class);
  private final BitcoinWalletCheckMapper mapper = mock(BitcoinWalletCheckMapper.class);
  private final UUID account = UUID.randomUUID();
  private final String block = "a".repeat(64);

  private BitcoinWalletCheckMapper.Frame frame(boolean pending, boolean review) {
    return new BitcoinWalletCheckMapper.Frame(
        7, block, new BigDecimal("-0.25"), true, pending, review);
  }

  private BitcoinWalletCheckService service(String opening) {
    when(mapper.read(account)).thenReturn(frame(false, false));
    when(rpc.walletBalance())
        .thenReturn(
            new BitcoinRpc.WalletBalance(
                block, new BigDecimal("1"), BigDecimal.ZERO, BigDecimal.ZERO));
    when(rpc.currentTip()).thenReturn(block);
    return new BitcoinWalletCheckService(rpc, mapper, account.toString(), opening);
  }

  @Test
  void explicitBaselineIsRequiredAndNeverAutoMatchesDifference() {
    assertThat(service("").check().status()).isEqualTo(BASELINE_REQUIRED);
    assertThat(service("0.75").check().status()).isEqualTo(MATCH);
    var result = service("0.50").check();
    assertThat(result.status()).isEqualTo(MISMATCH);
    assertThat(result.difference()).isEqualByComparingTo("0.25");
  }

  @Test
  void processingAndReviewPreventMatchEvenWhenAmountsAgree() {
    var service = service("0.75");
    when(mapper.read(account)).thenReturn(frame(true, false));
    assertThat(service.check().status()).isEqualTo(IN_PROGRESS);
    when(mapper.read(account)).thenReturn(frame(false, true));
    assertThat(service.check().status()).isEqualTo(REVIEW_REQUIRED);
  }

  @Test
  void changedDatabaseOrNodeObservationDefersDecision() {
    var service = service("0.75");
    when(mapper.read(account))
        .thenReturn(
            frame(false, false),
            new BitcoinWalletCheckMapper.Frame(
                8, block, new BigDecimal("-0.25"), true, false, false));
    assertThat(service.check().status()).isEqualTo(IN_PROGRESS);
    when(mapper.read(account)).thenReturn(frame(false, false));
    when(rpc.currentTip()).thenReturn("b".repeat(64));
    assertThat(service.check().status()).isEqualTo(IN_PROGRESS);
  }

  @Test
  void collectionLagAndPendingNodeBalanceDeferDecision() {
    var service = service("0.75");
    when(mapper.read(account))
        .thenReturn(
            new BitcoinWalletCheckMapper.Frame(7, "", new BigDecimal("-0.25"), true, false, false));
    assertThat(service.check().status()).isEqualTo(IN_PROGRESS);
    when(mapper.read(account)).thenReturn(frame(false, false));
    when(rpc.walletBalance())
        .thenReturn(
            new BitcoinRpc.WalletBalance(
                block, new BigDecimal("0.9"), new BigDecimal("0.1"), BigDecimal.ZERO));
    assertThat(service.check().status()).isEqualTo(IN_PROGRESS);
  }

  @Test
  void unavailableIsNotMismatchAndInvalidBaselineIsRejected() {
    var service = service("0.75");
    when(rpc.walletBalance()).thenThrow(new IllegalStateException("unavailable"));
    assertThat(service.check().status()).isEqualTo(UNAVAILABLE);
    assertThatThrownBy(() -> new BitcoinWalletCheckService(rpc, mapper, account.toString(), "-1"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void newBaselineIsReadWithoutRestartAndChangeDuringObservationDefersDecision() {
    service("0.75"); // 노드·DB의 고정 관측값 준비
    var amount = new java.util.concurrent.atomic.AtomicReference<BigDecimal>();
    var checker = new BitcoinWalletCheckService(rpc, mapper, account.toString(), amount::get);
    assertThat(checker.check().status()).isEqualTo(BASELINE_REQUIRED);
    amount.set(new BigDecimal("0.75"));
    assertThat(checker.check().status()).isEqualTo(MATCH);
    var changed = new java.util.concurrent.atomic.AtomicInteger();
    var changing =
        new BitcoinWalletCheckService(
            rpc,
            mapper,
            account.toString(),
            () -> changed.getAndIncrement() == 0 ? new BigDecimal("0.75") : new BigDecimal("0.5"));
    assertThat(changing.check().status()).isEqualTo(IN_PROGRESS);
  }
}
