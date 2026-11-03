package com.titanexchange.trading;

import com.lmax.disruptor.EventPoller;
import com.lmax.disruptor.InsufficientCapacityException;
import com.lmax.disruptor.RingBuffer;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** RingBuffer의 슬롯을 재사용하되 명령 자체는 불변 참조로 거래 스레드에 넘깁니다. */
final class DisruptorCommandQueue<T> implements CommandQueue<T> {
  private static final class Slot<T> {
    T value;
  }

  private final RingBuffer<Slot<T>> ring;
  private final EventPoller<Slot<T>> poller;
  private T taken;
  private final EventPoller.Handler<Slot<T>> takeOne =
      (slot, sequence, endOfBatch) -> {
        taken = slot.value;
        slot.value = null; // 오래된 요청·티켓 참조를 슬롯에 남기지 않습니다.
        return false;
      };

  DisruptorCommandQueue(int capacity) {
    if (capacity < 1 || Integer.bitCount(capacity) != 1)
      throw new IllegalArgumentException("disruptor capacity must be a positive power of two");
    ring = RingBuffer.createMultiProducer(Slot<T>::new, capacity);
    poller = ring.newPoller();
    ring.addGatingSequences(poller.getSequence());
  }

  public boolean offer(T value) {
    Objects.requireNonNull(value);
    final long sequence;
    try {
      sequence = ring.tryNext();
    } catch (InsufficientCapacityException full) {
      return false;
    }
    ring.get(sequence).value = value;
    ring.publish(sequence);
    return true;
  }

  // 거래 스레드의 수신과 종료 스레드의 대기 요청 비우기가 같은 poller를 동시에 쓰지 않게 합니다.
  public synchronized T poll() {
    try {
      poller.poll(takeOne);
      T result = taken;
      taken = null;
      return result;
    } catch (Exception error) {
      throw new IllegalStateException("DISRUPTOR_POLL_FAILED", error);
    }
  }

  public T poll(long timeout, TimeUnit unit) throws InterruptedException {
    long remaining = unit.toNanos(timeout);
    long started = System.nanoTime();
    while (true) {
      if (Thread.interrupted()) throw new InterruptedException();
      T value = poll();
      if (value != null || remaining <= 0) return value;
      // 초기 구현은 빈 큐를 계속 돌며 CPU를 쓰지 않습니다. 대기 전략 비교는 후속입니다.
      LockSupport.parkNanos(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(1)));
      remaining = unit.toNanos(timeout) - (System.nanoTime() - started);
    }
  }

  public int size() {
    return (int)
        Math.max(0, Math.min(ring.getBufferSize(), ring.getCursor() - poller.getSequence().get()));
  }
}
