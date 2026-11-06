package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class EngineFailoverProcessDatabaseTest extends TradingDatabaseSupport {
  @TempDir Path directory;
  private final List<Process> children = new ArrayList<>();
  private final List<String> routers = new ArrayList<>();
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();

  @AfterEach
  void stopChildren() throws Exception {
    for (var child : children)
      if (child.isAlive()) {
        child.destroyForcibly();
        assertThat(child.waitFor(15, TimeUnit.SECONDS)).isTrue();
      }
    for (String router : routers) docker("rm", "-f", "-v", router);
    until(
        () ->
            sql.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE application_name LIKE"
                        + " 'titan-ha-test-%'",
                    Integer.class)
                == 0);
  }

  @Test
  void alreadyRunningStandbyTakesOverAfterCommittedOwnerIsKilled() throws Exception {
    exercise("after", 1);
  }

  @Test
  void uncommittedOrderRollsBackAndStandbyAcceptsSameRequest() throws Exception {
    exercise("before", 0);
  }

  @Test
  void populatedBookRecoversAndRetriesKeepOneHundredOrders() throws Exception {
    Process first = start("a");
    until(() -> ready("a") == 200);
    start("b");
    until(() -> ready("b") == 503);
    for (int index = 0; index < 100; index++) {
      request("a", "seed-" + index, "BUY", "", "1");
      assertThat(response("a", "seed-" + index).getProperty("code")).isEqualTo("ORDER_ACCEPTED");
    }
    long started = System.nanoTime();
    first.destroyForcibly();
    assertThat(first.waitFor(15, TimeUnit.SECONDS)).isTrue();
    until(() -> ready("b") == 200);
    long recoveredMillis = (System.nanoTime() - started) / 1_000_000;
    for (int index = 0; index < 100; index++) {
      request("b", "seed-" + index, "BUY", "", "1");
      assertThat(response("b", "seed-" + index).getProperty("code")).isEqualTo("ORDER_ACCEPTED");
    }
    assertThat(count("commands")).isEqualTo(100);
    balance(BUYER, "TQUOTE", "900", "100");
    request("b", "sell", "SELL", "", "1");
    assertThat(response("b", "sell").getProperty("code")).isEqualTo("ORDER_ACCEPTED");
    assertThat(count("trades")).isEqualTo(1);
    balance(BUYER, "TQUOTE", "900", "99");
    assertLedgerAndReservations();
    System.out.println(
        "HA_POPULATED_RECOVERY activeOrders=100 retryRequests=100 recoveryMillis="
            + recoveredMillis);
  }

  private void exercise(String mode, int committed) throws Exception {
    Process first = start("a");
    until(() -> ready("a") == 200);
    Process second = start("b");
    until(() -> ready("b") == 503);
    assertThat(second.isAlive()).isTrue();
    int firstRouter = startRouter();
    int router = startRouter();
    until(() -> route(firstRouter).equals("node_a"));
    until(() -> route(router).equals("node_a"));
    // 진입점 하나가 꺼져도 다른 주소는 같은 담당 엔진에 연결합니다.
    String failedRouter = routers.removeFirst();
    docker("rm", "-f", "-v", failedRouter);
    assertThat(route(firstRouter)).isEmpty();
    assertThat(route(router)).isEqualTo("node_a");
    long epoch = sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class);
    request("b", "standby-reject", "BUY", "");
    Properties rejected = response("b", "standby-reject");
    assertThat(rejected.getProperty("error")).isNotNull();
    request("a", "same", "BUY", mode);
    until(() -> Files.exists(directory.resolve("a/paused")));
    assertThat(count("commands")).isEqualTo(committed);
    String original =
        committed == 1
            ? sql.queryForObject("SELECT id::text FROM exchange.commands", String.class)
            : null;
    long started = System.nanoTime();
    first.destroyForcibly();
    assertThat(first.waitFor(15, TimeUnit.SECONDS)).isTrue();
    until(() -> ready("b") == 200);
    until(() -> route(router).equals("node_b"));
    long takeoverMillis = (System.nanoTime() - started) / 1_000_000;
    assertThat(sql.queryForObject("SELECT epoch FROM exchange.engine_state", Long.class))
        .isGreaterThan(epoch);
    request("b", "same", "BUY", "");
    Properties retry = response("b", "same");
    assertThat(retry.getProperty("code")).isEqualTo("ORDER_ACCEPTED");
    if (original != null) assertThat(retry.getProperty("command")).isEqualTo(original);
    request("b", "sell", "SELL", "");
    assertThat(response("b", "sell").getProperty("code")).isEqualTo("ORDER_ACCEPTED");
    assertThat(count("commands")).isEqualTo(2);
    assertThat(count("trades")).isEqualTo(1);
    assertThat(count("outbox")).isEqualTo(2);
    balance(BUYER, "TQUOTE", "900", "0");
    balance(BUYER, "TBASE", "1", "0");
    balance(SELLER, "TQUOTE", "100", "0");
    assertLedgerAndReservations();
    // 이전 노드를 다시 켜도 현재 담당자의 세대를 빼앗지 않습니다.
    first = start("c");
    until(() -> ready("c") == 503);
    assertThat(ready("b")).isEqualTo(200);
    assertThat(route(router)).isEqualTo("node_b");
    System.out.println(
        "HA_PROCESS_FAILOVER mode="
            + mode
            + " takeoverMillis="
            + takeoverMillis
            + " confirmedCommands=2 duplicateTrades=0");
  }

  private int startRouter() throws Exception {
    String config =
        Files.readString(Path.of("dev/ha/haproxy.cfg"))
            .replace(
                "host.docker.internal:18481",
                "host.docker.internal:" + Files.readString(directory.resolve("a/port")))
            .replace(
                "host.docker.internal:18482",
                "host.docker.internal:" + Files.readString(directory.resolve("b/port")));
    Path file = directory.resolve("haproxy.cfg");
    Files.writeString(file, config);
    String name = "titan-ha-router-" + UUID.randomUUID().toString().replace("-", "");
    docker(
        "create",
        "--name",
        name,
        "--memory",
        "128m",
        "--add-host",
        "host.docker.internal:host-gateway",
        "-p",
        "127.0.0.1::8080",
        "-v",
        file + ":/usr/local/etc/haproxy/haproxy.cfg:ro",
        "haproxy:3.2-alpine");
    routers.add(name);
    docker("start", name);
    return Integer.parseInt(docker("port", name, "8080/tcp").strip().split(":")[1]);
  }

  private String docker(String... args) throws Exception {
    List<String> command = new ArrayList<>();
    command.add("docker");
    command.addAll(List.of(args));
    Path log = directory.resolve("docker-" + UUID.randomUUID() + ".txt");
    Process process =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    try {
      assertThat(process.waitFor(30, TimeUnit.SECONDS)).as(command.toString()).isTrue();
      assertThat(process.exitValue()).as(Files.readString(log)).isZero();
      return Files.readString(log);
    } finally {
      if (process.isAlive()) process.destroyForcibly();
    }
  }

  private String route(int port) {
    try {
      return http.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/markets"))
                  .timeout(Duration.ofSeconds(2))
                  .build(),
              HttpResponse.BodyHandlers.discarding())
          .headers()
          .firstValue("X-Titan-Node")
          .orElse("");
    } catch (Exception error) {
      return "";
    }
  }

  private Process start(String name) throws Exception {
    Path node = directory.resolve(name);
    Files.createDirectories(node);
    var builder =
        new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx256m",
            "-cp",
            System.getProperty("titan.test.runtime-classpath"),
            FailoverNodeProcess.class.getName(),
            node.toString());
    String url = System.getenv("TEST_DB_URL");
    builder
        .environment()
        .put(
            "DB_URL",
            url + (url.contains("?") ? "&" : "?") + "ApplicationName=titan-ha-test-" + name);
    builder.environment().put("DB_USER", System.getenv("TEST_DB_USER"));
    builder.environment().put("DB_PASSWORD", System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
    var child =
        builder
            .redirectErrorStream(true)
            .redirectOutput(directory.resolve(name + ".log").toFile())
            .start();
    children.add(child);
    return child;
  }

  private int ready(String name) {
    try {
      int port = Integer.parseInt(Files.readString(directory.resolve(name + "/port")));
      return http.send(
              HttpRequest.newBuilder(
                      URI.create("http://127.0.0.1:" + port + "/actuator/health/readiness"))
                  .timeout(Duration.ofSeconds(2))
                  .build(),
              HttpResponse.BodyHandlers.discarding())
          .statusCode();
    } catch (Exception error) {
      return 0;
    }
  }

  private void request(String node, String key, String side, String mode) throws Exception {
    request(node, key, side, mode, "100");
  }

  private void request(String node, String key, String side, String mode, String price)
      throws Exception {
    var properties = new Properties();
    properties.setProperty("price", price);
    properties.setProperty("key", key);
    properties.setProperty("side", side);
    properties.setProperty("mode", mode);
    Path pending = directory.resolve(node + "/" + key + ".pending");
    try (var writer = Files.newBufferedWriter(pending)) {
      properties.store(writer, "Synthetic command");
    }
    Files.move(
        pending, directory.resolve(node + "/" + key + ".request"), StandardCopyOption.ATOMIC_MOVE);
  }

  private Properties response(String node, String key) throws Exception {
    Path path = directory.resolve(node + "/" + key + ".response");
    until(() -> Files.exists(path));
    var answer = new Properties();
    try (var reader = Files.newBufferedReader(path)) {
      answer.load(reader);
    }
    return answer;
  }

  private void until(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (System.nanoTime() < deadline) {
      if (condition.getAsBoolean()) return;
      Thread.sleep(50);
    }
    {
      StringBuilder logs = new StringBuilder();
      try (var paths = Files.list(directory)) {
        for (Path log : paths.filter(p -> p.toString().endsWith(".log")).toList())
          logs.append(Files.readString(log));
      }
      fail("HA 상태 전환 시간 초과: " + logs);
    }
  }
}
