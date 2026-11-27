package com.titanexchange.common;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;

/** 실행 수명만 담당합니다. 한 번의 업무 처리와 재시도 판단은 runOnce에 남깁니다. */
public final class PollingWorkers {
  private final String name;
  private final int count;
  private final BooleanSupplier runOnce;
  private final Logger log;
  private final Duration idleDelay;
  private final Duration shutdownTimeout;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;

  public PollingWorkers(String name, int count, BooleanSupplier runOnce, Logger log) {
    this(name, count, runOnce, log, Duration.ofMillis(500), Duration.ofSeconds(10));
  }

  public PollingWorkers(String name, int count, BooleanSupplier runOnce, Logger log,
      Duration idleDelay, Duration shutdownTimeout) {
    if (count < 1 || count > 4) throw new IllegalArgumentException("작업자는 1~4개입니다.");
    if (name == null || name.isBlank()) throw new IllegalArgumentException("작업자 이름이 필요합니다.");
    requirePositive(idleDelay, "빈 작업 대기 시간");
    requirePositive(shutdownTimeout, "전체 작업자 종료 대기 시간");
    this.name = name;
    this.count = count;
    this.runOnce = Objects.requireNonNull(runOnce, "한 번의 업무 처리 함수가 필요합니다.");
    this.log = Objects.requireNonNull(log, "작업자 로거가 필요합니다.");
    this.idleDelay = idleDelay;
    this.shutdownTimeout = shutdownTimeout;
  }

  public boolean isRunning() {
    return running;
  }

  public synchronized void start() {
    if (running) return;
    if (threads.stream().anyMatch(Thread::isAlive)) throw new IllegalStateException("이전 작업자 종료 대기");
    threads.clear();
    running = true;
    for (int i = 0; i < count; i++)
      threads.add(Thread.ofVirtual().name(name + "-" + i).start(this::loop));
  }

  private void loop() {
    while (running && !Thread.currentThread().isInterrupted()) {
      try {
        if (runOnce.getAsBoolean()) continue;
      } catch (RuntimeException e) {
        log.warn("WORKER_UNAVAILABLE worker={} type={}", name, e.getClass().getSimpleName());
      }
      try {
        Thread.sleep(idleDelay);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  public synchronized void stop() {
    running = false;
    threads.forEach(Thread::interrupt);
    long started = System.nanoTime();
    for (Thread thread : threads) {
      try {
        long remaining = shutdownTimeout.toNanos() - (System.nanoTime() - started);
        if (remaining > 0) thread.join(Duration.ofNanos(remaining));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
      if (thread.isAlive()) throw new IllegalStateException("작업자 종료 미확인: " + name);
    }
  }

  private static void requirePositive(Duration value, String name) {
    if (value == null || value.isZero() || value.isNegative())
      throw new IllegalArgumentException(name + "은 양수여야 합니다.");
    try {
      value.toNanos();
    } catch (ArithmeticException error) {
      throw new IllegalArgumentException(name + "이 너무 큽니다.", error);
    }
  }
}
