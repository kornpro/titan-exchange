package com.titanexchange.settlement;

import com.titanexchange.logging.*;
import com.titanexchange.trading.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.context.SmartLifecycle;

/** 하나의 작업자는 하나의 HTTP 호출만 기다립니다. 외부 지연은 거래 큐를 점유하지 않습니다. */
public class SettlementWorker implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(SettlementWorker.class);
  private final TradingEngine engine;
  private final SettlementMapper mapper;
  private final SettlementGateway gateway;
  private final UUID actor;
  private final int count;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;

  public SettlementWorker(
      TradingEngine engine,
      SettlementMapper mapper,
      SettlementGateway gateway,
      UUID actor,
      int count) {
    if (count < 1 || count > 4) throw new IllegalArgumentException("정산 작업자는 1~4개입니다.");
    this.engine = engine;
    this.mapper = mapper;
    this.gateway = gateway;
    this.actor = actor;
    this.count = count;
  }

  public boolean runOnce() {
    var candidate = mapper.next();
    if (candidate == null) return false;
    var trace =
        TraceContext.childOf(
            UUID.fromString(candidate.rootUuid()), UUID.fromString(candidate.parentUuid()));
    try (var ignored = MdcScope.open(trace)) {
      UUID id = UUID.fromString(candidate.id()), owner = UUID.randomUUID();
      MDC.put("settlement.id", id.toString());
      log.info("SETTLEMENT_TRANSFER_STARTED owner={}", owner);
      var claim = await(new SettlementTask.Claim(actor, "settle-claim-" + owner, id, owner));
      if (claim == null) return true;
      var row = mapper.find(id);
      if (!owner.toString().equals(row.owner())) return true;
      SettlementReply reply;
      try {
        reply = gateway.lookup(row);
        if ("NOT_FOUND".equals(reply.status())
            && row.providerId() == null
            && row.paid().signum() == 0
            && !Set.of("CONFIRMED", "REJECTED").contains(row.status())
            && row.canSend()
            && Instant.now().isBefore(row.submitBefore())) reply = gateway.submit(row);
      } catch (RuntimeException error) {
        reply = SettlementReply.unknown();
      }
      var saved =
          await(new SettlementTask.Report(actor, "settle-report-" + owner, id, owner, reply));
      log.info("SETTLEMENT_TRANSFER_FINISHED result_saved={}", saved != null);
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
      log.warn("SETTLEMENT_RESULT_UNKNOWN type={}", e.getClass().getSimpleName());
      return null;
    }
  }

  public boolean isRunning() {
    return running;
  }

  public synchronized void start() {
    if (running) return;
    if (threads.stream().anyMatch(Thread::isAlive))
      throw new IllegalStateException("이전 정산 작업자 종료 대기");
    threads.clear();
    running = true;
    for (int i = 0; i < count; i++)
      threads.add(
          Thread.ofVirtual()
              .name("settlement-" + i)
              .start(
                  () -> {
                    while (running && !Thread.currentThread().isInterrupted()) {
                      try {
                        if (runOnce()) continue;
                      } catch (RuntimeException e) {
                        log.warn(
                            "SETTLEMENT_WORKER_UNAVAILABLE type={}", e.getClass().getSimpleName());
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
    for (Thread thread : threads) thread.interrupt();
    for (Thread thread : threads)
      try {
        thread.join(Duration.ofSeconds(10));
        if (thread.isAlive()) throw new IllegalStateException("정산 작업자 종료 미확인");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
  }
}
