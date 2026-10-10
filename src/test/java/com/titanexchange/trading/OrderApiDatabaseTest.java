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
      "titan.trading.response-wait-millis=100"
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

  String token(String subject, String scope) throws Exception {
    return token(subject, scope, ISSUER, "titan-test", Instant.now().plusSeconds(300), KEY);
  }

  String token(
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
}
