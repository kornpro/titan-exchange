package com.titanexchange.bitcoin;

import com.titanexchange.logging.*;
import com.titanexchange.trading.*;
import java.time.Duration;
import java.util.*;
import javax.sql.DataSource;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;

/** 노드 조회는 거래 트랜잭션 밖에서, 잔고 반영은 기존 단일 거래 엔진 안에서 실행합니다. */
public class BitcoinDepositWorker {
  private static final Logger log = LoggerFactory.getLogger(BitcoinDepositWorker.class);
  private final BitcoinRpc rpc;
  private final BitcoinDepositMapper mapper;
  private final TradingEngine engine;
  private final DataSource dataSource;
  private final UUID actor;

  public BitcoinDepositWorker(
      BitcoinRpc rpc,
      BitcoinDepositMapper mapper,
      TradingEngine engine,
      DataSource dataSource,
      UUID actor) {
    this.rpc = rpc;
    this.mapper = mapper;
    this.engine = engine;
    this.dataSource = dataSource;
    this.actor = actor;
  }

  @Scheduled(fixedDelay = 10000, initialDelay = 10000)
  public void tick() {
    try {
      runOnce();
    } catch (Exception error) {
      if (error instanceof InterruptedException) Thread.currentThread().interrupt();
      log.error("BITCOIN_DEPOSIT_SCAN_FAILED type={}", error.getClass().getSimpleName());
    }
  }

  public int runOnce() throws Exception {
    try (var scope = MdcScope.open(TraceContext.root());
        var connection = dataSource.getConnection()) {
      // 여러 앱이 같은 입금 데이터를 서로 다른 시점의 값으로 덮어쓰지 않도록 수집자를 하나로 제한합니다.
      // 이 연결은 advisory lock만 보유합니다. 거래 엔진의 DB 연결·트랜잭션과는 별개입니다.
      connection.setAutoCommit(false);
      try (var statement = connection.createStatement()) {
        statement.setQueryTimeout(3);
        try (var result = statement.executeQuery("SELECT pg_try_advisory_xact_lock(193765,23)")) {
          result.next();
          if (!result.getBoolean(1)) return 0;
        }
        var scan = rpc.scan(mapper.position());
        Map<String, BitcoinRpc.Payment> payments = new LinkedHashMap<>();
        for (var payment : scan.payments()) payments.put(payment.key(), payment);
        // 이전 블록에서 발견했지만 아직 확인 횟수를 채우지 못한 입금을 다시 확인합니다.
        for (var pending : mapper.pending()) {
          String key = pending.transactionHash() + ":" + pending.outputIndex();
          if (!payments.containsKey(key))
            payments.put(key, rpc.payment(pending.transactionHash(), pending.outputIndex()));
        }
        if (!scan.tip().equals(rpc.currentTip()))
          throw new IllegalStateException("BITCOIN_TIP_CHANGED_DURING_SCAN");
        int processed = 0;
        for (var payment : payments.values()) {
          if (!mapper.registered(payment.address())) continue;
          var request =
              new CollectBitcoinDeposit(
                  actor,
                  UUID.randomUUID().toString(),
                  payment.transactionHash(),
                  payment.outputIndex(),
                  payment.address(),
                  payment.amount(),
                  payment.confirmations(),
                  payment.valid());
          var result = engine.submit(request).await(Duration.ofSeconds(10));
          if (result.depositId() == null)
            throw new IllegalStateException("BITCOIN_DEPOSIT_NOT_SAVED");
          log.info(
              "BITCOIN_DEPOSIT_PROCESSED deposit_id={} code={}", result.depositId(), result.code());
          processed++;
        }
        // 하나라도 결과가 불명확하면 위치를 유지합니다. 재처리는 network+txid+vout로 중복 반영을 막습니다.
        if (mapper.advance(scan.nextBlock()) != 1)
          throw new IllegalStateException("BITCOIN_SCAN_POSITION_MISSING");
        log.info("BITCOIN_DEPOSIT_SCAN_FINISHED count={} block={}", processed, scan.nextBlock());
        return processed;
      } finally {
        connection.rollback(); // advisory lock 반환. 거래 엔진에서 커밋한 입금은 유지합니다.
      }
    }
  }
}
