package com.titanexchange.common;

/** HTTP 결과의 기술적 분류입니다. 금융 처리의 성공이나 재송금 허가가 아닙니다. */
public enum DeliveryStatus {
  SUCCESS,
  TEMPORARY_FAILURE,
  PERMANENT_FAILURE,
  UNKNOWN;

  public static DeliveryStatus fromHttp(Integer status) {
    if (status == null) return UNKNOWN;
    if (status >= 200 && status < 300) return SUCCESS;
    if (status == 408 || status == 429 || status >= 500) return TEMPORARY_FAILURE;
    return PERMANENT_FAILURE;
  }

  public boolean retryCandidate() {
    return this == TEMPORARY_FAILURE || this == UNKNOWN;
  }
}
