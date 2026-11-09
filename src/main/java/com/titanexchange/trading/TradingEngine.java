package com.titanexchange.trading;

import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import com.titanexchange.matching.IndexedOrderBook;
import com.titanexchange.matching.LimitOrder;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.server.context.WebServerGracefulShutdownLifecycle;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

@Component
public class TradingEngine implements SmartLifecycle {
  public enum State {
    STOPPED,
    STARTING,
    STANDBY,
    RUNNING,
    STOPPING,
    FAILED
  }

  private record Pending(
      TradingRequest request,
      TraceContext trace,
      Instant receivedAt,
      OrderTicket ticket,
      long enqueuedNanos) {}

  private static final Logger log = LoggerFactory.getLogger(TradingEngine.class);
  private final Object gate = new Object();
  private final OrderTransactionService service;
  private final TradingMetrics metrics;
  private final DataSource dataSource;
  private final CommandQueue<Pending> queue;
  private final boolean autoStart;
  private volatile State state = State.STOPPED;
  private Thread worker;
  private EngineLease lease;
  private Map<UUID, IndexedOrderBook> books;
  private volatile long sequence;

  @Value("${titan.ha.enabled:false}")
  private boolean haEnabled;

  /** 직접 생성하는 격리 검증 엔진은 별도 지표 저장소를 사용합니다. */
  public TradingEngine(
      OrderTransactionService service, DataSource dataSource, int capacity, boolean autoStart) {
    this(
        service,
        dataSource,
        capacity,
        autoStart,
        new TradingMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
  }

  public TradingEngine(
      OrderTransactionService service,
      DataSource dataSource,
      int capacity,
      boolean autoStart,
      TradingMetrics metrics) {
    this(service, dataSource, capacity, autoStart, metrics, "array");
  }

  @org.springframework.beans.factory.annotation.Autowired
  public TradingEngine(
      OrderTransactionService service,
      DataSource dataSource,
      @Value("${titan.trading.queue-capacity:1000}") int capacity,
      @Value("${titan.trading.engine-enabled:false}") boolean autoStart,
      TradingMetrics metrics,
      @Value("${titan.trading.queue-type:array}") String queueType) {
    this.metrics = metrics;
    this.service = service;
    this.dataSource = dataSource;
    this.queue = CommandQueue.create(queueType, capacity);
    this.autoStart = autoStart;
  }

  public State state() {
    return state;
  }

  /** 대기 중인 명령 수입니다. 현재 실행 중인 명령은 포함하지 않는 순간 관측값입니다. */
  public int queuedCommands() {
    return queue.size();
  }

  @Override
  public boolean isRunning() {
    return state == State.RUNNING;
  }

  @Override
  public int getPhase() {
    // 종료는 높은 phase부터 진행합니다. HTTP 접수 차단·응답 대기 후 엔진을 종료합니다.
    return WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE - 1;
  }

  @Override
  public boolean isAutoStartup() {
    return autoStart && !haEnabled;
  }

  @Override
  public void start() {
    startInternal(false);
  }

  /** 다른 담당자가 있으면 실패시키지 않고 다음 인수 기회를 기다립니다. */
  public boolean tryPromote() {
    return startInternal(true);
  }

  private boolean startInternal(boolean standbyAllowed) {
    synchronized (gate) {
      if (state == State.RUNNING) return true;
      if (worker != null && worker.isAlive()) {
        if (standbyAllowed) return false;
        throw new IllegalStateException("이전 거래 스레드가 아직 종료되지 않았습니다.");
      }
      state = State.STARTING;
      lease = null;
      try {
        lease =
            standbyAllowed ? EngineLease.tryAcquire(dataSource) : EngineLease.acquire(dataSource);
        if (lease == null) {
          state = State.STANDBY;
          return false;
        }
        var recovered = service.recover(lease.token());
        books = recovered.books();
        sequence = recovered.sequence();
        worker = Thread.ofPlatform().name("titan-trading").unstarted(this::run);
        state = State.RUNNING;
        worker.start();
        log.info("ENGINE_READY epoch={} sequence={}", lease.token().epoch(), sequence);
        return true;
      } catch (RuntimeException | Error error) {
        state = State.FAILED;
        if (lease != null) lease.close();
        books = null;
        throw error;
      }
    }
  }

  public record Ownership(State state, Long epoch, String owner, long sequence) {}

  public Ownership ownership() {
    synchronized (gate) {
      var token = lease == null ? null : lease.token();
      return new Ownership(
          state,
          token == null ? null : token.epoch(),
          token == null ? null : token.owner().toString(),
          sequence);
    }
  }

  public OrderTicket submit(TradingRequest request) {
    java.util.Objects.requireNonNull(request);
    TraceContext parent = MdcScope.current();
    TraceContext trace = parent == null ? TraceContext.root() : parent.child();
    OrderTicket ticket = new OrderTicket(trace.uuid());
    String rejected = null;
    synchronized (gate) {
      if (state != State.RUNNING) {
        rejected = "ENGINE_NOT_READY";
      } else if (!queue.offer(
          new Pending(
              request,
              trace,
              Instant.now().truncatedTo(ChronoUnit.MICROS),
              ticket,
              System.nanoTime()))) {
        rejected = "QUEUE_FULL";
      } else {
        log.info("ORDER_QUEUED child_uuid={}", trace.uuid());
      }
    }
    // 거절 감사 저장 때문에 정상 고객의 큐 접수 잠금을 오래 잡지 않습니다.
    if (rejected != null) reject(request, ticket, trace, rejected);
    return ticket;
  }

  private void run() {
    try {
      while (state == State.RUNNING) {
        Pending pending = queue.poll(1, TimeUnit.SECONDS);
        if (pending == null) {
          lease.verifyConnection();
          continue;
        }
        // stop과 경합한 작업은 아직 실행하지 않았다면 거절합니다.
        synchronized (gate) {
          if (state != State.RUNNING) {
            reject(pending.request(), pending.ticket(), pending.trace(), "ENGINE_NOT_READY");
            continue;
          }
        }
        try (MdcScope ignored = MdcScope.open(pending.trace())) {
          long executionStarted = System.nanoTime();
          metrics.recordQueueWait(pending.enqueuedNanos());
          try {
            log.info("ORDER_EXECUTION_STARTED");
            lease.verifyConnection();
            CommittedOrder committed;
            long transactionStarted = System.nanoTime();
            try {
              committed = executeTransaction(pending);
            } finally {
              metrics.recordTransaction(transactionStarted);
            }
            // 반환됐다는 것은 DB 커밋 성공입니다. 그 이후에만 메모리를 갱신합니다.
            if (committed.plan() != null) {
              books
                  .get(committed.incoming().marketId())
                  .apply(committed.incoming(), committed.plan());
            }
            if (committed.canceledOrder() != null) {
              LimitOrder canceled = committed.canceledOrder();
              books.get(canceled.marketId()).cancel(canceled, committed.sequence());
            }
            sequence = committed.sequence();
            log.info("ORDER_RESULT_AVAILABLE command_id={}", committed.outcome().commandId());
            pending.ticket().succeed(committed.outcome());
          } catch (OrderRequestException error) {
            log.info("ORDER_REQUEST_REJECTED reason={}", error.getMessage());
            service.auditAdminFailure(
                pending.request(), pending.trace(), error.getMessage(), false);
            pending.ticket().fail(error);
          } catch (Throwable error) {
            log.error("ORDER_EXECUTION_FAILED type={}", error.getClass().getSimpleName());
            service.auditAdminFailure(
                pending.request(), pending.trace(), "COMMIT_RESULT_UNKNOWN", true);
            pending.ticket().fail(error);
            throw error;
          } finally {
            metrics.recordExecution(executionStarted);
          }
        }
      }
    } catch (Throwable error) {
      synchronized (gate) {
        state = State.FAILED;
        failQueued();
      }
      log.error("ENGINE_STOPPED_FOR_RECOVERY type={}", error.getClass().getSimpleName());
    } finally {
      lease.close();
      synchronized (gate) {
        books = null;
        failQueued();
        if (state != State.FAILED) state = State.STOPPED;
      }
    }
  }

  private CommittedOrder executeTransaction(Pending pending) {
    if (pending.request() instanceof PlaceOrder place) {
      return service.placeOnEngine(
          place, pending.trace(), pending.receivedAt(), lease.token(), books, sequence);
    } else if (pending.request() instanceof RampTask ramp) {
      return service.rampOnEngine(
          ramp, pending.trace(), pending.receivedAt(), lease.token(), sequence);
    } else if (pending.request() instanceof SettlementTask settlement) {
      return service.settlementOnEngine(
          settlement, pending.trace(), pending.receivedAt(), lease.token(), sequence);
    } else if (pending.request() instanceof ObserveDeposit
        || pending.request() instanceof CreditDeposit
        || pending.request() instanceof CollectSimulatedDeposit
        || pending.request() instanceof CollectBitcoinDeposit) {
      return service.depositOnEngine(
          pending.request(), pending.trace(), pending.receivedAt(), lease.token(), sequence);
    } else if (pending.request() instanceof RequestWithdrawal
        || pending.request() instanceof CancelWithdrawal
        || pending.request() instanceof AdminWithdrawalDecision
        || pending.request() instanceof ClaimWithdrawal
        || pending.request() instanceof ReportWithdrawal) {
      return service.withdrawalOnEngine(
          pending.request(), pending.trace(), pending.receivedAt(), lease.token(), sequence);
    } else if (pending.request() instanceof AdminMarketChange market) {
      return service.changeMarketOnEngine(
          market, pending.trace(), pending.receivedAt(), lease.token(), books, sequence);
    } else if (pending.request() instanceof AdminCancelOrder admin) {
      return service.adminCancelOnEngine(
          admin, pending.trace(), pending.receivedAt(), lease.token(), books, sequence);
    } else {
      CancelOrder cancel = (CancelOrder) pending.request();
      return service.cancelOnEngine(
          cancel, pending.trace(), pending.receivedAt(), lease.token(), books, sequence);
    }
  }

  /** 새 접수와 대기 요청은 거절하고, 이미 실행 중인 거래의 결과를 기다린 뒤 소유권을 반환합니다. */
  @Override
  public void stop() {
    Thread running;
    synchronized (gate) {
      if (state == State.RUNNING) state = State.STOPPING;
      else if (state == State.STANDBY) state = State.STOPPED;
      failQueued();
      running = worker;
    }
    if (running != null && running != Thread.currentThread()) {
      try {
        // 진행 중인 DB 작업을 interrupt하지 않습니다. 결과 확인 후 소유권을 반환합니다.
        running.join(20000);
        if (running.isAlive())
          throw new IllegalStateException("거래 스레드 종료를 확인하지 못했습니다. 소유권은 아직 반환하지 않습니다.");
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("엔진 종료 대기 중단", error);
      }
    }
  }

  private void reject(TradingRequest request, OrderTicket ticket, TraceContext trace, String code) {
    try (MdcScope ignored = MdcScope.open(trace)) {
      log.info("ORDER_QUEUE_REJECTED code={}", code);
      service.auditAdminFailure(request, trace, code, false);
      ticket.fail(new TradingUnavailableException(code));
    }
  }

  private void failQueued() {
    Pending pending;
    while ((pending = queue.poll()) != null)
      reject(pending.request(), pending.ticket(), pending.trace(), "ENGINE_NOT_READY");
  }
}
