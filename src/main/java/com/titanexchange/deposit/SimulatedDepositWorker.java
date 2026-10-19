package com.titanexchange.deposit;

import com.titanexchange.logging.*;
import com.titanexchange.trading.*;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;

/** 한 번에 한 관찰값을 거래 큐에 전달합니다. 고객 HTTP 입력으로 입금을 만들지 않습니다. */
public class SimulatedDepositWorker {
  private static final Logger log = LoggerFactory.getLogger(SimulatedDepositWorker.class);
  private final SimulatedDepositMapper mapper;
  private final TradingEngine engine;
  private final UUID actor;

  public SimulatedDepositWorker(SimulatedDepositMapper mapper, TradingEngine engine, UUID actor) {
    this.mapper = mapper;
    this.engine = engine;
    this.actor = actor;
  }

  @Scheduled(fixedDelay = 1000, initialDelay = 1000)
  public void tick() {
    try {
      runOnce();
    } catch (RuntimeException error) {
      log.error("DEPOSIT_COLLECTION_FAILED type={}", error.getClass().getSimpleName());
    }
  }

  public boolean runOnce() {
    var row = mapper.next();
    if (row == null) return false;
    try (var ignored = MdcScope.open(TraceContext.childOf(row.rootUuid(), row.rootUuid()))) {
      log.info("DEPOSIT_COLLECTION_STARTED source_id={}", row.id());
      var ticket =
          engine.submit(new CollectSimulatedDeposit(actor, UUID.randomUUID().toString(), row.id()));
      try {
        var outcome = ticket.await(Duration.ofSeconds(5));
        log.info(
            "DEPOSIT_COLLECTION_FINISHED deposit_id={} code={}",
            outcome.depositId(),
            outcome.code());
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
      } catch (ExecutionException | TimeoutException error) {
        log.warn("DEPOSIT_COLLECTION_UNCONFIRMED source_id={}", row.id());
      }
    }
    return true;
  }
}
