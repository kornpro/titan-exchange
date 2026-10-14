package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CrashRecoveryDatabaseTest extends TradingDatabaseSupport {
  @TempDir Path directory;
  private final List<Process> children = new ArrayList<>();

  @AfterEach
  void stopChildren() throws Exception {
    for (Process child : children) {
      if (child.isAlive()) kill(child);
    }
  }

  @Test
  void killBeforeCommitRollsBackAndSameRequestCanBeRetried() throws Exception {
    // SQL은 모두 실행했지만 COMMIT을 보내기 직전인 자식 JVM을 종료합니다.
    Process child = start("before-commit", "before-commit");
    waitForMarker(child, "before-commit", "CRASH_TEST_BEFORE_COMMIT");
    kill(child);
    assertThat(count("commands")).isZero();
    assertThat(count("orders")).isZero();
    assertThat(count("ledger_entries")).isZero();
    assertThat(count("outbox")).isZero();
    balance(BUYER, "TQUOTE", "1000", "0");
    recoverAndTrade();
  }

  @Test
  void killAfterCommitRestoresBookAndReplayDoesNotReserveTwice() throws Exception {
    // DB 커밋은 끝났지만 엔진 메모리 반영과 응답은 아직 진행하지 않은 지점입니다.
    Process child = start("after-commit", "after-commit");
    waitForMarker(child, "after-commit", "CRASH_TEST_AFTER_COMMIT");
    Object commandId = sql.queryForObject("SELECT id FROM exchange.commands", Object.class);
    long epoch = sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class);
    kill(child);
    assertThat(count("commands")).isEqualTo(1);
    assertThat(count("outbox")).isEqualTo(1);
    balance(BUYER, "TQUOTE", "900", "100");
    recoverAndTrade();
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.commands WHERE id=?", Integer.class, commandId))
        .isEqualTo(1);
    assertThat(sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class))
        .isGreaterThan(epoch);
  }

  private void recoverAndTrade() throws Exception {
    Process recovered = start("recover", "recovered");
    assertThat(recovered.waitFor(60, TimeUnit.SECONDS)).as("복구 JVM 종료").isTrue();
    assertThat(recovered.exitValue())
        .as(Files.readString(directory.resolve("recovered.log")))
        .isZero();
    assertThat(count("commands")).isEqualTo(2);
    assertThat(count("orders")).isEqualTo(2);
    assertThat(count("trades")).isEqualTo(1);
    assertThat(count("outbox")).isEqualTo(2);
    balance(BUYER, "TQUOTE", "900", "0");
    balance(BUYER, "TBASE", "1", "0");
    balance(SELLER, "TQUOTE", "100", "0");
    balance(SELLER, "TBASE", "9", "0");
    assertLedgerAndReservations();
  }

  private Process start(String mode, String name) throws Exception {
    var builder =
        new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx256m",
            "-cp",
            System.getProperty("titan.test.runtime-classpath"),
            CrashRecoveryProcess.class.getName(),
            mode);
    String url = System.getenv("TEST_DB_URL");
    builder
        .environment()
        .put("DB_URL", url + (url.contains("?") ? "&" : "?") + "ApplicationName=titan-crash-test");
    builder.environment().put("DB_USER", System.getenv("TEST_DB_USER"));
    builder.environment().put("DB_PASSWORD", System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
    Process child =
        builder
            .redirectErrorStream(true)
            .redirectOutput(directory.resolve(name + ".log").toFile())
            .start();
    children.add(child);
    return child;
  }

  private void kill(Process child) throws Exception {
    child.destroyForcibly();
    assertThat(child.waitFor(10, TimeUnit.SECONDS)).as("자식 JVM 강제 종료").isTrue();
    waitUntil(
        () ->
            sql.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE"
                        + " application_name='titan-crash-test' AND datname=current_database()",
                    Integer.class)
                == 0,
        null);
  }

  private void waitForMarker(Process child, String name, String marker) throws Exception {
    Path output = directory.resolve(name + ".log");
    try {
      waitUntil(
          () -> {
            try {
              return Files.readString(output).contains(marker);
            } catch (java.io.IOException error) {
              throw new RuntimeException(error);
            }
          },
          child);
    } catch (AssertionError error) {
      throw new AssertionError(Files.readString(output), error);
    }
  }

  private void waitUntil(BooleanSupplier condition, Process child) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
      if (child != null) assertThat(child.isAlive()).as("중단 지점까지 자식 JVM 실행 유지").isTrue();
      Thread.sleep(20);
    }
    assertThat(condition.getAsBoolean()).as("지정한 중단 지점 도달").isTrue();
  }
}
