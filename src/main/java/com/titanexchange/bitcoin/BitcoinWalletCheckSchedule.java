package com.titanexchange.bitcoin;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.logging.*;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** DB 잠금은 별도 연결에서 보유하고, 노드 관측과 결과 저장 트랜잭션을 분리합니다. */
public class BitcoinWalletCheckSchedule {
  private final BitcoinWalletCheckService checker;
  private final BitcoinWalletHistoryMapper mapper;
  private final DataSource dataSource;
  private final TransactionTemplate transaction;
  private final int intervalSeconds;
  private final JsonMapper json = JsonSupport.mapper();

  public BitcoinWalletCheckSchedule(
      BitcoinWalletCheckService checker,
      BitcoinWalletHistoryMapper mapper,
      DataSource dataSource,
      PlatformTransactionManager manager,
      int intervalSeconds) {
    if (intervalSeconds < 30 || intervalSeconds > 86400)
      throw new IllegalArgumentException("지갑 점검 간격은 30~86400초입니다.");
    this.checker = checker;
    this.mapper = mapper;
    this.dataSource = dataSource;
    this.intervalSeconds = intervalSeconds;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setTimeout(5);
  }

  @Scheduled(fixedDelay = 10000, initialDelay = 10000)
  public void tick() {
    try {
      runOnce();
    } catch (Exception failure) {
      LoggerFactory.getLogger(getClass())
          .error("BITCOIN_WALLET_SCHEDULE_FAILED type={}", failure.getClass().getSimpleName());
    }
  }

  public boolean runOnce() throws java.sql.SQLException {
    try (var scope = MdcScope.open(TraceContext.root());
        var connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try {
        try (var statement = connection.createStatement()) {
          statement.setQueryTimeout(3);
          try (var lock = statement.executeQuery("SELECT pg_try_advisory_xact_lock(193765,26)")) {
            lock.next();
            if (!lock.getBoolean(1)) return false;
          }
        }
        var state = mapper.due();
        if (state == null) return false;
        // Spring 트랜잭션 밖에서 두 DB 스냅샷을 읽습니다. 동일 MyBatis 세션 캐시를 재사용하지 않습니다.
        var result = checker.check();
        UUID runId = UUID.fromString(MdcScope.current().rootUuid());
        transaction.executeWithoutResult(status -> store(runId, result, state));
        LoggerFactory.getLogger(getClass())
            .info("BITCOIN_WALLET_CHECK_STORED run_id={} status={}", runId, result.status());
        return true;
      } finally {
        connection.rollback();
      }
    }
  }

  private void store(UUID id, BitcoinWalletCheck result, BitcoinWalletHistoryMapper.State state) {
    String status = result.status().name();
    int unavailable = status.equals("UNAVAILABLE") ? Math.min(3, state.unavailableCount() + 1) : 0;
    String incident = state.incidentStatus();
    if (status.equals("MATCH")) incident = null;
    String kind =
        switch (result.status()) {
          case MISMATCH -> "BITCOIN_WALLET_MISMATCH";
          case REVIEW_REQUIRED -> "BITCOIN_WALLET_REVIEW";
          case UNAVAILABLE -> unavailable >= 3 ? "BITCOIN_WALLET_UNAVAILABLE" : null;
          default -> null;
        };
    boolean alert = kind != null && !status.equals(incident);
    mapper.insert(id, result, json.writeValueAsString(result), alert);
    if (alert) {
      if (mapper.enqueue(kind, id) != 1) throw new IllegalStateException("지갑 경보 저장 실패");
      incident = status;
    }
    if (mapper.advance(state.revision(), intervalSeconds, unavailable, incident) != 1)
      throw new IllegalStateException("지갑 점검 일정 저장 실패");
  }
}
