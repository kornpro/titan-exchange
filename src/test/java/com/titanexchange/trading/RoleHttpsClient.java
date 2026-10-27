package com.titanexchange.trading;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.time.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import tools.jackson.databind.json.JsonMapper;

/** 외부 서비스 대신 이번 JVM에서만 HTTPS JWKS를 제공하고 실제 고객 API를 호출합니다. */
final class RoleHttpsClient implements AutoCloseable {
  static final String ISSUER = "https://localhost:18444/realms/titan-demo";
  static final String AUDIENCE = "role-rehearsal";
  private KeyPair key;
  private String keyId = "test-key";
  private volatile byte[] publishedKeys;
  private volatile boolean unavailable;
  private volatile CountDownLatch delayedResponse;
  private final AtomicInteger delayedRequests = new AtomicInteger();
  private final ExecutorService jwksWorkers = Executors.newFixedThreadPool(4);
  private final HttpsServer jwks;
  private final AtomicInteger keyRequests = new AtomicInteger();
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(3))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private final JsonMapper json = JsonMapper.builder().build();
  private String base;
  private final boolean restartAlertReceiver =
      Boolean.getBoolean("titan.test.jwks-alert-receiver-restart");
  private PersistentAlertReceiver persistentReceiver;
  private final boolean loseAlertResponse =
      Boolean.getBoolean("titan.test.jwks-alert-response-loss") || restartAlertReceiver;
  private final boolean retryAlert =
      Boolean.getBoolean("titan.test.jwks-alert-retry") || loseAlertResponse;
  private final java.util.concurrent.ConcurrentMap<String, String> processedAlerts =
      new java.util.concurrent.ConcurrentHashMap<>();
  private final java.util.List<java.util.Map<String, String>> alertReceipts =
      new java.util.concurrent.CopyOnWriteArrayList<>();

  RoleHttpsClient() throws Exception {
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    key = generator.generateKeyPair();
    var store = KeyStore.getInstance("PKCS12");
    char[] password = System.getProperty("server.ssl.key-store-password").toCharArray();
    try (var input = Files.newInputStream(Path.of(System.getProperty("server.ssl.key-store")))) {
      store.load(input, password);
    }
    var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    managers.init(store, password);
    var tls = SSLContext.getInstance("TLS");
    tls.init(managers.getKeyManagers(), null, null);
    jwks = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    jwks.setExecutor(jwksWorkers);
    jwks.setHttpsConfigurator(new HttpsConfigurator(tls));
    publishKeys(publicKey(key, keyId));
    jwks.createContext(
        "/jwks",
        exchange -> {
          keyRequests.incrementAndGet();
          try (exchange) {
            CountDownLatch gate = delayedResponse;
            if (gate != null) {
              delayedRequests.incrementAndGet();
              try {
                if (!gate.await(20, TimeUnit.SECONDS)) return;
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
              }
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if (unavailable) {
              exchange.sendResponseHeaders(503, -1);
            } else {
              byte[] body = publishedKeys;
              exchange.sendResponseHeaders(200, body.length);
              exchange.getResponseBody().write(body);
            }
          }
        });
    jwks.createContext(
        "/alerts",
        exchange -> {
          try (exchange) {
            String rawBody =
                new String(
                    exchange.getRequestBody().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            var body = json.readTree(rawBody);
            var headers = exchange.getRequestHeaders();
            alertReceipts.add(
                Map.of(
                    "alertId", body.get("alertId").asText(),
                    "sourceId", body.get("sourceId").asText(),
                    "kind", body.get("kind").asText(),
                    "key", headers.getFirst("Idempotency-Key"),
                    "root", headers.getFirst("X-Root-UUID"),
                    "parent", headers.getFirst("X-Parent-UUID"),
                    "execution", headers.getFirst("X-Header-Token"),
                    "body", rawBody,
                    "receivedNanos", Long.toString(System.nanoTime())));
            boolean firstAttempt = alertReceipts.size() == 1;
            if (loseAlertResponse || !retryAlert || !firstAttempt) {
              String previous =
                  processedAlerts.putIfAbsent(headers.getFirst("Idempotency-Key"), rawBody);
              if (previous != null && !previous.equals(rawBody)) {
                exchange.sendResponseHeaders(409, -1);
                return;
              }
            }
            if (loseAlertResponse && firstAttempt) {
              // 처리 결과를 남긴 뒤 5초 클라이언트 제한보다 오래 응답을 보류합니다.
              // 성공/실패 응답 헤더를 보내지 않고 연결을 닫습니다.
              try {
                Thread.sleep(8_000);
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
              }
              return;
            }
            exchange.sendResponseHeaders(retryAlert && firstAttempt ? 503 : 204, -1);
          }
        });
    jwks.start();
  }

  String jwksUrl() {
    return "https://localhost:" + jwks.getAddress().getPort() + "/jwks";
  }

  String alertUrl() throws Exception {
    if (restartAlertReceiver) {
      if (persistentReceiver == null) persistentReceiver = new PersistentAlertReceiver();
      return persistentReceiver.url();
    }
    return "https://localhost:" + jwks.getAddress().getPort() + "/alerts";
  }

  void verifyScheduledAlert(org.springframework.jdbc.core.JdbcTemplate sql, PlaceOrder request)
      throws Exception {
    int before =
        sql.queryForObject(
            "SELECT count(*) FROM exchange.operational_alerts WHERE kind='JWKS_FETCH_FAILURE'",
            Integer.class);
    String unknownId = "alert-probe-key";
    String bearer =
        token(
            1,
            "orders:read orders:write",
            ISSUER,
            AUDIENCE,
            Instant.now().plusSeconds(300),
            key,
            unknownId);
    unavailable = true;
    try {
      for (int attempt = 0; attempt < 3; attempt++)
        expect(send("POST", "/v1/orders", orderBody(request), bearer), 401);
      // 스케줄러를 직접 호출하지 않고 실제 10초 주기의 저장·전송을 기다립니다.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(retryAlert ? 120 : 40);
      int expectedReceipts = retryAlert ? 2 : 1;
      boolean failedAttemptObserved = false;
      boolean processedBeforeAckObserved = false;
      boolean sent = false;
      while (System.nanoTime() < deadline) {
        refreshReceiver();
        int completed =
            sql.queryForObject(
                "SELECT count(*) FROM exchange.operational_alerts WHERE kind='JWKS_FETCH_FAILURE'"
                    + " AND sent_at IS NOT NULL",
                Integer.class);
        if (retryAlert && alertReceipts.size() == 1) {
          String alertId = alertReceipts.getFirst().get("alertId");
          int pending =
              sql.queryForObject(
                  "SELECT count(*) FROM exchange.operational_alerts WHERE id=CAST(? AS uuid) AND"
                      + " attempt_count=1 AND sent_at IS NULL",
                  Integer.class,
                  alertId);
          if (pending == 1) {
            failedAttemptObserved = true;
            if (processedAlerts.containsKey(alertId)) processedBeforeAckObserved = true;
          }
        }
        if (completed == before + 1 && alertReceipts.size() == expectedReceipts) {
          sent = true;
          break;
        }
        Thread.sleep(200);
      }
      if (restartAlertReceiver && !persistentReceiver.restarted())
        throw new IllegalStateException("receiver did not restart");
      if (!sent) throw new IllegalStateException("scheduled JWKS alert was not delivered");
      if (retryAlert) {
        if (!failedAttemptObserved)
          throw new IllegalStateException("failed attempt was not pending");
        var first = alertReceipts.getFirst();
        var second = alertReceipts.getLast();
        for (String field :
            new String[] {"alertId", "sourceId", "kind", "key", "root", "parent", "body"}) {
          if (!first.get(field).equals(second.get(field)))
            throw new IllegalStateException("retry changed alert field: " + field);
        }
        if (first.get("execution").equals(second.get("execution")))
          throw new IllegalStateException("retry reused execution UUID");
        UUID.fromString(first.get("execution"));
        long gap =
            Long.parseLong(second.get("receivedNanos"))
                - Long.parseLong(first.get("receivedNanos"));
        if (gap < TimeUnit.SECONDS.toNanos(55))
          throw new IllegalStateException("retry did not wait for the real retry interval");
      }
      if (loseAlertResponse && !processedBeforeAckObserved)
        throw new IllegalStateException(
            "receiver processing before acknowledgement was not observed");
      if (processedAlerts.size() != 1)
        throw new IllegalStateException("receiver did not apply exactly one logical effect");
      var receipt = alertReceipts.getLast();
      if (!receipt.get("kind").equals("JWKS_FETCH_FAILURE")
          || !receipt.get("alertId").equals(receipt.get("key"))
          || !receipt.get("alertId").equals(receipt.get("root"))
          || !receipt.get("root").equals(receipt.get("parent"))
          || receipt.get("root").equals(receipt.get("execution")))
        throw new IllegalStateException("alert identity or trace headers do not match");
      UUID.fromString(receipt.get("execution"));
      int matching =
          sql.queryForObject(
              "SELECT count(*) FROM exchange.operational_alerts WHERE id=CAST(? AS uuid) AND"
                  + " source_id=CAST(? AS uuid) AND attempt_count=? AND sent_at IS NOT NULL",
              Integer.class,
              receipt.get("alertId"),
              receipt.get("sourceId"),
              expectedReceipts);
      if (matching != 1)
        throw new IllegalStateException("received alert differs from stored alert");
      for (int attempt = 0; attempt < 3; attempt++)
        expect(send("POST", "/v1/orders", orderBody(request), bearer), 401);
      Thread.sleep(12_000);
      refreshReceiver();
      int total =
          sql.queryForObject(
              "SELECT count(*) FROM exchange.operational_alerts WHERE kind='JWKS_FETCH_FAILURE'",
              Integer.class);
      if (total != before + 1
          || alertReceipts.size() != expectedReceipts
          || processedAlerts.size() != 1)
        throw new IllegalStateException("cooldown did not suppress duplicate alert");
      if (restartAlertReceiver) verifyConflictingAlertBody(sql);
    } finally {
      unavailable = false;
    }
    publishKeys(publicKey(key, keyId), publicKey(key, unknownId));
    expect(send("GET", "/v1/commands/by-request-id/alert-recovery", null, bearer), 404);
  }

  private void verifyConflictingAlertBody(org.springframework.jdbc.core.JdbcTemplate sql)
      throws Exception {
    var receipt = alertReceipts.getLast();
    var effectsBefore = persistentReceiver.effects();
    var modifiedBefore = persistentReceiver.effectModifiedTimes();
    int acceptedBefore = persistentReceiver.receipts().size();
    String rowSql =
        "SELECT to_jsonb(a)::text FROM exchange.operational_alerts a WHERE id=CAST(? AS uuid)";
    String alertBefore = sql.queryForObject(rowSql, String.class, receipt.get("alertId"));
    String changedBody =
        json.writeValueAsString(
            Map.of(
                "alertId",
                receipt.get("alertId"),
                "kind",
                receipt.get("kind"),
                "sourceId",
                UUID.randomUUID().toString()));
    expect(sendReceiverProbe(receipt, changedBody), 409);
    if (!persistentReceiver.effects().equals(effectsBefore)
        || !persistentReceiver.effectModifiedTimes().equals(modifiedBefore)
        || persistentReceiver.receipts().size() != acceptedBefore)
      throw new IllegalStateException("conflicting body changed receiver state");

    // 충돌을 거절한 뒤에도 원래 본문의 정상 재전송은 계속 허용해야 합니다.
    expect(sendReceiverProbe(receipt, receipt.get("body")), 204);
    if (!persistentReceiver.effects().equals(effectsBefore)
        || !persistentReceiver.effectModifiedTimes().equals(modifiedBefore)
        || persistentReceiver.receipts().size() != acceptedBefore + 1)
      throw new IllegalStateException("valid replay did not preserve original effect");
    verifyConcurrentAlertRequests(receipt, false);
    verifyConcurrentAlertRequests(receipt, true);
    if (!alertBefore.equals(sql.queryForObject(rowSql, String.class, receipt.get("alertId"))))
      throw new IllegalStateException("receiver probe changed sender alert state");
  }

  private void verifyConcurrentAlertRequests(Map<String, String> original, boolean conflicting)
      throws Exception {
    var effectsBefore = persistentReceiver.effects();
    var modifiedBefore = persistentReceiver.effectModifiedTimes();
    int receiptsBefore = persistentReceiver.receipts().size();
    String key = UUID.randomUUID().toString();
    String batch = UUID.randomUUID().toString();
    var receipt = new HashMap<>(original);
    receipt.put("key", key);
    receipt.put("root", key);
    receipt.put("parent", key);
    String bodyA =
        json.writeValueAsString(
            Map.of(
                "alertId",
                key,
                "kind",
                original.get("kind"),
                "sourceId",
                UUID.randomUUID().toString()));
    String bodyB =
        conflicting
            ? json.writeValueAsString(
                Map.of(
                    "alertId",
                    key,
                    "kind",
                    original.get("kind"),
                    "sourceId",
                    UUID.randomUUID().toString()))
            : bodyA;
    var bodies = List.of(bodyA, bodyB, bodyA, bodyB);
    var responses = new ArrayList<HttpResponse<String>>();
    try (var workers = Executors.newFixedThreadPool(4)) {
      var pending = new ArrayList<java.util.concurrent.Future<HttpResponse<String>>>();
      for (String body : bodies) {
        pending.add(workers.submit(() -> sendReceiverProbe(receipt, body, batch)));
      }
      for (var response : pending) responses.add(response.get(20, TimeUnit.SECONDS));
    }
    var effectsAfter = persistentReceiver.effects();
    String winner = effectsAfter.get(key);
    if (!bodyA.equals(winner) && !bodyB.equals(winner))
      throw new IllegalStateException("concurrent requests did not store an expected body");
    for (int i = 0; i < bodies.size(); i++) {
      expect(responses.get(i), bodies.get(i).equals(winner) ? 204 : 409);
    }
    int accepted = conflicting ? 2 : 4;
    var receiptsAfter = persistentReceiver.receipts();
    long creations =
        receiptsAfter.stream()
            .filter(row -> key.equals(row.get("key")) && "true".equals(row.get("created")))
            .count();
    long matching =
        receiptsAfter.stream()
            .filter(row -> key.equals(row.get("key")) && winner.equals(row.get("body")))
            .count();
    if (effectsAfter.size() != effectsBefore.size() + 1
        || creations != 1
        || matching != accepted
        || receiptsAfter.size() != receiptsBefore + accepted)
      throw new IllegalStateException(
          "concurrent requests did not produce exactly one stored effect");
    effectsAfter.remove(key);
    var modifiedAfter = persistentReceiver.effectModifiedTimes();
    modifiedAfter.remove(key + ".json");
    if (!effectsAfter.equals(effectsBefore) || !modifiedAfter.equals(modifiedBefore))
      throw new IllegalStateException("concurrent requests changed an earlier effect");
  }

  private HttpResponse<String> sendReceiverProbe(Map<String, String> receipt, String body)
      throws Exception {
    return sendReceiverProbe(receipt, body, null);
  }

  private HttpResponse<String> sendReceiverProbe(
      Map<String, String> receipt, String body, String batch) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(persistentReceiver.url()))
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", receipt.get("key"))
            .header("X-Root-UUID", receipt.get("root"))
            .header("X-Parent-UUID", receipt.get("parent"))
            .header("X-Header-Token", UUID.randomUUID().toString())
            .POST(HttpRequest.BodyPublishers.ofString(body));
    if (batch != null) request.header("X-Test-Concurrent-Batch", batch);
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private void refreshReceiver() throws Exception {
    if (persistentReceiver == null) return;
    persistentReceiver.restartIfCrashed();
    alertReceipts.clear();
    alertReceipts.addAll(persistentReceiver.receipts());
    processedAlerts.clear();
    processedAlerts.putAll(persistentReceiver.effects());
  }

  void connect(int port) {
    base = "https://localhost:" + port;
  }

  boolean fetchedKeys() {
    return keyRequests.get() > 0;
  }

  private String subject(int actor) {
    return "10000000-0000-0000-0000-00000000000" + actor;
  }

  private String token(
      int actor, String scope, String issuer, String audience, Instant expires, KeyPair signingKey)
      throws Exception {
    return token(actor, scope, issuer, audience, expires, signingKey, keyId);
  }

  private String token(
      int actor,
      String scope,
      String issuer,
      String audience,
      Instant expires,
      KeyPair signingKey,
      String signingKeyId)
      throws Exception {
    var claims =
        new JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience(audience)
            .subject(subject(actor))
            .expirationTime(Date.from(expires))
            .claim("scope", scope)
            .build();
    var jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKeyId).build(), claims);
    jwt.sign(new RSASSASigner(signingKey.getPrivate()));
    return jwt.serialize();
  }

  private String token(int actor) throws Exception {
    return token(
        actor, "orders:write orders:read", ISSUER, AUDIENCE, Instant.now().plusSeconds(300), key);
  }

  private HttpResponse<String> send(String method, String path, String body, String token)
      throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create(base + path))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json");
    if (token != null) builder.header("Authorization", "Bearer " + token);
    builder.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body));
    return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  private String orderBody(PlaceOrder request) {
    return json.writeValueAsString(
        Map.of(
            "requestId",
            request.requestId(),
            "market",
            "TBASE-TQUOTE",
            "side",
            request.side().name(),
            "type",
            "LIMIT",
            "timeInForce",
            "GTC",
            "price",
            request.price().toPlainString(),
            "quantity",
            request.quantity().toPlainString()));
  }

  OrderOutcome place(PlaceOrder request) throws Exception {
    return complete(
        "/v1/orders",
        orderBody(request),
        request.requestId(),
        (int) request.actorId().getLeastSignificantBits());
  }

  OrderOutcome cancel(CancelOrder request) throws Exception {
    return complete(
        "/v1/orders/" + request.orderId() + "/cancel",
        json.writeValueAsString(Map.of("requestId", request.requestId())),
        request.requestId(),
        (int) request.actorId().getLeastSignificantBits());
  }

  private OrderOutcome complete(String path, String body, String requestId, int actor)
      throws Exception {
    String token = token(actor);
    var response = send("POST", path, body, token);
    if (response.statusCode() == 202) {
      for (int attempt = 0; attempt < 100; attempt++) {
        response = send("GET", "/v1/commands/by-request-id/" + requestId, null, token);
        if (response.statusCode() != 404) break;
        Thread.sleep(50);
      }
    }
    expect(response, 200);
    return json.readValue(response.body(), OrderOutcome.class);
  }

  long verifyColdJwksFailureAndDelay(PlaceOrder request) throws Exception {
    if (keyRequests.get() != 0)
      throw new IllegalStateException("JWKS was fetched before cold test");
    String bearer = token(1);
    unavailable = true;
    try {
      expect(send("POST", "/v1/orders", orderBody(request), bearer), 401);
      if (keyRequests.get() == 0)
        throw new IllegalStateException("cold JWKS failure was not requested");
    } finally {
      unavailable = false;
    }
    // 성공한 키 응답이 한 번도 없으므로 캐시는 아직 비어 있습니다.
    var gate = new CountDownLatch(1);
    delayedResponse = gate;
    long began = System.nanoTime();
    long millis;
    try {
      expect(send("POST", "/v1/orders", orderBody(request), bearer), 401);
      millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);
      if (delayedRequests.get() == 0 || millis < 2000 || millis > 9000)
        throw new IllegalStateException("JWKS response timeout was not observed within bounds");
    } finally {
      delayedResponse = null;
      gate.countDown();
    }
    int beforeRecovery = keyRequests.get();
    expect(send("GET", "/v1/commands/by-request-id/cold-recovery", null, bearer), 404);
    if (keyRequests.get() <= beforeRecovery)
      throw new IllegalStateException("cold recovery did not fetch JWKS");
    return millis;
  }

  void verifyAuthRejections(PlaceOrder request) throws Exception {
    String body = orderBody(request);
    expect(send("POST", "/v1/orders", body, null), 401);
    expect(send("POST", "/v1/orders", body, "malformed"), 401);
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    expect(
        send(
            "POST",
            "/v1/orders",
            body,
            token(
                1,
                "orders:write",
                ISSUER,
                AUDIENCE,
                Instant.now().plusSeconds(300),
                generator.generateKeyPair())),
        401);
    expect(
        send(
            "POST",
            "/v1/orders",
            body,
            token(1, "orders:write", ISSUER, AUDIENCE, Instant.now().minusSeconds(300), key)),
        401);
    expect(
        send(
            "POST",
            "/v1/orders",
            body,
            token(
                1,
                "orders:write",
                "https://wrong.invalid",
                AUDIENCE,
                Instant.now().plusSeconds(300),
                key)),
        401);
    expect(
        send(
            "POST",
            "/v1/orders",
            body,
            token(
                1, "orders:write", ISSUER, "wrong-audience", Instant.now().plusSeconds(300), key)),
        401);
    expect(
        send(
            "POST",
            "/v1/orders",
            body,
            token(1, "orders:read", ISSUER, AUDIENCE, Instant.now().plusSeconds(300), key)),
        403);
    expect(send("POST", "/v1/orders", body, token(9)), 403);
  }

  private String publicKey(KeyPair pair, String id) {
    return new RSAKey.Builder((RSAPublicKey) pair.getPublic()).keyID(id).build().toJSONString();
  }

  private void publishKeys(String... keys) {
    publishedKeys =
        ("{\"keys\":[" + String.join(",", keys) + "]}")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
  }

  void verifyRotationAndOutage(PlaceOrder rejectedRequest) throws Exception {
    String lookup = "/v1/commands/by-request-id/rotation-read-only";
    String oldToken = token(1);
    expect(send("GET", lookup, null, oldToken), 404);
    int beforeOutage = keyRequests.get();
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    KeyPair nextKey = generator.generateKeyPair();
    String nextId = "rotated-key";
    String nextToken =
        token(
            1,
            "orders:write orders:read",
            ISSUER,
            AUDIENCE,
            Instant.now().plusSeconds(300),
            nextKey,
            nextId);
    unavailable = true;
    try {
      // 이미 검증해 캐시에 있는 키는 짧은 장애 동안 계속 사용할 수 있습니다.
      expect(send("GET", lookup, null, oldToken), 404);
      if (keyRequests.get() != beforeOutage)
        throw new IllegalStateException("cached key unexpectedly fetched");
      expect(send("POST", "/v1/orders", orderBody(rejectedRequest), nextToken), 401);
      if (keyRequests.get() <= beforeOutage)
        throw new IllegalStateException("unknown key did not fetch JWKS");
    } finally {
      unavailable = false;
    }
    // 기존 키와 새 키를 함께 제공하는 교체 구간입니다. 앱·디코더는 재시작하지 않습니다.
    publishKeys(publicKey(key, keyId), publicKey(nextKey, nextId));
    int beforeRotation = keyRequests.get();
    expect(send("GET", lookup, null, nextToken), 404);
    if (keyRequests.get() <= beforeRotation)
      throw new IllegalStateException("new key was not refreshed");
    expect(send("GET", lookup, null, oldToken), 404);
    verifyKeyRemoval(oldToken, nextToken, nextKey, nextId, rejectedRequest);
    key = nextKey;
    keyId = nextId;
    // 이후 실제 주문도 유지된 새 키를 사용합니다.
  }

  private void verifyKeyRemoval(
      String oldToken, String nextToken, KeyPair nextKey, String nextId, PlaceOrder rejectedRequest)
      throws Exception {
    String lookup = "/v1/commands/by-request-id/key-removal-read-only";
    // 서버에서 지워도 앱 캐시에 남아 있는 기존 키는 즉시 사라지지 않습니다.
    publishKeys(publicKey(nextKey, nextId));
    int beforeRemoval = keyRequests.get();
    expect(send("GET", lookup, null, oldToken), 404);
    if (keyRequests.get() != beforeRemoval)
      throw new IllegalStateException("removed key was not served from cache");

    // 처음 보는 키 C를 게시하고 사용하여 실제 JWKS 재조회를 유도합니다.
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    KeyPair refreshKey = generator.generateKeyPair();
    String refreshId = "refresh-key";
    publishKeys(publicKey(nextKey, nextId), publicKey(refreshKey, refreshId));
    String refreshToken =
        token(
            1,
            "orders:read",
            ISSUER,
            AUDIENCE,
            Instant.now().plusSeconds(300),
            refreshKey,
            refreshId);
    expect(send("GET", lookup, null, refreshToken), 404);
    if (keyRequests.get() <= beforeRemoval)
      throw new IllegalStateException("key removal did not refresh JWKS");

    // 같은 기존 토큰으로 정상 주문을 보내도 갱신된 키 집합에 없으면 거절해야 합니다.
    expect(send("POST", "/v1/orders", orderBody(rejectedRequest), oldToken), 401);
    expect(send("GET", lookup, null, nextToken), 404);
    expect(send("GET", lookup, null, refreshToken), 404);
  }

  void verifyCacheExpiry(PlaceOrder rejectedRequest) throws Exception {
    String lookup = "/v1/commands/by-request-id/cache-expiry-read-only";
    // 토큰 만료와 공개키 캐시 만료를 구분하기 위해 토큰은 15분간 유효하게 만듭니다.
    String bearer =
        token(1, "orders:read orders:write", ISSUER, AUDIENCE, Instant.now().plusSeconds(900), key);
    expect(send("GET", lookup, null, bearer), 404);
    int beforeExpiry = keyRequests.get();
    unavailable = true;
    try {
      expect(send("GET", lookup, null, bearer), 404);
      if (keyRequests.get() != beforeExpiry)
        throw new IllegalStateException("expected cached key before expiry");
      // 운영 디코더의 기본 5분 TTL을 그대로 둡니다. 시계나 캐시를 조작하지 않습니다.
      for (int minute = 0; minute < 5; minute++) {
        Thread.sleep(60_000);
        System.out.println("JWKS cache expiry wait: " + (minute + 1) + "/5 minutes");
      }
      Thread.sleep(5_000);
      expect(send("POST", "/v1/orders", orderBody(rejectedRequest), bearer), 401);
      if (keyRequests.get() <= beforeExpiry)
        throw new IllegalStateException("expired cache did not fetch JWKS");
    } finally {
      unavailable = false;
    }
    int beforeRecovery = keyRequests.get();
    expect(send("GET", lookup, null, bearer), 404);
    if (keyRequests.get() <= beforeRecovery)
      throw new IllegalStateException("expired cache did not recover with a fresh fetch");
  }

  void verifyOrderOwnership(UUID orderId) throws Exception {
    expect(send("GET", "/v1/orders/" + orderId, null, token(1)), 200);
    expect(send("GET", "/v1/orders/" + orderId, null, token(2)), 404);
  }

  private void expect(HttpResponse<String> response, int expected) {
    if (response.statusCode() != expected)
      throw new IllegalStateException(
          "HTTPS status " + response.statusCode() + ", expected " + expected);
  }

  @Override
  public void close() {
    if (persistentReceiver != null) persistentReceiver.close();
    jwks.stop(0);
    jwksWorkers.shutdownNow();
    http.close();
  }
}
