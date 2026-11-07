package com.titanexchange.partner;

import com.titanexchange.logging.MdcScope;
import java.time.Duration;
import java.util.*;
import org.slf4j.*;
import org.springframework.context.SmartLifecycle;

/** 제한된 수의 가상 스레드만 사용합니다. 쌓인 작업은 메모리가 아니라 DB에 남습니다. */
public class PartnerCallbackWorker implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(PartnerCallbackWorker.class);
  private final PartnerCallbackStore store;
  private final PartnerCallbackSender sender;
  private final int workers;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;

  public PartnerCallbackWorker(
      PartnerCallbackStore store, PartnerCallbackSender sender, int workers) {
    if (workers < 1 || workers > 8) throw new IllegalArgumentException("콜백 작업자는 1~8입니다.");
    this.store = store;
    this.sender = sender;
    this.workers = workers;
  }

  public boolean runOnce() {
    var claim = store.claim();
    if (claim == null) return false;
    try (var ignored = MdcScope.open(claim.trace())) {
      log.info(
          "PARTNER_CALLBACK_STARTED event_id={} attempt={}",
          claim.job().commandId(),
          claim.job().attempts() + 1);
      Integer http = null;
      try {
        http = sender.send(claim);
      } catch (RuntimeException error) {
        log.warn("PARTNER_CALLBACK_UNKNOWN type={}", error.getClass().getSimpleName());
      }
      boolean saved = store.finish(claim, http);
      log.info("PARTNER_CALLBACK_FINISHED http_status={} saved={}", http, saved);
    }
    return true;
  }

  private void loop() {
    while (running && !Thread.currentThread().isInterrupted()) {
      try {
        if (runOnce()) continue;
      } catch (RuntimeException error) {
        log.warn("PARTNER_CALLBACK_WORKER_ERROR type={}", error.getClass().getSimpleName());
      }
      try {
        Thread.sleep(500);
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  @Override
  public synchronized void start() {
    if (running) return;
    if (threads.stream().anyMatch(Thread::isAlive)) throw new IllegalStateException("이전 작업자 종료 대기");
    threads.clear();
    running = true;
    for (int i = 0; i < workers; i++)
      threads.add(Thread.ofVirtual().name("partner-callback-" + i).start(this::loop));
  }

  @Override
  public synchronized void stop() {
    running = false;
    for (Thread thread : threads) thread.interrupt();
    for (Thread thread : threads) {
      try {
        thread.join(Duration.ofSeconds(10));
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("콜백 종료 대기 중단", error);
      }
      if (thread.isAlive()) throw new IllegalStateException("콜백 종료 미확인");
    }
  }
}
