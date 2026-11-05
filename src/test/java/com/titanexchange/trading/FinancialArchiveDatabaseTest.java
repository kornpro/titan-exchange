package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import com.titanexchange.replay.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

class FinancialArchiveDatabaseTest extends TradingDatabaseSupport {
  private static final UUID ADMIN = uuid(71);
  private static final Path DIRECTORY = temporaryDirectory();
  @Autowired FinancialReplayService financial;
  @Autowired FinancialArchiveService archives;
  @Autowired FinancialReplayMapper replayMapper;

  static Path temporaryDirectory() {
    try {
      return Files.createTempDirectory("titan-financial-archive-test-");
    } catch (Exception error) {
      throw new ExceptionInInitializerError(error);
    }
  }

  @DynamicPropertySource
  static void archiveDirectory(DynamicPropertyRegistry properties) {
    properties.add("titan.replay.archive-directory", DIRECTORY::toString);
  }

  @AfterAll
  static void removeOwnFiles() throws Exception {
    try (var files = Files.list(DIRECTORY)) {
      for (var path : files.toList()) Files.delete(path);
    }
    Files.delete(DIRECTORY);
  }

  @BeforeEach
  void operator() {
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'ADMIN','https://test','archive')",
        uuid(72));
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES(?,?,'복구 담당')",
        ADMIN,
        uuid(72));
    financial.initialize(ADMIN, "대사 완료");
  }

  FinancialArchiveService.Result rotate(long sequence) {
    return archives.rotate(ADMIN, UUID.randomUUID(), sequence, "파일 보관 및 교체");
  }

  public static class InterruptedWriter {
    public static void main(String[] args) {
      new FinancialArchiveFiles(args[0])
          .write(
              UUID.randomUUID(),
              new FinancialReplayMapper.Snapshot(
                  0, "{}", "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a"),
              1,
              "{}",
              sequence -> {
                Runtime.getRuntime().halt(17);
                return null;
              });
    }
  }

  @Test
  void processDeathDuringFileWriteLeavesDatabaseUnchanged() throws Exception {
    place(BUYER_ACTOR, "before-death", Side.BUY, "100", "1");
    var process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("titan.test.runtime-classpath"),
                InterruptedWriter.class.getName(),
                DIRECTORY.toString())
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start();
    try {
      assertThat(process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      assertThat(process.exitValue()).isEqualTo(17);
    } finally {
      if (process.isAlive()) process.destroyForcibly();
    }
    assertThat(count("financial_replay_archives")).isZero();
    assertThat(replayMapper.snapshot().sequence()).isZero();
    assertThat(count("financial_replay_journal")).isEqualTo(1);
    assertThat(financial.compare().status()).isEqualTo("MATCH");
    assertThat(rotate(1).status()).isEqualTo("COMPLETED");
  }

  @Test
  void rotatePruneRecoverAndRestartWithoutDuplicatingMoney() throws Exception {
    var buy = place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    UUID request = UUID.randomUUID();
    var archive = archives.rotate(ADMIN, request, 1, "교체");
    assertThat(archives.rotate(ADMIN, request, 1, "교체")).isEqualTo(archive);
    assertThatThrownBy(() -> archives.rotate(ADMIN, request, 1, "다른 사유"))
        .hasMessage("FINANCIAL_REQUEST_CONFLICT");
    assertThat(replayMapper.snapshot().sequence()).isEqualTo(1);
    UUID prune = UUID.randomUUID();
    assertThat(archives.prune(ADMIN, prune, archive.archiveId(), 1, "정리").affected()).isEqualTo(1);
    assertThat(archives.prune(ADMIN, prune, archive.archiveId(), 1, "정리").affected()).isEqualTo(1);
    assertThat(count("financial_replay_journal")).isZero();
    place(SELLER_ACTOR, "partial", Side.SELL, "100", "0.4");
    sql.update("UPDATE exchange.financial_replay_snapshot SET checksum='damaged'");
    assertThatThrownBy(financial::compare).hasMessage("REPLAY_CHECKSUM_MISMATCH");
    archives.recoverCheckpoint(ADMIN, UUID.randomUUID(), archive.archiveId(), 2, "파일 기준점 복구");
    assertThat(financial.compare().status()).isEqualTo("MATCH");
    sql.update(
        "UPDATE exchange.balances SET available=available+3 WHERE account_id=? AND"
            + " asset_code='TQUOTE'",
        BUYER);
    sql.update("DELETE FROM exchange.command_results WHERE command_id=?", buy.commandId());
    financial.restore(ADMIN, UUID.randomUUID(), 2, "잔고 응답 복구");
    var engine = new TradingEngine(service, dataSource, 16, false);
    engine.start();
    try {
      assertThat(
              engine
                  .submit(
                      new PlaceOrder(
                          BUYER_ACTOR,
                          "buy",
                          MARKET,
                          Side.BUY,
                          new java.math.BigDecimal("100"),
                          java.math.BigDecimal.ONE))
                  .await(Duration.ofSeconds(10)))
          .isEqualTo(buy);
      assertThat(
              engine
                  .submit(new CancelOrder(BUYER_ACTOR, "cancel", buy.orderId()))
                  .await(Duration.ofSeconds(10))
                  .code())
          .isEqualTo("ORDER_CANCELED");
    } finally {
      engine.stop();
    }
    assertThat(financial.compare().status()).isEqualTo("MATCH");
    assertThat(count("commands")).isEqualTo(3);
    assertThat(count("trades")).isEqualTo(1);
    assertLedgerAndReservations();
  }

  @Test
  void missingAndDamagedFilesNeverAuthorizePruningOrReplacement() throws Exception {
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    var archive = rotate(1);
    Path path = DIRECTORY.resolve(archive.archiveId() + ".titan");
    byte[] original = Files.readAllBytes(path);
    Files.write(path, new byte[] {1, 2, 3});
    assertThatThrownBy(() -> archives.prune(ADMIN, UUID.randomUUID(), archive.archiveId(), 1, "정리"))
        .hasMessage("FINANCIAL_ARCHIVE_INVALID");
    assertThat(count("financial_replay_journal")).isEqualTo(1);
    var before = replayMapper.snapshot();
    assertThatThrownBy(
            () ->
                archives.recoverCheckpoint(ADMIN, UUID.randomUUID(), archive.archiveId(), 1, "복구"))
        .hasMessage("FINANCIAL_ARCHIVE_INVALID");
    assertThat(replayMapper.snapshot()).isEqualTo(before);
    Files.delete(path);
    assertThatThrownBy(() -> archives.prune(ADMIN, UUID.randomUUID(), archive.archiveId(), 1, "정리"))
        .hasMessage("FINANCIAL_ARCHIVE_INVALID");
    Files.write(path, original);
    assertThat(archives.prune(ADMIN, UUID.randomUUID(), archive.archiveId(), 1, "정리").affected())
        .isEqualTo(1);
  }

  @Test
  void archiveRegistrationFailureLeavesOldCheckpointAndJournalIntact() {
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    sql.execute(
        "ALTER TABLE exchange.financial_replay_maintenance ADD CONSTRAINT"
            + " test_archive_audit_failure CHECK(false)");
    try {
      assertThatThrownBy(() -> rotate(1))
          .isInstanceOf(org.springframework.dao.DataAccessException.class);
      assertThat(replayMapper.snapshot().sequence()).isZero();
      assertThat(count("financial_replay_archives")).isZero();
      assertThat(count("financial_replay_journal")).isEqualTo(1);
    } finally {
      sql.execute(
          "ALTER TABLE exchange.financial_replay_maintenance DROP CONSTRAINT"
              + " test_archive_audit_failure");
    }
    assertThat(financial.compare().status()).isEqualTo("MATCH");
  }

  @Test
  void runningEngineAndStalePageCannotRotate() {
    place(BUYER_ACTOR, "buy", Side.BUY, "100", "1");
    assertThatThrownBy(() -> rotate(0)).hasMessage("FINANCIAL_STATE_CHANGED");
    var engine = new TradingEngine(service, dataSource, 16, false);
    engine.start();
    try {
      assertThatThrownBy(() -> rotate(1)).hasMessage("FINANCIAL_ENGINE_RUNNING");
    } finally {
      engine.stop();
    }
    assertThat(count("financial_replay_archives")).isZero();
  }

  @Test
  void moreThanOneThousandOrdersReplayAcrossPagesAndPruneInBoundedBatches() {
    long started = System.nanoTime();
    for (int i = 0; i < 1205; i++) place(BUYER_ACTOR, "paged-" + i, Side.BUY, "1", "0.01");
    assertThat(financial.compare().status()).isEqualTo("MATCH");
    var archive = rotate(1205);
    assertThat(
            archives.prune(ADMIN, UUID.randomUUID(), archive.archiveId(), 1205, "첫 정리").affected())
        .isEqualTo(1000);
    assertThat(count("financial_replay_journal")).isEqualTo(205);
    assertThat(
            archives
                .prune(ADMIN, UUID.randomUUID(), archive.archiveId(), 1205, "두 번째 정리")
                .affected())
        .isEqualTo(205);
    sql.update("DELETE FROM exchange.financial_replay_snapshot");
    archives.recoverCheckpoint(ADMIN, UUID.randomUUID(), archive.archiveId(), 1205, "기준점 유실 복구");
    assertThat(financial.compare().status()).isEqualTo("MATCH");
    assertThat(count("orders")).isEqualTo(1205);
    balance(BUYER, "TQUOTE", "987.95", "12.05");
    System.out.println(
        "FINANCIAL_PAGED_RECOVERY orders=1205 elapsedMillis="
            + (System.nanoTime() - started) / 1_000_000);
  }
}
