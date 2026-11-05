package com.titanexchange.trading;

import com.titanexchange.logging.*;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** 한 JVM의 인수 시도는 이 스레드 하나만 담당합니다. 담당자 결정은 PostgreSQL이 합니다. */
@Component
@ConditionalOnProperty(name = "titan.ha.enabled", havingValue = "true")
public class EngineFailoverCoordinator implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(EngineFailoverCoordinator.class);

  public enum Role {
    STOPPED,
    STANDBY,
    RECOVERING,
    ACTIVE,
    BACKOFF
  }

  private final TradingEngine engine;
  private final long intervalMillis;
  private volatile boolean running;
  private volatile Role role = Role.STOPPED;
  private volatile String lastFailure;
  private volatile long promotedAt;
  private final AtomicLong promotions = new AtomicLong();
  private Thread thread;
  private final Object wakeup = new Object();

  public EngineFailoverCoordinator(
      TradingEngine engine,
      @Value("${titan.ha.poll-millis:1000}") long intervalMillis,
      @Value("${titan.trading.engine-enabled:false}") boolean enabled) {
    if (!enabled) throw new IllegalArgumentException("HA 모드에는 거래 엔진 활성화가 필요합니다.");
    if (intervalMillis < 100 || intervalMillis > 10_000)
      throw new IllegalArgumentException("HA 재시도 간격은 100~10000ms입니다.");
    this.engine = engine;
    this.intervalMillis = intervalMillis;
  }

  public record Status(
      Role role,
      long promotions,
      long promotedAtEpochMillis,
      String lastFailure,
      TradingEngine.Ownership engine) {}

  public Status status() {
    return new Status(role, promotions.get(), promotedAt, lastFailure, engine.ownership());
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  @Override
  public int getPhase() {
    return engine.getPhase() + 1;
  }

  @Override
  public synchronized void start() {
    if (running) return;
    if (thread != null && thread.isAlive())
      throw new IllegalStateException("이전 인수 담당 스레드가 종료되지 않았습니다.");
    running = true;
    role = Role.STANDBY;
    thread = Thread.ofPlatform().name("titan-failover").start(this::run);
  }

  private void run() {
    long delay = intervalMillis;
    while (running) {
      try {
        if (engine.isRunning()) {
          role = Role.ACTIVE;
          delay = intervalMillis;
        } else {
          role = Role.RECOVERING;
          try (var ignored = MdcScope.open(TraceContext.root())) {
            if (engine.tryPromote()) {
              promotions.incrementAndGet();
              promotedAt = System.currentTimeMillis();
              lastFailure = null;
              role = Role.ACTIVE;
              delay = intervalMillis;
              log.info(
                  "ENGINE_HA_PROMOTED epoch={} sequence={}",
                  engine.ownership().epoch(),
                  engine.ownership().sequence());
            } else {
              role = Role.STANDBY;
              delay = intervalMillis;
            }
          }
        }
      } catch (RuntimeException error) {
        lastFailure = error.getClass().getSimpleName();
        role = Role.BACKOFF;
        delay = Math.min(30_000, delay * 2);
        log.warn("ENGINE_HA_RETRY type={} wait_ms={}", lastFailure, delay);
      }
      synchronized (wakeup) {
        try {
          if (running) wakeup.wait(delay);
        } catch (InterruptedException error) {
          Thread.currentThread().interrupt();
          break;
        }
      }
    }
  }

  @Override
  public void stop() {
    Thread previous;
    synchronized (this) {
      running = false;
      previous = thread;
    }
    synchronized (wakeup) {
      wakeup.notifyAll();
    }
    // DB 복구 도중 interrupt하지 않습니다. 종료 요청 뒤 루프가 재시작하지 않게 기다립니다.
    if (previous != null && previous != Thread.currentThread()) {
      try {
        previous.join(40_000);
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("HA 종료 대기 중단", error);
      }
      if (previous.isAlive()) throw new IllegalStateException("HA 인수 시도가 아직 종료되지 않았습니다.");
    }
    engine.stop();
    role = Role.STOPPED;
  }
}
