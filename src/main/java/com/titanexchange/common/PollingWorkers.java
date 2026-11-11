package com.titanexchange.common;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;

/** 실행 수명만 담당합니다. 한 번의 업무 처리와 재시도 판단은 runOnce에 남깁니다. */
public final class PollingWorkers {
  private final String name;
  private final int count;
  private final BooleanSupplier runOnce;
  private final Logger log;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;

  public PollingWorkers(String name, int count, BooleanSupplier runOnce, Logger log) {
    if (count < 1 || count > 4) throw new IllegalArgumentException("작업자는 1~4개입니다.");
    this.name = name;
    this.count = count;
    this.runOnce = runOnce;
    this.log = log;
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
        Thread.sleep(500);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  public synchronized void stop() {
    running = false;
    threads.forEach(Thread::interrupt);
    for (Thread thread : threads) {
      try {
        thread.join(Duration.ofSeconds(10));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
      if (thread.isAlive()) throw new IllegalStateException("작업자 종료 미확인: " + name);
    }
  }
}
