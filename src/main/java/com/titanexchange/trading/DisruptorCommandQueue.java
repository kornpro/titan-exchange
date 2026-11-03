package com.titanexchange.trading;

import com.lmax.disruptor.EventPoller;
import com.lmax.disruptor.InsufficientCapacityException;
import com.lmax.disruptor.RingBuffer;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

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
    // 게시가 끝난 뒤 깨웁니다. 확인과 잠들기 사이에 신호가 사라지지 않도록 같은 잠금을 씁니다.
    synchronized (this) {
      notifyAll();
    }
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

  public synchronized T poll(long timeout, TimeUnit unit) throws InterruptedException {
    long remaining = unit.toNanos(timeout);
    long started = System.nanoTime();
    while (true) {
      if (Thread.interrupted()) throw new InterruptedException();
      T value = poll();
      if (value != null || remaining <= 0) return value;
      // wait는 잠금을 놓고 쉽니다. 게시 알림·시간 만료·불필요한 깨어남 모두 다시 확인합니다.
      TimeUnit.NANOSECONDS.timedWait(this, remaining);
      remaining = unit.toNanos(timeout) - (System.nanoTime() - started);
    }
  }

  public int size() {
    return (int)
        Math.max(0, Math.min(ring.getBufferSize(), ring.getCursor() - poller.getSequence().get()));
  }
}
