package com.titanexchange.trading;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

final class ArrayCommandQueue<T> implements CommandQueue<T> {
  private final ArrayBlockingQueue<T> queue;

  ArrayCommandQueue(int capacity) {
    queue = new ArrayBlockingQueue<>(capacity);
  }

  public boolean offer(T value) {
    return queue.offer(value);
  }

  public T poll() {
    return queue.poll();
  }

  public T poll(long timeout, TimeUnit unit) throws InterruptedException {
    return queue.poll(timeout, unit);
  }

  public int size() {
    return queue.size();
  }
}
