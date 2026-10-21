package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.*;
import com.titanexchange.config.CustomerJwtConfiguration;
import java.net.URI;
import java.net.http.*;
import java.security.*;
import java.security.interfaces.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.security.oauth2.jwt.*;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "titan.security.enabled=true", "titan.security.issuer=https://issuer.test",
      "titan.security.jwk-set-uri=https://issuer.test/jwks", "titan.security.audience=titan-test",
      "titan.trading.response-wait-millis=100", "titan.trading.queue-capacity=1"
    })
@Import(OrderApiDatabaseTest.JwtTestConfiguration.class)
class OrderApiDatabaseTest extends TradingDatabaseSupport {
  static final KeyPair KEY = key();
  static final String ISSUER = "https://issuer.test";

  @TestConfiguration(proxyBeanMethods = false)
  static class JwtTestConfiguration {
    @Bean
    @Primary
    JwtDecoder testJwtDecoder() {
      var decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEY.getPublic()).build();
      decoder.setJwtValidator(CustomerJwtConfiguration.validator(ISSUER, "titan-test"));
      return decoder;
    }
  }

  @LocalServerPort int port;
  @Autowired TradingEngine engine;
  HttpClient client;
  JsonMapper json = JsonMapper.builder().build();

  @BeforeEach
  void startHttp() {
    sql.update("UPDATE exchange.principals SET issuer=?", ISSUER);
    client = HttpClient.newHttpClient();
    engine.start();
  }

  @AfterEach
  void closeHttp() {
    engine.stop();
    client.close();
  }

  static KeyPair key() {
    try {
      var generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (Exception error) {
      throw new IllegalStateException(error);
    }
  }

  static String token(String subject, String scope) throws Exception {
    return token(subject, scope, ISSUER, "titan-test", Instant.now().plusSeconds(300), KEY);
  }

  static String token(
      String subject, String scope, String issuer, String audience, Instant expiry, KeyPair key)
      throws Exception {
    var claims =
        new JWTClaimsSet.Builder()
            .issuer(issuer)
            .subject(subject)
            .issueTime(Date.from(Instant.now()))
            .claim("scope", scope);
    if (audience != null) claims.audience(audience);
    if (expiry != null) claims.expirationTime(Date.from(expiry));
    var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
    jwt.sign(new RSASSASigner((RSAPrivateKey) key.getPrivate()));
    return jwt.serialize();
  }

  HttpResponse<String> send(String method, String path, String body, String token)
      throws Exception {
    var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    if (token != null) builder.header("Authorization", "Bearer " + token);
    if (body != null) builder.header("Content-Type", "application/json");
    builder.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body));
    return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  String place(String key) {
    return "{\"requestId\":\""
        + key
        + "\",\"market\":\"TBASE-TQUOTE\",\"side\":\"BUY\",\"type\":\"LIMIT\",\"timeInForce\":\"GTC\",\"price\":\"100\",\"quantity\":\"1\"}";
  }

  HttpResponse<String> finalResult(HttpResponse<String> response, String requestId, String token)
      throws Exception {
    if (response.statusCode() != 202) return response;
    for (int i = 0; i < 100; i++) {
      var result = send("GET", "/v1/commands/by-request-id/" + requestId, null, token);
      if (result.statusCode() != 404) return result;
      Thread.sleep(20);
    }
    throw new AssertionError("요청 결과가 확정되지 않았습니다.");
  }

  @Test
  void signedCustomerCanPlaceQueryCancelAndReplayWithSeparateUuids() throws Exception {
    String auth = token("buyer", "orders:write orders:read");
    var first = send("POST", "/v1/orders", place("buy"), auth);
    String root = first.headers().firstValue("X-Header-Token").orElseThrow();
    var placed = finalResult(first, "buy", auth);
    assertThat(placed.statusCode()).isEqualTo(200);
    var result = json.readTree(placed.body());
    assertThat(result.path("rootUuid").asString()).isEqualTo(root);
    assertThat(result.path("uuid").asString()).isNotEqualTo(root);
    String id = result.path("orderId").asString();
    assertThat(send("GET", "/v1/orders/" + id, null, auth).statusCode()).isEqualTo(200);
    var canceled =
        finalResult(
            send("POST", "/v1/orders/" + id + "/cancel", "{\"requestId\":\"cancel\"}", auth),
            "cancel",
            auth);
    assertThat(canceled.statusCode()).isEqualTo(200);
    assertThat(canceled.body()).contains("ORDER_CANCELED");
    var replay = finalResult(send("POST", "/v1/orders", place("buy"), auth), "buy", auth);
    assertThat(json.readTree(replay.body())).isEqualTo(result);
    assertThat(send("GET", "/v1/orders/" + id, null, auth).body()).contains("CANCELED");
    balance(BUYER, "TQUOTE", "1000", "0");
    assertLedgerAndReservations();
  }

  @Test
  void missingForgedExpiredWrongIssuerAndWrongAudienceTokensAreDenied() throws Exception {
    assertThat(send("POST", "/v1/orders", place("x"), null).statusCode()).isEqualTo(401);
    List<String> bad =
        List.of(
            "not.a.jwt",
            token(
                "buyer",
                "orders:write",
                ISSUER,
                "titan-test",
                Instant.now().plusSeconds(300),
                key()),
            token(
                "buyer",
                "orders:write",
                ISSUER,
                "titan-test",
                Instant.now().minusSeconds(300),
                KEY),
            token(
                "buyer",
                "orders:write",
                "https://wrong.test",
                "titan-test",
                Instant.now().plusSeconds(300),
                KEY),
            token("buyer", "orders:write", ISSUER, "wrong", Instant.now().plusSeconds(300), KEY),
            token("buyer", "orders:write", ISSUER, "titan-test", null, KEY),
            token("buyer", "orders:write", ISSUER, null, Instant.now().plusSeconds(300), KEY),
            token(null, "orders:write", ISSUER, "titan-test", Instant.now().plusSeconds(300), KEY));
    for (String auth : bad)
      assertThat(send("POST", "/v1/orders", place("bad"), auth).statusCode()).isEqualTo(401);
    assertThat(count("commands")).isZero();
  }

  @Test
  void scopesAndRegisteredEnabledCustomerAreRequired() throws Exception {
    assertThat(send("POST", "/v1/orders", place("a"), token("buyer", "orders:read")).statusCode())
        .isEqualTo(403);
    assertThat(
            send("POST", "/v1/orders", place("b"), token("unknown", "orders:write")).statusCode())
        .isEqualTo(403);
    sql.update("UPDATE exchange.principals SET enabled=false WHERE id=?", BUYER_ACTOR);
    assertThat(send("POST", "/v1/orders", place("c"), token("buyer", "orders:write")).statusCode())
        .isEqualTo(403);
    assertThat(count("commands")).isZero();
  }

  @Test
  void anotherCustomerCannotReadOrCancelOrderOrReadCommand() throws Exception {
    String buyer = token("buyer", "orders:write orders:read");
    String seller = token("seller", "orders:write orders:read");
    var placed = finalResult(send("POST", "/v1/orders", place("buy"), buyer), "buy", buyer);
    String id = json.readTree(placed.body()).path("orderId").asString();
    assertThat(send("GET", "/v1/orders/" + id, null, seller).statusCode()).isEqualTo(404);
    assertThat(send("GET", "/v1/commands/by-request-id/buy", null, seller).statusCode())
        .isEqualTo(404);
    var denied = send("POST", "/v1/orders/" + id + "/cancel", "{\"requestId\":\"other\"}", seller);
    // 접수 응답이 202이면 조회는 확정 결과 자체를 200으로 반환합니다.
    var outcome = finalResult(denied, "other", seller);
    assertThat(outcome.body()).contains("ORDER_NOT_FOUND");
    assertThat(denied.statusCode()).isIn(404, 202);
    balance(BUYER, "TQUOTE", "900", "100");
  }

  @Test
  void invalidPayloadAndConflictingKeyDoNotCreateAnotherOrder() throws Exception {
    String auth = token("buyer", "orders:write orders:read");
    assertThat(
            send("POST", "/v1/orders", place("x").replace("\"100\"", "\"1e2\""), auth).statusCode())
        .isEqualTo(400);
    assertThat(send("POST", "/v1/orders", place("x").replace("LIMIT", "MARKET"), auth).statusCode())
        .isEqualTo(400);
    finalResult(send("POST", "/v1/orders", place("buy"), auth), "buy", auth);
    assertThat(
            send("POST", "/v1/orders", place("buy").replace("\"100\"", "\"101\""), auth)
                .statusCode())
        .isEqualTo(409);
    assertThat(count("orders")).isEqualTo(1);
  }

  @Test
  void engineUnavailableReturns503AndLeavesDatabaseUntouched() throws Exception {
    engine.stop();
    var response = send("POST", "/v1/orders", place("buy"), token("buyer", "orders:write"));
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.body()).contains("ENGINE_NOT_READY", "rootUuid", "uuid");
    assertThat(count("commands")).isZero();
  }

  @Test
  void waitingTimeoutReturns202AndOriginalKeyEventuallyHasOneResult() throws Exception {
    String auth = token("buyer", "orders:write orders:read");
    try (var connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (var statement = connection.createStatement()) {
        statement.execute("SELECT * FROM exchange.engine_state FOR UPDATE");
      }
      var response = send("POST", "/v1/orders", place("slow"), auth);
      assertThat(response.statusCode()).isEqualTo(202);
      assertThat(response.body()).contains("RESULT_PENDING", "slow");
      connection.commit();
      var result = finalResult(response, "slow", auth);
      assertThat(result.body()).contains("ORDER_ACCEPTED");
      finalResult(send("POST", "/v1/orders", place("slow"), auth), "slow", auth);
      assertThat(count("orders")).isEqualTo(1);
    }
  }

  @Test
  void fullQueueAndPendingResponsesCanBeRetriedWithoutDuplicateOrders() throws Exception {
    String auth = token("buyer", "orders:write orders:read");
    HttpResponse<String> active;
    HttpResponse<String> queued;
    try (var blocker = dataSource.getConnection()) {
      blocker.setAutoCommit(false);
      try (var statement = blocker.createStatement()) {
        statement.execute("SELECT id FROM exchange.engine_state WHERE id=1 FOR UPDATE");
      }
      active = send("POST", "/v1/orders", place("slow-active"), auth);
      assertThat(active.statusCode()).isEqualTo(202);
      assertThat(active.body()).contains("RESULT_PENDING");
      // 첫 요청이 큐에서 꺼내져 DB 잠금을 기다리는 상태를 확인합니다.
      long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
      while (sql.queryForObject(
                  "SELECT count(*) FROM pg_stat_activity WHERE datname=current_database()"
                      + " AND wait_event_type='Lock' AND query LIKE '%engine_state%FOR UPDATE%'",
                  Integer.class)
              == 0
          && System.nanoTime() < deadline) Thread.sleep(10);
      assertThat(
              sql.queryForObject(
                  "SELECT count(*) FROM pg_stat_activity WHERE datname=current_database()"
                      + " AND wait_event_type='Lock' AND query LIKE '%engine_state%FOR UPDATE%'",
                  Integer.class))
          .isEqualTo(1);
      assertThat(send("GET", "/v1/commands/by-request-id/slow-active", null, auth).statusCode())
          .isEqualTo(404);

      queued = send("POST", "/v1/orders", place("queued"), auth);
      assertThat(queued.statusCode()).isEqualTo(202);
      // 이미 접수된 요청의 재전송이 거절돼도 원래 요청은 계속 처리됩니다.
      var retry = send("POST", "/v1/orders", place("slow-active"), auth);
      assertThat(retry.statusCode()).isEqualTo(503);
      assertThat(retry.body()).contains("QUEUE_FULL");
      var rejected = send("POST", "/v1/orders", place("not-yet-accepted"), auth);
      assertThat(rejected.statusCode()).isEqualTo(503);
      assertThat(rejected.body()).contains("QUEUE_FULL");
      assertThat(count("commands")).isZero();
      assertThat(count("orders")).isZero();
      blocker.rollback();
    }
    var first = finalResult(active, "slow-active", auth);
    var second = finalResult(queued, "queued", auth);
    assertThat(first.statusCode()).isEqualTo(200);
    assertThat(second.statusCode()).isEqualTo(200);
    assertThat(count("orders")).isEqualTo(2);
    assertThat(send("GET", "/v1/commands/by-request-id/not-yet-accepted", null, auth).statusCode())
        .isEqualTo(404);
    var replay =
        finalResult(send("POST", "/v1/orders", place("slow-active"), auth), "slow-active", auth);
    assertThat(json.readTree(replay.body())).isEqualTo(json.readTree(first.body()));
    var accepted =
        finalResult(
            sendAfterQueueHasRoom(place("not-yet-accepted"), auth), "not-yet-accepted", auth);
    assertThat(accepted.statusCode()).isEqualTo(200);
    assertThat(count("commands")).isEqualTo(3);
    assertThat(count("orders")).isEqualTo(3);
    assertThat(count("outbox")).isEqualTo(3);
    balance(BUYER, "TQUOTE", "700", "300");
    assertLedgerAndReservations();
  }

  private HttpResponse<String> sendAfterQueueHasRoom(String body, String auth) throws Exception {
    for (int attempt = 0; attempt < 50; attempt++) {
      var response = send("POST", "/v1/orders", body, auth);
      if (response.statusCode() != 503 || !response.body().contains("QUEUE_FULL")) return response;
      Thread.sleep(20); // 테스트용 짧은 대기. 요청 번호와 본문은 바꾸지 않습니다.
    }
    throw new AssertionError("큐 포화가 해소되지 않았습니다.");
  }

  @Test
  void listEndpointsRequireReadScopeAndKeepCursorFilters() throws Exception {
    String auth = token("buyer", "orders:write orders:read");
    for (int i = 0; i < 3; i++)
      finalResult(send("POST", "/v1/orders", place("list-" + i), auth), "list-" + i, auth);
    // 같은 기간을 다음 페이지에도 그대로 사용합니다.
    String range =
        "?from="
            + Instant.now().minusSeconds(60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
            + "&to="
            + Instant.now().plusSeconds(60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    var first = send("GET", "/v1/orders" + range + "&size=2&status=OPEN", null, auth);
    assertThat(first.statusCode()).isEqualTo(200);
    var body = json.readTree(first.body());
    assertThat(body.path("items").size()).isEqualTo(2);
    assertThat(body.path("hasNext").asBoolean()).isTrue();
    String cursor = body.path("nextCursor").asString();
    var second =
        send("GET", "/v1/orders" + range + "&size=2&status=OPEN&cursor=" + cursor, null, auth);
    assertThat(second.statusCode()).isEqualTo(200);
    assertThat(json.readTree(second.body()).path("items").size()).isEqualTo(1);
    assertThat(
            send("GET", "/v1/orders" + range + "&status=CANCELED&cursor=" + cursor, null, auth)
                .statusCode())
        .isEqualTo(400);
    assertThat(send("GET", "/v1/orders", null, auth).statusCode()).isEqualTo(400);
    assertThat(send("GET", "/v1/orders" + range + "&side=INVALID", null, auth).statusCode())
        .isEqualTo(400);
    assertThat(send("GET", "/v1/orders?from=invalid&to=invalid", null, auth).statusCode())
        .isEqualTo(400);
    assertThat(send("GET", "/v1/orders" + range, null, token("buyer", "orders:write")).statusCode())
        .isEqualTo(403);
    assertThat(send("GET", "/v1/trades" + range, null, null).statusCode()).isEqualTo(401);
    assertThat(send("GET", "/v1/trades" + range, null, auth).statusCode()).isEqualTo(200);
    var other = send("GET", "/v1/orders" + range, null, token("seller", "orders:read"));
    assertThat(json.readTree(other.body()).path("items").size()).isZero();
  }

  @Test
  void balanceApiRequiresItsOwnScopeAndReturnsOnlyCustomerAssets() throws Exception {
    String auth = token("buyer", "balances:read");
    assertThat(send("GET", "/v1/balances", null, null).statusCode()).isEqualTo(401);
    assertThat(send("GET", "/v1/balances", null, token("buyer", "orders:read")).statusCode())
        .isEqualTo(403);
    assertThat(send("GET", "/v1/balances", null, token("unknown", "balances:read")).statusCode())
        .isEqualTo(403);
    var first = send("GET", "/v1/balances?size=1", null, auth);
    assertThat(first.statusCode()).isEqualTo(200);
    var page = json.readTree(first.body());
    assertThat(page.path("items").get(0).path("asset").asString()).isEqualTo("TBASE");
    assertThat(page.path("items").get(0).path("total").isString()).isTrue();
    String cursor = page.path("nextCursor").asString();
    var second = send("GET", "/v1/balances?size=1&cursor=" + cursor, null, auth);
    assertThat(second.statusCode()).isEqualTo(200);
    assertThat(json.readTree(second.body()).path("hasNext").asBoolean()).isFalse();
    assertThat(send("GET", "/v1/balances?size=201", null, auth).statusCode()).isEqualTo(400);
    assertThat(send("GET", "/v1/balances?cursor=invalid", null, auth).statusCode()).isEqualTo(400);
    engine.stop();
    assertThat(send("GET", "/v1/balances", null, auth).statusCode()).isEqualTo(200);
  }

  void withdrawalRules() {
    sql.execute(
        "INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('SIM',true) ON CONFLICT(code)"
            + " DO UPDATE SET enabled=true");
    sql.execute(
        "INSERT INTO exchange.asset_transfer_rules VALUES"
            + " ('TQUOTE','SIM',1,3,3,1,1000,1,CURRENT_TIMESTAMP)");
  }

  HttpResponse<String> withdrawalResult(HttpResponse<String> response, String key, String auth)
      throws Exception {
    if (response.statusCode() != 202) return response;
    for (int i = 0; i < 100; i++) {
      var result = send("GET", "/v1/withdrawals/results/" + key, null, auth);
      if (result.statusCode() != 404) return result;
      Thread.sleep(20);
    }
    throw new AssertionError("출금 결과 미확정");
  }

  @Test
  void withdrawalHttpScopesOwnershipResultIsolationAndCancel() throws Exception {
    withdrawalRules();
    String auth = token("buyer", "withdrawals:write withdrawals:read");
    String body =
        "{\"requestId\":\"withdraw\",\"asset\":\"TQUOTE\",\"address\":\"sim-recipient\",\"memo\":\"\",\"amount\":\"10\"}";
    assertThat(send("POST", "/v1/withdrawals", body, null).statusCode()).isEqualTo(401);
    assertThat(send("POST", "/v1/withdrawals", body, token("buyer", "orders:write")).statusCode())
        .isEqualTo(403);
    var result = withdrawalResult(send("POST", "/v1/withdrawals", body, auth), "withdraw", auth);
    assertThat(result.statusCode()).isEqualTo(200);
    String id = json.readTree(result.body()).path("withdrawalId").asString();
    assertThat(send("GET", "/v1/withdrawals/" + id, null, auth).statusCode()).isEqualTo(200);
    assertThat(
            send("GET", "/v1/withdrawals/" + id, null, token("seller", "withdrawals:read"))
                .statusCode())
        .isEqualTo(404);
    assertThat(
            send(
                    "GET",
                    "/v1/withdrawals/results/withdraw",
                    null,
                    token("seller", "withdrawals:read"))
                .statusCode())
        .isEqualTo(404);
    assertThat(
            send("GET", "/v1/commands/by-request-id/withdraw", null, token("buyer", "orders:read"))
                .statusCode())
        .isEqualTo(404);
    assertThat(
            send("GET", "/v1/withdrawals/" + id, null, token("buyer", "orders:read")).statusCode())
        .isEqualTo(403);
    assertThat(send("GET", "/v1/withdrawals", null, auth).statusCode()).isEqualTo(400);
    var canceled =
        withdrawalResult(
            send(
                "POST",
                "/v1/withdrawals/" + id + "/cancel",
                "{\"requestId\":\"cancel-withdraw\"}",
                auth),
            "cancel-withdraw",
            auth);
    assertThat(json.readTree(canceled.body()).path("status").asString()).isEqualTo("CANCELED");
    balance(BUYER, "TQUOTE", "1000", "0");
  }

  @Test
  void pendingWithdrawalCanBeRecoveredByItsRequestKey() throws Exception {
    withdrawalRules();
    String auth = token("buyer", "withdrawals:write withdrawals:read");
    String body =
        "{\"requestId\":\"pending-withdraw\",\"asset\":\"TQUOTE\",\"address\":\"sim-recipient\",\"memo\":\"\",\"amount\":\"10\"}";
    HttpResponse<String> response;
    try (var connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (var statement = connection.createStatement()) {
        statement
            .executeQuery("SELECT id FROM exchange.engine_state WHERE id=1 FOR UPDATE")
            .close();
      }
      response = send("POST", "/v1/withdrawals", body, auth);
      assertThat(response.statusCode()).isEqualTo(202);
      assertThat(send("GET", "/v1/withdrawals/results/pending-withdraw", null, auth).statusCode())
          .isEqualTo(404);
      connection.rollback();
    }
    var result = withdrawalResult(response, "pending-withdraw", auth);
    assertThat(json.readTree(result.body()).path("code").asString())
        .isEqualTo("WITHDRAWAL_REQUESTED");
    var replay =
        withdrawalResult(send("POST", "/v1/withdrawals", body, auth), "pending-withdraw", auth);
    assertThat(replay.body()).isEqualTo(result.body());
    balance(BUYER, "TQUOTE", "989", "11");
  }

  @Test
  void depositReadRequiresScopeAndOwnerWithoutPublicCreditEndpoint() throws Exception {
    withdrawalRules();
    UUID system = uuid(90);
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'SYSTEM','test','deposit-api')",
        system);
    sql.update(
        "INSERT INTO exchange.deposit_addresses(id,account_id,asset_code,network_code,address,memo)"
            + " VALUES(gen_random_uuid(),?,'TQUOTE','SIM','sim-api','')",
        BUYER);
    var deposit =
        engine
            .submit(
                new ObserveDeposit(
                    system,
                    "api-deposit",
                    "TQUOTE",
                    "api-tx",
                    0,
                    "sim-api",
                    "",
                    new java.math.BigDecimal("10"),
                    1,
                    true))
            .await(java.time.Duration.ofSeconds(5));
    String path = "/v1/deposits/" + deposit.depositId();
    assertThat(send("GET", path, null, null).statusCode()).isEqualTo(401);
    assertThat(send("GET", path, null, token("buyer", "orders:read")).statusCode()).isEqualTo(403);
    assertThat(send("GET", path, null, token("buyer", "deposits:read")).statusCode())
        .isEqualTo(200);
    assertThat(send("GET", path, null, token("seller", "deposits:read")).statusCode())
        .isEqualTo(404);
    assertThat(send("GET", "/v1/deposits", null, token("buyer", "deposits:read")).statusCode())
        .isEqualTo(400);
    var from =
        java.time.Instant.now()
            .minusSeconds(3600)
            .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    var to = from.plusSeconds(7200);
    var list =
        send(
            "GET",
            "/v1/deposits?from=" + from + "&to=" + to,
            null,
            token("buyer", "deposits:read"));
    assertThat(list.statusCode()).isEqualTo(200);
    assertThat(list.body()).contains(deposit.depositId().toString());
    assertThat(send("POST", "/v1/deposits", "{}", token("buyer", "deposits:read")).statusCode())
        .isEqualTo(403);
    balance(BUYER, "TQUOTE", "1000", "0");
  }
}
