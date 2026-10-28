package com.titanexchange.trading;

import com.titanexchange.withdrawal.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 외부 호출은 하지 않습니다. 거래 큐의 트랜잭션 안에서 시도·결과·원장을 저장합니다. */
@Component
public class WithdrawalTransferProcessor {
  private final WithdrawalTransferMapper transfers;
  private final WithdrawalMapper withdrawals;
  private final DepositMapper identities;
  private final TradingMapper trading;
  private final LedgerWriter ledger;
  private final BitcoinMiningFeeWriter miningFees;
  private final String clearing;
  private final String fee;

  public WithdrawalTransferProcessor(
      WithdrawalTransferMapper transfers,
      WithdrawalMapper withdrawals,
      DepositMapper identities,
      TradingMapper trading,
      LedgerWriter ledger,
      BitcoinMiningFeeWriter miningFees,
      @Value("${titan.transfers.clearing-account-id:}") String clearing,
      @Value("${titan.trading.fee-account-id:}") String fee) {
    this.transfers = transfers;
    this.withdrawals = withdrawals;
    this.identities = identities;
    this.trading = trading;
    this.ledger = ledger;
    this.miningFees = miningFees;
    this.clearing = clearing;
    this.fee = fee;
  }

  record Result(UUID id, String status, String code, boolean succeeded) {}

  void authorize(UUID actor) {
    if (!identities.systemActor(actor)) throw new OrderRequestException("SYSTEM_ACTOR_REQUIRED");
  }

  Result claim(ClaimWithdrawal request, TradingRows.Command command) {
    var row = transfers.lock(request.withdrawalId());
    if (row == null) return new Result(request.withdrawalId(), null, "WITHDRAWAL_NOT_FOUND", false);
    if (!transfers.due(row.id())
        || (row.status().equals("APPROVED") && !transfers.sendEnabled(row.id())))
      return new Result(row.id(), row.status(), "WITHDRAWAL_NOT_READY", false);
    // 만료된 전송 시도는 성공 여부를 모르므로 반드시 조회부터 시작합니다.
    String operation = row.status().equals("APPROVED") ? "SEND" : "LOOKUP";
    transfers.expire(row.id());
    if (transfers.claim(row.id(), request.attemptId(), command.id()) != 1)
      throw new IllegalStateException("출금 소유권 확보 실패");
    var claimed = transfers.find(row.id());
    transfers.insertAttempt(
        claimed, request.attemptId(), operation, command.rootUuid(), command.executionUuid());
    withdrawals.event(row.id(), command, row.status(), claimed.status());
    return new Result(row.id(), claimed.status(), "WITHDRAWAL_CLAIMED", true);
  }

  Result report(ReportWithdrawal request, TradingRows.Command command) {
    var row = transfers.lock(request.withdrawalId());
    if (row == null) return new Result(request.withdrawalId(), null, "WITHDRAWAL_NOT_FOUND", false);
    if (!transfers.owned(row.id(), request.attemptId()))
      return new Result(row.id(), row.status(), "WITHDRAWAL_STALE_ATTEMPT", false);
    var result = request.result();
    String operation = transfers.operation(request.attemptId());
    // 이미 알려진 거래 ID와 다른 응답, 전송 요청의 NOT_FOUND는 믿지 않습니다.
    if ((row.providerId() != null
            && (result.outcome() == WalletGateway.Outcome.REJECTED
                || result.outcome() == WalletGateway.Outcome.NOT_FOUND
                || !row.providerId().equals(result.transactionId())))
        || (operation.equals("SEND") && result.outcome() == WalletGateway.Outcome.NOT_FOUND))
      result = WalletGateway.Result.unknown();
    String target =
        switch (result.outcome()) {
          case ACCEPTED -> "BROADCAST";
          case CONFIRMED -> "CONFIRMED";
          case REJECTED -> "FAILED";
          case NOT_FOUND -> "APPROVED";
          case UNKNOWN -> "UNKNOWN";
        };
    String provider = result.transactionId() == null ? row.providerId() : result.transactionId();
    if (target.equals("CONFIRMED")) {
      settle(row, command);
      miningFees.post(row, provider, command, UUID.fromString(clearing));
    }
    if (target.equals("FAILED")) release(row, command);
    boolean terminal = target.equals("CONFIRMED") || target.equals("FAILED");
    if (transfers.finish(row.id(), request.attemptId(), target, provider, terminal, command.id())
        != 1) throw new IllegalStateException("출금 결과 소유권 만료");
    if (transfers.finishAttempt(request.attemptId(), result) != 1)
      throw new IllegalStateException("출금 시도 결과 저장 실패");
    withdrawals.event(row.id(), command, row.status(), target);
    return new Result(row.id(), target, "WITHDRAWAL_" + target, true);
  }

  private void settle(WithdrawalTransferMapper.Row row, TradingRows.Command command) {
    UUID clearingId = UUID.fromString(clearing), feeId = UUID.fromString(fee);
    if (!identities.clearingAccount(clearingId) || !trading.isFeeAccount(feeId))
      throw new IllegalStateException("활성 청산·수수료 계정이 필요합니다.");
    ledger.post(
        command,
        1,
        "WITHDRAWAL_SETTLE",
        null,
        null,
        List.of(
            new LedgerWriter.Entry(
                row.accountId(),
                row.asset(),
                LedgerWriter.Bucket.RESERVED,
                row.amount().add(row.fee()).negate()),
            new LedgerWriter.Entry(
                clearingId, row.asset(), LedgerWriter.Bucket.AVAILABLE, row.amount()),
            new LedgerWriter.Entry(feeId, row.asset(), LedgerWriter.Bucket.AVAILABLE, row.fee())));
  }

  private void release(WithdrawalTransferMapper.Row row, TradingRows.Command command) {
    var total = row.amount().add(row.fee());
    ledger.post(
        command,
        1,
        "WITHDRAWAL_RELEASE",
        null,
        null,
        List.of(
            new LedgerWriter.Entry(
                row.accountId(), row.asset(), LedgerWriter.Bucket.RESERVED, total.negate()),
            new LedgerWriter.Entry(
                row.accountId(), row.asset(), LedgerWriter.Bucket.AVAILABLE, total)));
  }
}
