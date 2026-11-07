package com.titanexchange.settlement;

/** 누적 지급액입니다. 부분 지급 응답을 더하지 않고 이전 누적값과의 차이만 반영합니다. */
public record SettlementReply(
    String settlementId,
    String asset,
    String beneficiary,
    String amount,
    String fee,
    String status,
    String paid,
    String chargedFee,
    String providerId,
    String completedAt) {
  public static SettlementReply unknown() {
    return new SettlementReply(null, null, null, null, null, "UNKNOWN", null, null, null, null);
  }
}
