package com.titanexchange.ramp;

/** amount는 계약 금액, settled는 누적 확인 금액입니다. 숫자는 문자열로 전달합니다. */
public record RampReply(
    String rampId,
    String phase,
    String asset,
    String amount,
    String beneficiary,
    String status,
    String settled,
    String providerId,
    String completedAt) {
  public static RampReply unknown() {
    return new RampReply(null, null, null, null, null, "UNKNOWN", null, null, null);
  }
}
