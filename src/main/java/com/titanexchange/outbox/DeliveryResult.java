package com.titanexchange.outbox;

import com.titanexchange.common.DeliveryStatus;

/** UNKNOWN은 상대 서버에서 처리했을 가능성이 남아 있다는 뜻입니다. */
public record DeliveryResult(String outcome, boolean retry, Integer httpStatus, String errorCode) {
  public static DeliveryResult http(int status) {
    if (DeliveryStatus.fromHttp(status) == DeliveryStatus.SUCCESS)
      return new DeliveryResult("SUCCEEDED", false, status, null);
    boolean retry = DeliveryStatus.fromHttp(status).retryCandidate();
    return new DeliveryResult("FAILED", retry, status, "HTTP_" + status);
  }

  public static DeliveryResult unknown() {
    return new DeliveryResult("UNKNOWN", true, null, "TRANSPORT_UNKNOWN");
  }
}
