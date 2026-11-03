package com.titanexchange.trading;

import java.util.concurrent.TimeUnit;

/** 엔진은 전달 방식과 무관하게 한 번에 한 명령만 꺼내 처리합니다. */
interface CommandQueue<T> {
  boolean offer(T command);

  T poll();

  T poll(long timeout, TimeUnit unit) throws InterruptedException;

  int size();

  static <T> CommandQueue<T> create(String type, int capacity) {
    return switch (type) {
      case "array" -> new ArrayCommandQueue<>(capacity);
      case "disruptor" -> new DisruptorCommandQueue<>(capacity);
      default -> throw new IllegalArgumentException("queue type must be array or disruptor");
    };
  }
}
