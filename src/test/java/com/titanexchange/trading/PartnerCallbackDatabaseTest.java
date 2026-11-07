package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.*;
import com.titanexchange.matching.Side;
import com.titanexchange.partner.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyStore;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@SpringBootTest(
    properties = {
      "titan.partner.callback-hosts=localhost",
      "titan.partner.callback-secrets={\"v1\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\",\"v2\":\"AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=\"}"
    })
class PartnerCallbackDatabaseTest extends TradingDatabaseSupport {
  @TempDir static Path certificates;
  static SSLContext serverTls, clientTls;
  @Autowired PartnerCallbackStore store;
  @Autowired PartnerCallbackKeys keys;
  @Autowired PartnerMapper mapper;
  HttpsServer receiver;
  HttpClient http;
  PartnerCallbackSender sender;
  PartnerCallbackWorker worker;
  UUID partner = uuid(801);
  final Map<String, String> received = new ConcurrentHashMap<>();
  final List<String> executions = new CopyOnWriteArrayList<>();
  final List<String> keyIds = new CopyOnWriteArrayList<>();
  final AtomicInteger response = new AtomicInteger(204);

  @BeforeAll
  static void tls() throws Exception {
    Path file = certificates.resolve("receiver.p12");
    String password = UUID.randomUUID().toString();
    Process process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair",
                "-alias",
                "receiver",
                "-keyalg",
                "RSA",
                "-keysize",
                "2048",
                "-validity",
                "2",
                "-dname",
                "CN=localhost",
                "-ext",
                "SAN=dns:localhost",
                "-storetype",
                "PKCS12",
                "-keystore",
                file.toString(),
                "-storepass",
                password,
                "-keypass",
                password)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
    assertThat(process.exitValue()).isZero();
    var keyStore = KeyStore.getInstance("PKCS12");
    try (var input = Files.newInputStream(file)) {
      keyStore.load(input, password.toCharArray());
    }
    var keyManager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keyManager.init(keyStore, password.toCharArray());
    serverTls = SSLContext.getInstance("TLS");
    serverTls.init(keyManager.getKeyManagers(), null, null);
    var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trust.init(keyStore);
    clientTls = SSLContext.getInstance("TLS");
    clientTls.init(null, trust.getTrustManagers(), null);
  }

  @BeforeEach
  void receiver() throws Exception {
    receiver = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    receiver.setHttpsConfigurator(new HttpsConfigurator(serverTls));
    receiver.createContext(
        "/hook",
        exchange -> {
          try {
            var headers = exchange.getRequestHeaders();
            String body =
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String event = headers.getFirst("Idempotency-Key"),
                key = headers.getFirst("X-Partner-Key-Id");
            long timestamp = Long.parseLong(headers.getFirst("X-Partner-Timestamp"));
            boolean valid =
                PartnerSignature.verify(
                    keys.key(key),
                    key,
                    timestamp,
                    event,
                    body,
                    headers.getFirst("X-Partner-Signature"),
                    Instant.now().getEpochSecond());
            if (!valid) {
              exchange.sendResponseHeaders(401, -1);
              return;
            }
            String previous = received.putIfAbsent(event, body);
            if (previous != null && !previous.equals(body)) {
              exchange.sendResponseHeaders(409, -1);
              return;
            }
            executions.add(headers.getFirst("X-Header-Token"));
            keyIds.add(key);
            // 금융 결과는 외부 요청 전에 이미 DB에 확정되어 있습니다.
            assertThat(
                    sql.queryForObject(
                        "SELECT count(*) FROM exchange.command_results WHERE command_id=?",
                        Integer.class,
                        UUID.fromString(event)))
                .isEqualTo(1);
            if (response.get() == 302)
              exchange.getResponseHeaders().set("Location", "https://localhost/ignored");
            exchange.sendResponseHeaders(response.get(), -1);
          } finally {
            exchange.close();
          }
        });
    receiver.start();
    http =
        HttpClient.newBuilder()
            .sslContext(clientTls)
            .connectTimeout(Duration.ofSeconds(1))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    var factory = new JdkClientHttpRequestFactory(http);
    factory.setReadTimeout(Duration.ofSeconds(2));
    sender = new PartnerCallbackSender(keys, RestClient.builder().requestFactory(factory).build());
    worker = new PartnerCallbackWorker(store, sender, 2);
    sql.update(
        "INSERT INTO"
            + " exchange.partners(id,code,principal_id,requests_per_minute,callback_url,callback_key_id)"
            + " VALUES(?,'callback-test',?,100,?,'v1')",
        partner,
        BUYER_ACTOR,
        "https://localhost:" + receiver.getAddress().getPort() + "/hook");
  }

  @AfterEach
  void close() {
    worker.stop();
    receiver.stop(0);
    http.close();
  }

  OrderOutcome seed() {
    return place(BUYER_ACTOR, "callback", Side.BUY, "100", "1");
  }

  String status() {
    return sql.queryForObject("SELECT status FROM exchange.partner_callbacks", String.class);
  }

  @Test
  void signedHttpsCallbackRetriesWithRotatedKeyAndStableEvent() {
    seed();
    response.set(503);
    assertThat(worker.runOnce()).isTrue();
    assertThat(status()).isEqualTo("RETRY");
    sql.update("UPDATE exchange.partners SET callback_key_id='v2' WHERE id=?", partner);
    sql.execute(
        "UPDATE exchange.partner_callbacks SET next_attempt_at=CURRENT_TIMESTAMP-INTERVAL '1"
            + " second'");
    response.set(204);
    assertThat(worker.runOnce()).isTrue();
    assertThat(status()).isEqualTo("SUCCEEDED");
    assertThat(received).hasSize(1);
    assertThat(keyIds).containsExactly("v1", "v2");
    assertThat(executions).doesNotHaveDuplicates();
    assertThat(count("partner_callback_attempts")).isEqualTo(2);
  }

  @Test
  void lostAcknowledgementAndExpiredOwnerCannotFinishAgain() {
    seed();
    var abandoned = store.claim();
    assertThat(sender.send(abandoned)).isEqualTo(204);
    sql.execute(
        "UPDATE exchange.partner_callbacks SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second'");
    var restarted = new PartnerCallbackStore(mapper, transactionManager);
    var reclaimed = restarted.claim();
    assertThat(reclaimed.owner()).isNotEqualTo(abandoned.owner());
    assertThat(restarted.finish(abandoned, 204)).isFalse();
    assertThat(sender.send(reclaimed)).isEqualTo(204);
    assertThat(restarted.finish(reclaimed, 204)).isTrue();
    assertThat(received).hasSize(1);
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.partner_callback_attempts WHERE outcome='UNKNOWN'",
                Integer.class))
        .isEqualTo(1);
    assertThat(executions).doesNotHaveDuplicates();
  }

  @Test
  void redirectIsNotFollowedAndExhaustedCrashBecomesFailed() {
    seed();
    response.set(302);
    assertThat(worker.runOnce()).isTrue();
    assertThat(status()).isEqualTo("FAILED");
    assertThat(received).hasSize(1);
    assertThat(mapper.retry(partner, UUID.fromString(received.keySet().iterator().next())))
        .isEqualTo(1);
    var claim = store.claim();
    sql.execute(
        "UPDATE exchange.partner_callbacks SET attempts=8,lease_until=CURRENT_TIMESTAMP-INTERVAL '1"
            + " second'");
    assertThat(store.claim()).isNull();
    assertThat(status()).isEqualTo("FAILED");
    assertThat(store.finish(claim, 204)).isFalse();
    assertThat(
            sql.queryForObject(
                "SELECT count(*) FROM exchange.partner_callback_attempts WHERE finished_at IS NULL",
                Integer.class))
        .isZero();
  }

  @Test
  void twoWorkersClaimOnlyOneEventAndBoundedVirtualWorkerStops() throws Exception {
    seed();
    try (var pool = Executors.newFixedThreadPool(2)) {
      var one = pool.submit(store::claim);
      var two = pool.submit(store::claim);
      var claims = Arrays.asList(one.get(), two.get());
      assertThat(claims.stream().filter(Objects::nonNull).count()).isEqualTo(1);
    }
    sql.execute(
        "UPDATE exchange.partner_callbacks SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second'");
    worker.start();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!status().equals("SUCCEEDED") && System.nanoTime() < deadline) Thread.sleep(50);
    worker.stop();
    assertThat(worker.isRunning()).isFalse();
    assertThat(status()).isEqualTo("SUCCEEDED");
    assertThat(received).hasSize(1);
  }
}
