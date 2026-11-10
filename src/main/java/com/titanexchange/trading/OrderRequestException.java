package com.titanexchange.trading;

/** DB나 메모리 오류와 구분하는 요청 거절. 다음 큐 작업은 계속 처리할 수 있습니다. */
public final class OrderRequestException extends IllegalArgumentException {
  public OrderRequestException(String message) {
    super(message);
  }
}
