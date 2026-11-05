package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** 실행 도구가 새로 만든 DB에만 실행합니다. 백업을 위해 테스트 종료 시 데이터를 보존합니다. */
@Tag("backup-restore")
class BackupRestoreTest extends TradingDatabaseSupport {
  private static final UUID ARCHIVE_ADMIN = uuid(71);

  @org.springframework.beans.factory.annotation.Autowired
  com.titanexchange.replay.FinancialReplayService financial;

  @org.springframework.beans.factory.annotation.Autowired
  com.titanexchange.replay.FinancialArchiveService archives;

  @Override
  @BeforeEach
  void prepare() {
    String phase = System.getenv("TITAN_BACKUP_PHASE");
    if ("seed".equals(phase)) super.prepare();
    else if ("verify".equals(phase)) sql = new JdbcTemplate(dataSource);
    else throw new IllegalStateException("백업 검증 실행 도구가 필요합니다.");
  }

  @Override
  @AfterEach
  void clean() {
    // source와 target은 실행 도구가 각각 새로 생성하고 마지막에 삭제합니다.
    // 여기서 TRUNCATE하면 백업할 거래나 복원 결과가 사라집니다.
  }

  @Test
  @Timeout(60)
  void prepareOrVerifyRestoredTradingState() throws Exception {
    var engine = new TradingEngine(service, dataSource, 10, false);
    try {
      if ("seed".equals(System.getenv("TITAN_BACKUP_PHASE"))) seed(engine);
      else verify(engine);
    } finally {
      engine.stop();
    }
  }

  private PlaceOrder buy() {
    return new PlaceOrder(
        BUYER_ACTOR, "backup-buy", MARKET, Side.BUY, new BigDecimal("100"), BigDecimal.ONE);
  }

  private PlaceOrder sell(String key, String price, String quantity) {
    return new PlaceOrder(
        SELLER_ACTOR, key, MARKET, Side.SELL, new BigDecimal(price), new BigDecimal(quantity));
  }

  private Path checkpoint() {
    return Path.of(System.getenv("TITAN_BACKUP_DIRECTORY"), "checkpoint.properties");
  }

