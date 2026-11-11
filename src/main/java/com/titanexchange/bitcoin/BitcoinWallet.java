package com.titanexchange.bitcoin;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.withdrawal.*;
import java.util.List;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 서명본 저장 → 커밋 → 조회/전파. RPC 실패 시 고객 예약금을 풀지 않습니다. */
public class BitcoinWallet implements WalletGateway {
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(BitcoinWallet.class);
  private final BitcoinRpc rpc;
  private final BitcoinWithdrawalMapper mapper;
  private final WithdrawalTransferMapper withdrawals;
  private final TransactionTemplate transaction;
  private final JsonMapper json = JsonSupport.mapper();

  public BitcoinWallet(
      BitcoinRpc rpc,
      BitcoinWithdrawalMapper mapper,
      WithdrawalTransferMapper withdrawals,
      PlatformTransactionManager manager) {
    this.rpc = rpc;
    this.mapper = mapper;
    this.withdrawals = withdrawals;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(45);
  }

  @Override
  public Result send(WithdrawalTransferMapper.Row row) {
    BitcoinWithdrawalMapper.Signed signed;
    try {
      signed = prepare(row);
    } catch (BitcoinRpc.InvalidAddress invalid) {
      // 서명·전파 전에 노드가 주소 자체를 거절한 경우만 예약 해제가 가능합니다.
      return new Result(Outcome.REJECTED, null);
    }
    if (signed == null) return Result.unknown();
    log.info(
        "BITCOIN_WITHDRAWAL_SIGNED withdrawal_id={} transaction_id={}",
        row.id(),
        signed.transactionId());
    return deliver(row, signed);
  }

  /** 저장 완료 후 전파 전에 프로세스가 종료되어도 lookup으로 이어갈 수 있습니다. */
  public BitcoinWithdrawalMapper.Signed prepare(WithdrawalTransferMapper.Row row) {
    return transaction.execute(
        status -> {
          if (!mapper.acquire()) return null;
          var stored = mapper.find(row.id());
          if (stored != null) return stored;
          if (mapper.requiredConfirmations(row.id()) == null || !"RBTC".equals(row.asset()))
            throw new IllegalArgumentException("BITCOIN_WITHDRAWAL_REQUIRED");
          if (row.leaseOwner() == null || !withdrawals.owned(row.id(), row.leaseOwner()))
            return null;
          if (mapper.hasUnsettled()) return null;
          var signed = rpc.signPayment(row.address(), row.amount());
          var record =
              new BitcoinWithdrawalMapper.Signed(
                  row.id(),
                  row.transferKey(),
                  payload(row),
                  signed.transactionId(),
                  signed.rawTransaction(),
                  signed.miningFee());
          mapper.insert(record);
          return record;
        });
  }

  @Override
  public Result lookup(WithdrawalTransferMapper.Row row) {
    // 준비 중인 다른 작업자의 커밋과 경합하지 않도록 같은 DB 잠금을 사용합니다.
    return lookupStored(row);
  }

  private Result lookupStored(WithdrawalTransferMapper.Row row) {
    var stored =
        transaction.execute(
            status -> {
              if (!mapper.acquire()) throw new IllegalStateException("BITCOIN_WALLET_BUSY");
              return mapper.find(row.id());
            });
    if (stored == null) return new Result(Outcome.NOT_FOUND, null);
    return deliver(row, stored);
  }

  private Result deliver(WithdrawalTransferMapper.Row row, BitcoinWithdrawalMapper.Signed signed) {
    if (!signed.transferKey().equals(row.transferKey()) || !signed.payload().equals(payload(row)))
      return Result.unknown();
    Integer required = mapper.requiredConfirmations(row.id());
    if (required == null) return Result.unknown();
    Integer confirmations = rpc.withdrawalConfirmations(signed.transactionId());
    if (confirmations != null && confirmations < 0) return Result.unknown();
    if (confirmations != null && confirmations >= required)
      return new Result(Outcome.CONFIRMED, signed.transactionId());
    // mempool에서 사라졌어도 새 거래를 만들지 않고 저장된 서명본을 재전파합니다.
    if (confirmations == null || confirmations == 0) {
      rpc.broadcast(signed.rawTransaction(), signed.transactionId());
      log.info(
          "BITCOIN_WITHDRAWAL_BROADCAST withdrawal_id={} transaction_id={}",
          row.id(),
          signed.transactionId());
    }
    return new Result(Outcome.ACCEPTED, signed.transactionId());
  }

  private String payload(WithdrawalTransferMapper.Row row) {
    return json.writeValueAsString(
        List.of(
            "BITCOIN_REGTEST",
            row.asset(),
            row.address(),
            row.memo(),
            row.amount().stripTrailingZeros().toPlainString()));
  }
}
