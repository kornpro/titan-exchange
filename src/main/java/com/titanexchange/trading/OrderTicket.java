package com.titanexchange.trading;

import java.time.Duration;
import java.util.concurrent.*;

/** 대기 시간 초과는 접수 취소가 아닙니다. 내부 future를 노출하지 않아 거래 스레드에서 사용자 콜백이 실행되지 않습니다. */
public final class OrderTicket {
  private final CompletableFuture<OrderOutcome> result = new CompletableFuture<>();
  private final String uuid;

  OrderTicket(String uuid) {
    this.uuid = uuid;
  }

  public String uuid() {
    return uuid;
  }

  public boolean isDone() {
    return result.isDone();
  }

  public OrderOutcome await(Duration timeout)
      throws InterruptedException, ExecutionException, TimeoutException {
    return result.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
  }

  void succeed(OrderOutcome outcome) {
    result.complete(outcome);
  }

  void fail(Throwable error) {
    result.completeExceptionally(error);
  }
}
