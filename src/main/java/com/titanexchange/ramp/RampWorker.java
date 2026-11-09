package com.titanexchange.ramp;

import com.titanexchange.logging.*;
import com.titanexchange.trading.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.context.SmartLifecycle;

/** 다음 상태 한 단계만 진행합니다. 외부 HTTP는 금융 큐/DB 트랜잭션 밖에서 실행합니다. */
public class RampWorker implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(RampWorker.class);
  private final TradingEngine engine;
  private final RampMapper mapper;
  private final RampGateway gateway;
  private final UUID actor;
  private final int count;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;

  public RampWorker(
      TradingEngine engine, RampMapper mapper, RampGateway gateway, UUID actor, int count) {
    if (count < 1 || count > 4) throw new IllegalArgumentException("Ramp 작업자는 1~4개입니다.");
    this.engine = engine;
    this.mapper = mapper;
    this.gateway = gateway;
    this.actor = actor;
    this.count = count;
  }

  public boolean runOnce() {
    var candidate = mapper.next();
    if (candidate == null) return false;
    try (var ignored =
        MdcScope.open(TraceContext.childOf(candidate.rootUuid(), candidate.parentUuid()))) {
      UUID id = candidate.id(), owner = UUID.randomUUID();
      MDC.put("ramp.id", id.toString());
      log.info("RAMP_STEP_STARTED phase={} status={}", candidate.phase(), candidate.status());
      if (candidate.status().equals("READY_TRADE")) {
        await(
            new RampTask.Decision(
                actor, "ramp-trade-" + owner, id, null, RampTask.Action.TRADE, "확인된 입금 교환"));
        return true;
      }
      if (await(new RampTask.Claim(actor, "ramp-claim-" + owner, id, owner)) == null) return true;
      var row = mapper.find(id);
      if (!owner.equals(row.owner())) return true;
      RampReply reply = gateway.lookup(row, row.phase());
      String provider =
          row.phase().equals("FUNDING") ? row.fundingProvider() : row.transferProvider();
      if (!row.terminal() && provider == null && "NOT_FOUND".equals(reply.status()))
        reply = gateway.submit(row, row.phase());
      RampReply funding = row.terminal() ? gateway.lookup(row, "FUNDING") : null;
      var result =
          await(new RampTask.Report(actor, "ramp-report-" + owner, id, owner, reply, funding));
      log.info("RAMP_STEP_FINISHED result_saved={}", result != null);
    }
    return true;
  }

  private OrderOutcome await(TradingRequest task) {
    try {
      return engine.submit(task).await(Duration.ofSeconds(5));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    } catch (ExecutionException | TimeoutException e) {
      log.warn("RAMP_STEP_UNKNOWN type={}", e.getClass().getSimpleName());
      return null;
    }
  }

  public boolean isRunning() {
    return running;
  }

  public synchronized void start() {
    if (running) return;
    if (threads.stream().anyMatch(Thread::isAlive))
      throw new IllegalStateException("이전 Ramp 작업자 종료 대기");
    threads.clear();
    running = true;
    for (int i = 0; i < count; i++)
      threads.add(
          Thread.ofVirtual()
              .name("ramp-" + i)
              .start(
                  () -> {
                    while (running && !Thread.currentThread().isInterrupted()) {
                      try {
                        if (runOnce()) continue;
                      } catch (RuntimeException e) {
                        log.warn("RAMP_WORKER_UNAVAILABLE type={}", e.getClass().getSimpleName());
                      }
                      try {
                        Thread.sleep(500);
                      } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                      }
                    }
                  }));
  }

  public synchronized void stop() {
    running = false;
    threads.forEach(Thread::interrupt);
    for (Thread thread : threads)
      try {
        thread.join(Duration.ofSeconds(10));
        if (thread.isAlive()) throw new IllegalStateException("Ramp 종료 미확인");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
  }
}
