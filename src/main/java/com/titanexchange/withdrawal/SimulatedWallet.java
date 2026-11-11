package com.titanexchange.withdrawal;

import com.titanexchange.common.JsonSupport;
import java.util.List;
import java.util.UUID;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 모의 공급자의 독립 커밋입니다. 접수 3초 후의 확정은 실습 규칙이며 블록체인 확인이 아닙니다. */
public class SimulatedWallet implements WalletGateway {
  private final SimulatedWalletMapper mapper;
  private final TransactionTemplate transaction;
  private final JsonMapper json = JsonSupport.mapper();

  public SimulatedWallet(SimulatedWalletMapper mapper, PlatformTransactionManager manager) {
    this.mapper = mapper;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(5);
  }

  @Override
  public Result send(WithdrawalTransferMapper.Row row) {
    return transaction.execute(
        status -> {
          String payload = payload(row);
          mapper.insert(row.transferKey(), payload, "sim-" + UUID.randomUUID());
          return result(mapper.find(row.transferKey()), payload);
        });
  }

  @Override
  public Result lookup(WithdrawalTransferMapper.Row row) {
    return transaction.execute(status -> result(mapper.find(row.transferKey()), payload(row)));
  }

  private String payload(WithdrawalTransferMapper.Row row) {
    return json.writeValueAsString(
        List.of(
            "SIM",
            row.asset(),
            row.address(),
            row.memo(),
            row.amount().stripTrailingZeros().toPlainString()));
  }

  private Result result(SimulatedWalletMapper.Row stored, String payload) {
    if (stored == null) return new Result(Outcome.NOT_FOUND, null);
    // 다른 본문을 같은 키로 보내면 성공이나 거절로 단정하지 않고 조사를 위해 예약을 유지합니다.
    if (!stored.payload().equals(payload)) return Result.unknown();
    return new Result(
        stored.confirmed() ? Outcome.CONFIRMED : Outcome.ACCEPTED, stored.transactionId());
  }
}
