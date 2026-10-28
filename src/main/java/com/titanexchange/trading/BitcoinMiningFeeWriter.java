package com.titanexchange.trading;

import com.titanexchange.bitcoin.BitcoinWithdrawalMapper;
import com.titanexchange.withdrawal.WithdrawalTransferMapper;
import java.util.List;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 출금 확정과 같은 트랜잭션에서 채굴 비용을 기록합니다. 고객 잔고는 변경하지 않습니다. */
@Component
public class BitcoinMiningFeeWriter {
  private final BitcoinWithdrawalMapper mapper;
  private final LedgerWriter ledger;
  private final String expenseAccount;

  public BitcoinMiningFeeWriter(
      BitcoinWithdrawalMapper mapper,
      LedgerWriter ledger,
      @Value("${titan.bitcoin.expense-account-id:}") String expenseAccount) {
    this.mapper = mapper;
    this.ledger = ledger;
    this.expenseAccount = expenseAccount;
  }

  public void validateConfiguration() {
    if (expenseAccount.isBlank() || !mapper.expenseAccount(UUID.fromString(expenseAccount)))
      throw new IllegalStateException("활성 NETWORK_FEE_EXPENSE 계정이 필요합니다.");
  }

  public void post(
      WithdrawalTransferMapper.Row withdrawal,
      String transactionId,
      TradingRows.Command command,
      UUID clearingAccount) {
    if (!"RBTC".equals(withdrawal.asset())) return;
    validateConfiguration();
    var fee = mapper.miningFee(withdrawal.id());
    if (mapper.requiredConfirmations(withdrawal.id()) == null
        || fee == null
        || !fee.transactionId().equals(transactionId)
        || !fee.transferKey().equals(withdrawal.transferKey())
        || fee.commandId() != null) throw new IllegalStateException("출금 서명본과 비용 정산 연결을 확인하세요.");
    UUID expense = UUID.fromString(expenseAccount);
    ledger.post(
        command,
        2,
        "BITCOIN_MINING_FEE",
        null,
        null,
        List.of(
            new LedgerWriter.Entry(
                expense, "RBTC", LedgerWriter.Bucket.AVAILABLE, fee.amount().negate()),
            new LedgerWriter.Entry(
                clearingAccount, "RBTC", LedgerWriter.Bucket.AVAILABLE, fee.amount())));
    if (mapper.recordFee(withdrawal.id(), command.id(), expense) != 1)
      throw new IllegalStateException("채굴 비용 연결 저장 실패");
    LoggerFactory.getLogger(BitcoinMiningFeeWriter.class)
        .info(
            "BITCOIN_MINING_FEE_POSTED withdrawal_id={} transaction_id={} amount={}",
            withdrawal.id(),
            transactionId,
            fee.amount());
  }
}
