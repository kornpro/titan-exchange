package com.titanexchange.trading;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** RBTC는 regtest, 나머지 자산은 SIM입니다. actorId는 인증 계층이 결정합니다. */
public record RequestWithdrawal(
    UUID actorId, String requestId, String asset, String address, String memo, BigDecimal amount)
    implements TradingRequest {
  public RequestWithdrawal {
    Objects.requireNonNull(actorId);
    if (requestId == null || requestId.isBlank() || requestId.length() > 128)
      throw new IllegalArgumentException("요청 키 오류");
    if (asset == null || !asset.matches("[A-Z0-9]{2,20}"))
      throw new IllegalArgumentException("자산 코드 오류");
    if (address == null
        || !(asset.equals("RBTC")
            ? address.matches("bcrt1[023456789acdefghjklmnpqrstuvwxyz]{8,87}")
            : address.matches("sim-[a-z0-9-]{1,100}")))
      throw new IllegalArgumentException("자산의 출금 주소 형식 오류");
    if (memo == null || memo.length() > 128 || (asset.equals("RBTC") && !memo.isEmpty()))
      throw new IllegalArgumentException("메모 길이 오류");
    if (amount == null || amount.signum() <= 0)
      throw new IllegalArgumentException("수령량은 양수여야 합니다.");
    amount = amount.stripTrailingZeros();
    if (amount.scale() > 18 || amount.precision() - (long) amount.scale() > 20)
      throw new IllegalArgumentException("금액 범위 오류");
  }
}
