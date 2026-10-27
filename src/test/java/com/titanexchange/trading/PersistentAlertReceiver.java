package com.titanexchange.trading;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import tools.jackson.databind.json.JsonMapper;

/** 시험 전용 별도 JVM. 처리 기록은 디스크에 두고 첫 처리 직후 응답 없이 종료합니다. */
public final class PersistentAlertReceiver implements AutoCloseable {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final DatabaseAlertInbox database = DatabaseAlertInbox.fromEnvironment();
  private final Path directory;
  private final int port;
  private Process process;
  private boolean restarted;

  PersistentAlertReceiver() throws Exception {
    directory =
        Files.createTempDirectory(Path.of(System.getProperty("user.dir")), "alert-receiver-");
    Files.createDirectory(directory.resolve("effects"));
    Files.createDirectory(directory.resolve("receipts"));
    try (var socket = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      port = socket.getLocalPort();
    }
    try {
      start(true);
    } catch (Exception failure) {
      close();
      throw failure;
    }
  }

  String url() {
    return "https://localhost:" + port + "/alerts";
  }

  private void start(boolean crash) throws Exception {
    Files.deleteIfExists(directory.resolve("ready"));
    process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx96m",
                "-Dserver.ssl.key-store=" + System.getProperty("server.ssl.key-store"),
                "-Dserver.ssl.key-store-password="
                    + System.getProperty("server.ssl.key-store-password"),
                "-cp",
                System.getProperty("java.class.path"),
                PersistentAlertReceiver.class.getName(),
                directory.toString(),
                Integer.toString(port),
                Boolean.toString(crash),
                Long.toString(ProcessHandle.current().pid()))
            .redirectErrorStream(true)
            .redirectOutput(
                ProcessBuilder.Redirect.appendTo(directory.resolve("receiver.log").toFile()))
            .start();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (!Files.exists(directory.resolve("ready"))) {
      if (!process.isAlive() || System.nanoTime() > deadline)
        throw new IllegalStateException("receiver did not become ready");
      Thread.sleep(100);
    }
  }

  void restartIfCrashed() throws Exception {
    if (process.isAlive() || restarted) return;
    if (process.exitValue() != 23 || effects().size() != 1)
      throw new IllegalStateException("receiver did not stop after durable processing");
    long previousPid = process.pid();
    start(false);
    if (process.pid() == previousPid)
      throw new IllegalStateException("receiver process was not replaced");
    restarted = true;
  }

  boolean restarted() {
    return restarted;
  }

  List<Map<String, String>> receipts() throws Exception {
    List<Map<String, String>> result = new ArrayList<>();
    try (var files = Files.list(directory.resolve("receipts"))) {
      for (Path file : files.filter(p -> p.toString().endsWith(".json")).toList()) {
        Map<String, String> row = new HashMap<>();
        var node = JSON.readTree(Files.readString(file));
        for (String key :
            new String[] {
              "alertId",
              "sourceId",
              "kind",
              "key",
              "root",
              "parent",
              "execution",
              "body",
              "receivedNanos",
              "created"
            }) row.put(key, node.get(key).asText());
        result.add(row);
      }
    }
    result.sort(Comparator.comparingLong(row -> Long.parseLong(row.get("receivedNanos"))));
    return result;
  }

  Map<String, String> effects() throws Exception {
    if (database != null) return database.effects();
    Map<String, String> result = new HashMap<>();
    try (var files = Files.list(directory.resolve("effects"))) {
      for (Path file : files.filter(p -> p.toString().endsWith(".json")).toList())
        result.put(file.getFileName().toString().replace(".json", ""), Files.readString(file));
    }
    return result;
  }

  Map<String, String> effectVersions() throws Exception {
    if (database != null) return database.effectVersions();
    Map<String, String> result = new HashMap<>();
    try (var files = Files.list(directory.resolve("effects"))) {
      for (Path file : files.filter(p -> p.toString().endsWith(".json")).toList())
        result.put(
            file.getFileName().toString().replace(".json", ""),
            Files.getLastModifiedTime(file).toString());
    }
    return result;
  }

  @Override
  public void close() {
    if (process == null) return;
    process.destroy();
    try {
      if (!process.waitFor(3, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        process.waitFor(3, TimeUnit.SECONDS);
      }
    } catch (InterruptedException interrupted) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
    }
  }

  private static void persist(Path target, String value) throws Exception {
    Path temporary = target.resolveSibling(UUID.randomUUID() + ".tmp");
    try (var channel =
        FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      var bytes = ByteBuffer.wrap(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      while (bytes.hasRemaining()) channel.write(bytes);
      channel.force(true);
    }
    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
  }

  // 시험 수신처 한 JVM 안에서 확인과 저장을 하나의 구간으로 묶습니다.
  // 201: 최초 저장, 204: 같은 본문 재수신, 409: 다른 본문 충돌.
  private static synchronized int storeEffect(Path effect, String body) throws Exception {
    if (Files.exists(effect)) {
      return Files.readString(effect).equals(body) ? 204 : 409;
    }
    persist(effect, body);
    return 201;
  }

  public static void main(String[] args) throws Exception {
    DatabaseAlertInbox database = DatabaseAlertInbox.fromEnvironment();
    Path directory = Path.of(args[0]);
    int port = Integer.parseInt(args[1]);
    boolean crash = Boolean.parseBoolean(args[2]);
    long owner = Long.parseLong(args[3]);
    // 부모 검증 프로세스가 중단되어도 시험 서버가 남지 않게 합니다.
    Thread.ofPlatform()
        .daemon()
        .start(
            () -> {
              while (ProcessHandle.of(owner).map(ProcessHandle::isAlive).orElse(false)) {
                try {
                  Thread.sleep(1000);
                } catch (InterruptedException ignored) {
                  return;
                }
              }
              Runtime.getRuntime().halt(0);
            });
    var store = KeyStore.getInstance("PKCS12");
    char[] password = System.getProperty("server.ssl.key-store-password").toCharArray();
    try (var input = Files.newInputStream(Path.of(System.getProperty("server.ssl.key-store")))) {
      store.load(input, password);
    }
    var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    managers.init(store, password);
    var tls = SSLContext.getInstance("TLS");
    tls.init(managers.getKeyManagers(), null, null);
    var server = HttpsServer.create(new InetSocketAddress("127.0.0.1", port), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(tls));
    server.setExecutor(Executors.newFixedThreadPool(4));
    var concurrentBatches = new ConcurrentHashMap<String, CountDownLatch>();
    server.createContext(
        "/alerts",
        exchange -> {
          try (exchange) {
            String body =
                new String(
                    exchange.getRequestBody().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            var parsed = JSON.readTree(body);
            var headers = exchange.getRequestHeaders();
            String key = UUID.fromString(headers.getFirst("Idempotency-Key")).toString();
            Path effect = directory.resolve("effects").resolve(key + ".json");
            // 시험 전용 장벽: 네 HTTP 처리 스레드가 모두 도착해야 저장을 시작합니다.
            String batch = headers.getFirst("X-Test-Concurrent-Batch");
            if (batch != null) {
              var arrivals =
                  concurrentBatches.computeIfAbsent(batch, ignored -> new CountDownLatch(4));
              arrivals.countDown();
              if (!arrivals.await(10, TimeUnit.SECONDS)) {
                exchange.sendResponseHeaders(503, -1);
                return;
              }
            }
            int stored;
            if (database == null) {
              stored = storeEffect(effect, body);
            } else {
              // receive가 반환될 때 DB 커밋이 끝납니다. 응답은 아직 보내지 않았습니다.
              var outcome = database.receive(UUID.fromString(key), body);
              if (outcome == DatabaseAlertInbox.Result.CREATED) stored = 201;
              else if (outcome == DatabaseAlertInbox.Result.DUPLICATE) stored = 204;
              else stored = 409;
            }
            if (stored == 409) {
              exchange.sendResponseHeaders(409, -1);
              return;
            }
            var receipt =
                Map.of(
                    "alertId",
                    parsed.get("alertId").asText(),
                    "sourceId",
                    parsed.get("sourceId").asText(),
                    "kind",
                    parsed.get("kind").asText(),
                    "key",
                    key,
                    "root",
                    headers.getFirst("X-Root-UUID"),
                    "parent",
                    headers.getFirst("X-Parent-UUID"),
                    "execution",
                    headers.getFirst("X-Header-Token"),
                    "body",
                    body,
                    "created",
                    Boolean.toString(stored == 201),
                    "receivedNanos",
                    Long.toString(TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis())));
            persist(
                directory.resolve("receipts").resolve(UUID.randomUUID() + ".json"),
                JSON.writeValueAsString(receipt));
            if (crash) Runtime.getRuntime().halt(23);
            exchange.sendResponseHeaders(204, -1);
          } catch (Exception failure) {
            System.err.println("RECEIVER_FAILED type=" + failure.getClass().getSimpleName());
          }
        });
    server.start();
    Files.writeString(directory.resolve("ready"), Long.toString(ProcessHandle.current().pid()));
  }
}
