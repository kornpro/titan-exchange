package com.titanexchange.outbox;

import com.titanexchange.logging.MdcScope;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.*;
import org.springframework.context.SmartLifecycle;

/** 실행 스레드 수만큼만 작업을 확보합니다. 별도 메모리 대기열은 없습니다. */
public class OutboxWorker implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(OutboxWorker.class);
  private final OutboxStore store;
  private final OutboxSender sender;
  private final int concurrency;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;

  public OutboxWorker(OutboxStore store, OutboxSender sender, int concurrency) {
    if (concurrency < 1 || concurrency > 8)
      throw new IllegalArgumentException("Outbox 작업자 수는 1~8입니다.");
    this.store = store;
    this.sender = sender;
    this.concurrency = concurrency;
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  @Override
  public synchronized void start() {
    if (running) return;
    if (threads.stream().anyMatch(Thread::isAlive))
      throw new IllegalStateException("이전 발송 작업자가 실행 중입니다.");
    threads.clear();
    running = true;
    for (int i = 0; i < concurrency; i++)
      threads.add(Thread.ofPlatform().name("outbox-" + i).start(this::loop));
  }

  private void loop() {
    while (running) {
      try {
        if (runOnce()) continue;
      } catch (RuntimeException error) {
        log.error("OUTBOX_WORKER_ERROR type={}", error.getClass().getSimpleName());
      }
      try {
        Thread.sleep(1000);
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  public boolean runOnce() {
    store.recoverOneExpired();
    OutboxStore.Claim claim = store.claim();
    if (claim == null) return false;
    try (MdcScope ignored = MdcScope.open(claim.trace())) {
      MDC.put("outbox.id", claim.job().id());
      MDC.put("retry.attempt", Integer.toString(claim.attempt()));
      log.info("OUTBOX_STARTED outbox_id={} attempt={}", claim.job().id(), claim.attempt());
      try {
        DeliveryResult result = sender.send(claim);
        boolean saved = store.finish(claim, result);
        log.info(
            "OUTBOX_FINISHED outcome={} http_status={} error_code={} status_saved={}",
            result.outcome(),
            result.httpStatus(),
            result.errorCode(),
            saved);
      } catch (RuntimeException error) {
        log.error("OUTBOX_RESULT_UNKNOWN type={}", error.getClass().getSimpleName());
        throw error; // 소유권 만료 복구가 UNKNOWN으로 기록하고 재시도를 결정합니다.
      }
    }
    return true;
  }

  @Override
  public synchronized void stop() {
    running = false;
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
    for (Thread thread : threads) {
      try {
        long remaining = deadline - System.nanoTime();
        if (remaining > 0) thread.join(java.time.Duration.ofNanos(remaining));
        if (thread.isAlive()) throw new IllegalStateException("발송 종료 미확인: 소유권 만료 후 복구합니다.");
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("발송 종료 대기 중단", error);
      }
    }
  }
}
