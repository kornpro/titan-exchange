package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommitReplyLossDatabaseTest extends TradingDatabaseSupport {
  @TempDir Path directory;
  private final List<Process> children = new ArrayList<>();

  @AfterEach
  void stopChildren() throws Exception {
    for (Process child : children) {
      if (child.isAlive()) {
        child.destroyForcibly();
        assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
      }
    }
  }

  @Test
  void lostCommitResponsePreservesSettlementAndReplayDoesNotApplyItAgain() throws Exception {
    URI target = URI.create(System.getenv("TEST_DB_URL").substring(5));
    try (var proxy =
        new CommitReplyProxy(target.getHost(), target.getPort() < 0 ? 5432 : target.getPort())) {
      // 이 테스트의 자식 JVM 연결만 중계합니다.
      String proxied =
          "jdbc:postgresql://127.0.0.1:"
              + proxy.port()
              + "/titan_test?sslmode=disable&gssEncMode=disable&preferQueryMode=simple";
      Process interrupted = start("interrupt", proxied);
      waitForReady(interrupted);
      proxy.arm();
      interrupted.getOutputStream().write('\n');
      interrupted.getOutputStream().flush();
      assertThat(proxy.awaitDrop()).as("DB의 COMMIT 성공 응답을 실제 차단").isTrue();
      awaitSuccess(interrupted, "interrupt");
      assertThat(proxy.failure()).isNull();

      // 앱은 실패를 관측했지만 DB에서는 부분 체결까지 확정됐습니다.
      assertThat(count("commands")).isEqualTo(2);
      assertThat(count("orders")).isEqualTo(2);
      assertThat(count("trades")).isEqualTo(1);
      assertThat(count("outbox")).isEqualTo(2);
      var commandIds =
          sql.queryForList("SELECT id::text FROM exchange.commands ORDER BY id", String.class);
      var tradeId = sql.queryForObject("SELECT id::text FROM exchange.trades", String.class);
      balance(BUYER, "TQUOTE", "904", "60");
      balance(BUYER, "TBASE", "0.4", "0");
      balance(SELLER, "TQUOTE", "36", "0");
      assertLedgerAndReservations();

      // 새 JVM은 일반 DB 연결로 복구하고 같은 요청을 다시 보냅니다.
      Process recovered = start("recover", System.getenv("TEST_DB_URL"));
      awaitSuccess(recovered, "recover");
      assertThat(count("commands")).isEqualTo(3);
      assertThat(count("orders")).isEqualTo(3);
      assertThat(count("trades")).isEqualTo(2);
      assertThat(count("outbox")).isEqualTo(3);
      assertThat(sql.queryForList("SELECT id::text FROM exchange.commands", String.class))
          .containsAll(commandIds);
      assertThat(sql.queryForList("SELECT id::text FROM exchange.trades", String.class))
          .contains(tradeId);
      balance(BUYER, "TQUOTE", "904", "0");
      balance(BUYER, "TBASE", "1", "0");
      balance(SELLER, "TQUOTE", "96", "0");
      balance(SELLER, "TBASE", "9", "0");
      assertLedgerAndReservations();
    }
  }

  private Process start(String mode, String url) throws Exception {
    var builder =
        new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx256m",
            "-cp",
            System.getProperty("titan.test.runtime-classpath"),
            CommitReplyLossProcess.class.getName(),
            mode);
    builder.environment().put("DB_URL", url);
    builder.environment().put("DB_USER", System.getenv("TEST_DB_USER"));
    builder.environment().put("DB_PASSWORD", System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
    Process child =
        builder
            .redirectErrorStream(true)
            .redirectOutput(directory.resolve(mode + ".log").toFile())
            .start();
    children.add(child);
    return child;
  }

  private void waitForReady(Process child) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
    Path log = directory.resolve("interrupt.log");
    while (System.nanoTime() < deadline) {
      if (Files.readString(log).contains("COMMIT_PROXY_READY")) return;
      assertThat(child.isAlive()).as(Files.readString(log)).isTrue();
      Thread.sleep(20);
    }
    fail("자식 준비 시간 초과: " + Files.readString(log));
  }

  private void awaitSuccess(Process child, String mode) throws Exception {
    assertThat(child.waitFor(45, TimeUnit.SECONDS)).isTrue();
    assertThat(child.exitValue()).as(Files.readString(directory.resolve(mode + ".log"))).isZero();
  }
}
