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
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import tools.jackson.databind.json.JsonMapper;

/** 외부 서비스 대신 이번 JVM에서만 HTTPS JWKS를 제공하고 실제 고객 API를 호출합니다. */
final class RoleHttpsClient implements AutoCloseable {
  static final String ISSUER = "https://localhost:18444/realms/titan-demo";
  static final String AUDIENCE = "role-rehearsal";
  private final KeyPair key;
  private final HttpsServer jwks;
  private final AtomicInteger keyRequests = new AtomicInteger();
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(3))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private final JsonMapper json = JsonMapper.builder().build();
  private String base;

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
    jwks.setHttpsConfigurator(new HttpsConfigurator(tls));
    String publicKey =
        new RSAKey.Builder((RSAPublicKey) key.getPublic()).keyID("test-key").build().toJSONString();
    byte[] body =
        ("{\"keys\":[" + publicKey + "]}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
    jwks.createContext(
        "/jwks",
        exchange -> {
          keyRequests.incrementAndGet();
          try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
          }
        });
    jwks.start();
  }

  String jwksUrl() {
    return "https://localhost:" + jwks.getAddress().getPort() + "/jwks";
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
    var claims =
        new JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience(audience)
            .subject(subject(actor))
            .expirationTime(Date.from(expires))
            .claim("scope", scope)
            .build();
    var jwt =
        new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-key").build(), claims);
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
    jwks.stop(0);
    http.close();
  }
}
