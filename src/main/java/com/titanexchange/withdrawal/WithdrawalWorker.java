package com.titanexchange.withdrawal;

import com.titanexchange.logging.*;
import com.titanexchange.trading.*;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.context.SmartLifecycle;

/** 한 번에 한 출금만 처리합니다. DB 소유권을 먼저 커밋한 뒤 지갑을 호출합니다. */
public class WithdrawalWorker implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(WithdrawalWorker.class);
  private final TradingEngine engine;
  private final WithdrawalTransferMapper mapper;
  private final WalletGateway wallet;
  private final UUID actor;
  private boolean simulatorEnabled = true;
  private boolean bitcoinEnabled;
  private volatile boolean running;

  public void enableNetworks(boolean simulator, boolean bitcoin) {
    this.simulatorEnabled = simulator;
    this.bitcoinEnabled = bitcoin;
  }

  private Thread thread;

  public WithdrawalWorker(
      TradingEngine engine, WithdrawalTransferMapper mapper, WalletGateway wallet, UUID actor) {
    this.engine = engine;
    this.mapper = mapper;
    this.wallet = wallet;
    this.actor = actor;
  }

  public boolean runOnce() {
    var candidate = mapper.nextEnabled(simulatorEnabled, bitcoinEnabled);
    if (candidate == null) return false;
    var trace = TraceContext.childOf(candidate.rootUuid(), candidate.parentUuid());
    try (MdcScope ignored = MdcScope.open(trace)) {
      UUID attempt = UUID.randomUUID();
      MDC.put("withdrawal.id", candidate.id().toString());
      log.info("WITHDRAWAL_ATTEMPT_STARTED attempt_id={}", attempt);
      var claimed = await(new ClaimWithdrawal(actor, "claim-" + attempt, candidate.id(), attempt));
      if (claimed == null || !claimed.code().equals("WITHDRAWAL_CLAIMED")) return true;
      var row = mapper.find(candidate.id());
      if (!mapper.owned(row.id(), attempt)) return true;
      String operation = mapper.operation(attempt);
      WalletGateway.Result result;
      try {
        result = operation.equals("SEND") ? wallet.send(row) : wallet.lookup(row);
        if (result == null) result = WalletGateway.Result.unknown();
      } catch (RuntimeException error) {
        log.warn("WITHDRAWAL_WALLET_UNKNOWN type={}", error.getClass().getSimpleName());
        result = WalletGateway.Result.unknown();
      }
      var saved =
          await(new ReportWithdrawal(actor, "report-" + attempt, row.id(), attempt, result));
      log.info(
          "WITHDRAWAL_ATTEMPT_FINISHED attempt_id={} outcome={} result_saved={}",
          attempt,
          result.outcome(),
          saved != null);
      return true;
    }
  }

  private OrderOutcome await(TradingRequest request) {
    try {
      return engine.submit(request).await(Duration.ofSeconds(5));
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      return null;
    } catch (ExecutionException | TimeoutException error) {
      log.warn("WITHDRAWAL_COMMAND_UNCONFIRMED type={}", error.getClass().getSimpleName());
      // 실패로 단정하지 않습니다. 소유권 만료 후 다음 작업자가 조회로 복구합니다.
      return null;
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  @Override
  public synchronized void start() {
    if (running) return;
    if (thread != null && thread.isAlive()) throw new IllegalStateException("이전 출금 작업자가 실행 중입니다.");
    running = true;
    thread =
        Thread.ofPlatform()
            .name("withdrawal-worker")
            .start(
                () -> {
                  while (running) {
                    try {
                      runOnce();
                    } catch (RuntimeException error) {
                      log.error(
                          "WITHDRAWAL_WORKER_ERROR type={}", error.getClass().getSimpleName());
                    }
                    try {
                      Thread.sleep(1000);
                    } catch (InterruptedException error) {
                      Thread.currentThread().interrupt();
                      return;
                    }
                  }
                });
  }

  @Override
  public synchronized void stop() {
    running = false;
    if (thread == null) return;
    try {
      thread.join(Duration.ofSeconds(20));
      if (thread.isAlive()) throw new IllegalStateException("출금 작업자 종료 미확인: 소유권 만료 후 복구합니다.");
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(error);
    }
  }
}