  private void seed(TradingEngine engine) throws Exception {
    assertThat(count("orders")).isZero();
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'ADMIN','https://test','backup')",
        uuid(72));
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES(?,?,'복구 담당')",
        ARCHIVE_ADMIN,
        uuid(72));
    financial.initialize(ARCHIVE_ADMIN, "백업 전 기준");
    engine.start();
    engine.submit(sell("backup-sell", "90", "0.4")).await(Duration.ofSeconds(10));
    var outcome = engine.submit(buy()).await(Duration.ofSeconds(10));
    assertThat(outcome.status()).isEqualTo("PARTIALLY_FILLED");
    assertPartialState();
    var checkpoint = new Properties();
    checkpoint.setProperty("commandId", outcome.commandId().toString());
    checkpoint.setProperty("orderId", outcome.orderId().toString());
    checkpoint.setProperty("rootUuid", outcome.rootUuid().toString());
    checkpoint.setProperty("uuid", outcome.uuid().toString());
    checkpoint.setProperty(
        "epoch", sql.queryForObject("SELECT epoch FROM exchange.engine_state", String.class));
    engine.stop();
    var archive = archives.rotate(ARCHIVE_ADMIN, UUID.randomUUID(), 2, "백업 전 파일 확정");
    archives.prune(ARCHIVE_ADMIN, UUID.randomUUID(), archive.archiveId(), 2, "백업 전 보관 구간 정리");
    checkpoint.setProperty("archiveId", archive.archiveId().toString());
    try (var writer = Files.newBufferedWriter(checkpoint())) {
      checkpoint.store(writer, "Synthetic backup verification only");
    }
  }

  private void verify(TradingEngine engine) throws Exception {
    var checkpoint = new Properties();
    try (var reader = Files.newBufferedReader(checkpoint())) {
      checkpoint.load(reader);
    }
    assertPartialState();
    sql.update("UPDATE exchange.financial_replay_snapshot SET checksum='damaged'");
    archives.recoverCheckpoint(
        ARCHIVE_ADMIN,
        UUID.randomUUID(),
        UUID.fromString(checkpoint.getProperty("archiveId")),
        2,
        "새 DB에서 파일 기준점 복구");
    sql.update(
        "DELETE FROM exchange.command_results WHERE command_id=?",
        UUID.fromString(checkpoint.getProperty("commandId")));
    financial.restore(ARCHIVE_ADMIN, UUID.randomUUID(), 2, "새 DB에서 응답 복구");
    assertThat(financial.compare().status()).isEqualTo("MATCH");
    long previousEpoch = Long.parseLong(checkpoint.getProperty("epoch"));
    assertThat(sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class))
        .isEqualTo(previousEpoch);
    engine.start();
    assertThat(sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class))
        .isGreaterThan(previousEpoch);

    // 복원 후에도 원래 요청 번호와 주문 내용을 그대로 재전송합니다.
    var replay = engine.submit(buy()).await(Duration.ofSeconds(10));
    assertThat(replay.commandId()).isEqualTo(UUID.fromString(checkpoint.getProperty("commandId")));
    assertThat(replay.orderId()).isEqualTo(UUID.fromString(checkpoint.getProperty("orderId")));
    assertThat(replay.rootUuid()).isEqualTo(UUID.fromString(checkpoint.getProperty("rootUuid")));
    assertThat(replay.uuid()).isEqualTo(UUID.fromString(checkpoint.getProperty("uuid")));
    assertThat(replay.status()).isEqualTo("PARTIALLY_FILLED");
    assertThat(new BigDecimal(replay.filledQuantity())).isEqualByComparingTo("0.4");
    assertThat(new BigDecimal(replay.remainingQuantity())).isEqualByComparingTo("0.6");
    assertPartialState();

    var fill = engine.submit(sell("after-restore", "100", "0.6")).await(Duration.ofSeconds(10));
    assertThat(fill.status()).isEqualTo("FILLED");
    assertThat(engine.submit(buy()).await(Duration.ofSeconds(10))).isEqualTo(replay);
    assertThat(count("commands")).isEqualTo(3);
    assertThat(count("orders")).isEqualTo(3);
    assertThat(count("trades")).isEqualTo(2);
    assertThat(count("outbox")).isEqualTo(3);
    assertThat(
            sql.queryForObject(
                "SELECT last_command_sequence FROM exchange.engine_state", Long.class))
        .isEqualTo(3L);
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.orders WHERE status<>'FILLED'", Integer.class))
        .isZero();
    balance(BUYER, "TQUOTE", "904", "0");
    balance(BUYER, "TBASE", "1", "0");
    balance(SELLER, "TQUOTE", "96", "0");
    balance(SELLER, "TBASE", "9", "0");
    assertLedgerAndReservations();
    assertLedgerDeltas();
    assertThat(engine.state()).isEqualTo(TradingEngine.State.RUNNING);
    assertThat(financial.compare().status()).isEqualTo("MATCH");
  }

  private void assertPartialState() {
    assertThat(count("commands")).isEqualTo(2);
    assertThat(count("orders")).isEqualTo(2);
    assertThat(count("trades")).isEqualTo(1);
    assertThat(count("outbox")).isEqualTo(2);
    assertThat(
            sql.queryForObject(
                "SELECT last_command_sequence FROM exchange.engine_state", Long.class))
        .isEqualTo(2L);
    balance(BUYER, "TQUOTE", "904", "60");
    balance(BUYER, "TBASE", "0.4", "0");
    balance(SELLER, "TQUOTE", "36", "0");
    balance(SELLER, "TBASE", "9.6", "0");
    assertLedgerAndReservations();
    assertLedgerDeltas();
  }

  private void assertLedgerDeltas() {
    // 초기 자금은 테스트 준비 값이므로 원장 합계와 초기 잔고의 증감을 비교합니다.
    assertThat(
            sql.queryForObject(
                """
                SELECT count(*) FROM exchange.balances b
                WHERE b.available - CASE
                  WHEN account_id=? AND asset_code='TQUOTE' THEN 1000
                  WHEN account_id=? AND asset_code='TBASE' THEN 10 ELSE 0 END
                  <> COALESCE((SELECT sum(amount) FROM exchange.ledger_entries e
                    WHERE e.account_id=b.account_id AND e.asset_code=b.asset_code AND bucket='AVAILABLE'),0)
                OR b.reserved <> COALESCE((SELECT sum(amount) FROM exchange.ledger_entries e
                    WHERE e.account_id=b.account_id AND e.asset_code=b.asset_code AND bucket='RESERVED'),0)
                """,
                Integer.class,
                BUYER,
                SELLER))
        .isZero();
  }
}
