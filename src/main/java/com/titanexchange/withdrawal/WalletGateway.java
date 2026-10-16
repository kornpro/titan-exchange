package com.titanexchange.withdrawal;

import java.util.Objects;

/** 공급자는 같은 transferKey/동일 본문의 전송을 한 번만 접수해야 합니다. */
public interface WalletGateway {
  enum Outcome {
    ACCEPTED,
    CONFIRMED,
    NOT_FOUND,
    REJECTED,
    UNKNOWN
  }

  record Result(Outcome outcome, String transactionId) {
    public Result {
      Objects.requireNonNull(outcome);
      if (transactionId != null && (transactionId.isBlank() || transactionId.length() > 256))
        throw new IllegalArgumentException("거래 ID 오류");
      if ((outcome == Outcome.ACCEPTED || outcome == Outcome.CONFIRMED) && transactionId == null)
        throw new IllegalArgumentException("거래 ID 필수");
    }

    public static Result unknown() {
      return new Result(Outcome.UNKNOWN, null);
    }
  }

  Result send(WithdrawalTransferMapper.Row row);

  Result lookup(WithdrawalTransferMapper.Row row);
}
