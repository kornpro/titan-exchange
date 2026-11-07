package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import com.titanexchange.matching.Side;
import com.titanexchange.partner.*;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "titan.partner.enabled=true",
      "titan.partner.callback-hosts=localhost",
      "titan.partner.callback-secrets={\"v1\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\",\"v2\":\"AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=\"}",
      "titan.trading.response-wait-millis=1000"
    })
class PartnerApiDatabaseTest extends TradingDatabaseSupport {
  static final UUID ADMIN = uuid(71), ADMIN_PRINCIPAL = uuid(72);
  @Autowired PartnerManagementService management;
  @Autowired PartnerMapper partners;
  @Autowired TradingEngine engine;
  @LocalServerPort int port;
  HttpClient client;
  final JsonMapper json = JsonMapper.builder().build();
  PartnerManagementService.Created buyer, seller;
  PartnerManagementService.Issued buyerKey, sellerKey;

  @BeforeEach
  void partners() {
    sql.update(
        "INSERT INTO exchange.principals(id,kind,issuer,subject)"
            + " VALUES(?,'ADMIN','test','partner-admin')",
        ADMIN_PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admins(id,principal_id,display_name) VALUES(?,?,'test-admin')",
        ADMIN,
        ADMIN_PRINCIPAL);
    sql.update(
        "INSERT INTO exchange.admin_role_members(admin_id,role_id) SELECT ?,id FROM"
            + " exchange.admin_roles WHERE code='SUPERADMIN'",
        ADMIN);
    buyer =
        management.create(ADMIN, "partner-buyer", 1000, "https://localhost/hook", "v1", "시험 등록");
    seller =
        management.create(ADMIN, "partner-seller", 1000, "https://localhost/hook", "v1", "시험 등록");
    buyerKey = management.issue(ADMIN, buyer.partnerId(), true, true, 1, "시험 키");
    sellerKey = management.issue(ADMIN, seller.partnerId(), true, true, 1, "시험 키");
    sql.update(
        "INSERT INTO exchange.balances(account_id,account_kind,asset_code,available)"
            + " VALUES(?,'CUSTOMER','TQUOTE',1000),(?,'CUSTOMER','TBASE',0),(?,'CUSTOMER','TQUOTE',0),(?,'CUSTOMER','TBASE',10)",
        buyer.accountId(),
        buyer.accountId(),
        seller.accountId(),
        seller.accountId());
    client = HttpClient.newHttpClient();
    engine.start();
  }

  @AfterEach
  void stop() {
    engine.stop();
    if (client != null) client.close();
  }

  String order(String id, String side, String price) {
    return "{\"requestId\":\""
        + id
        + "\",\"market\":\"TBASE-TQUOTE\",\"side\":\""
        + side
        + "\",\"type\":\"LIMIT\",\"timeInForce\":\"GTC\",\"price\":\""
        + price
        + "\",\"quantity\":\"1\"}";
  }

  HttpResponse<String> request(String token, String method, String path, String body)
      throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10));
    if (token != null) builder.header("Authorization", "Bearer " + token);
    if (body != null) builder.header("Content-Type", "application/json");
    builder.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body));
    return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  String value(HttpResponse<String> response, String key) {
    return json.readTree(response.body()).get(key).asText();
  }

  @Test
  void partnerOrdersAreIsolatedIdempotentAndSettled() throws Exception {
    var first =
        request(buyerKey.token(), "POST", "/partner/v1/orders", order("same", "BUY", "100"));
    assertThat(first.statusCode()).isEqualTo(200);
    var repeat =
        request(buyerKey.token(), "POST", "/partner/v1/orders", order("same", "BUY", "100"));
    assertThat(value(repeat, "commandId")).isEqualTo(value(first, "commandId"));
    assertThat(
            request(buyerKey.token(), "POST", "/partner/v1/orders", order("same", "BUY", "101"))
                .statusCode())
        .isEqualTo(409);
    assertThat(
            request(sellerKey.token(), "GET", "/partner/v1/orders/" + value(first, "orderId"), null)
                .statusCode())
        .isEqualTo(404);
    assertThat(
            request(sellerKey.token(), "POST", "/partner/v1/orders", order("same", "SELL", "100"))
                .statusCode())
        .isEqualTo(200);
    assertThat(count("commands")).isEqualTo(2);
    assertThat(count("partner_callbacks")).isEqualTo(2);
    assertThat(count("trades")).isEqualTo(1);
    balance(buyer.accountId(), "TQUOTE", "900", "0");
    balance(seller.accountId(), "TQUOTE", "100", "0");
    assertLedgerAndReservations();
    assertThat(
            value(request(buyerKey.token(), "GET", "/partner/v1/results/same", null), "commandId"))
        .isEqualTo(value(first, "commandId"));
    assertThat(
            request(
                    sellerKey.token(),
                    "GET",
                    "/partner/v1/deliveries/" + value(first, "commandId"),
                    null)
                .statusCode())
        .isEqualTo(404);
    assertThat(request(buyerKey.token(), "GET", "/partner/v1/balances?size=1", null).body())
        .contains("\"hasNext\":true");
  }

  @Test
  void keyRotationRevocationScopesAndPartnerShutdown() throws Exception {
    assertThat(request(null, "GET", "/partner/v1/balances", null).statusCode()).isEqualTo(401);
    var readOnly = management.issue(ADMIN, buyer.partnerId(), true, false, 1, "읽기 전용");
    assertThat(
            request(readOnly.token(), "POST", "/partner/v1/orders", order("denied", "BUY", "100"))
                .statusCode())
        .isEqualTo(403);
    assertThat(request(readOnly.token(), "GET", "/partner/v1/balances", null).statusCode())
        .isEqualTo(200);
    var rotated = management.issue(ADMIN, buyer.partnerId(), true, true, 1, "교체 키");
    assertThat(request(buyerKey.token(), "GET", "/partner/v1/balances", null).statusCode())
        .isEqualTo(200);
    management.revoke(ADMIN, buyer.partnerId(), buyerKey.keyId(), "이전 키 폐기");
    assertThat(request(buyerKey.token(), "GET", "/partner/v1/balances", null).statusCode())
        .isEqualTo(401);
    assertThat(request(rotated.token(), "GET", "/partner/v1/balances", null).statusCode())
        .isEqualTo(200);
    sql.update(
        "UPDATE exchange.partner_keys SET valid_until=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE"
            + " id=?",
        readOnly.keyId());
    assertThat(request(readOnly.token(), "GET", "/partner/v1/balances", null).statusCode())
        .isEqualTo(401);
    management.enabled(ADMIN, buyer.partnerId(), false, "파트너 중지");
    assertThat(request(rotated.token(), "GET", "/partner/v1/balances", null).statusCode())
        .isEqualTo(401);
    engine.stop();
    assertThatThrownBy(() -> place(buyer.actorId(), "after-disable", Side.BUY, "100", "1"))
        .isInstanceOf(OrderRequestException.class);
    assertThat(count("commands")).isZero();
    assertThatThrownBy(
            () -> management.issue(BUYER_ACTOR, seller.partnerId(), true, true, 1, "권한 없음"))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
  }

  @Test
  void sharedQuotaIsAtomicAndResetsWithoutNewRows() throws Exception {
    sql.update("UPDATE exchange.partners SET requests_per_minute=3 WHERE id=?", buyer.partnerId());
    try (var pool = Executors.newFixedThreadPool(8)) {
      var calls = new ArrayList<Future<HttpResponse<String>>>();
      for (int i = 0; i < 12; i++)
        calls.add(
            pool.submit(() -> request(buyerKey.token(), "GET", "/partner/v1/balances", null)));
      int accepted = 0, limited = 0;
      for (var call : calls) {
        int status = call.get().statusCode();
        if (status == 200) accepted++;
        if (status == 429) limited++;
      }
      assertThat(accepted).isEqualTo(3);
      assertThat(limited).isEqualTo(9);
    }
    sql.update(
        "UPDATE exchange.partner_rate_limits SET window_start=CURRENT_TIMESTAMP-INTERVAL '2"
            + " minutes' WHERE partner_id=?",
        buyer.partnerId());
    assertThat(request(buyerKey.token(), "GET", "/partner/v1/balances", null).statusCode())
        .isEqualTo(200);
    assertThat(count("partner_rate_limits")).isEqualTo(1);
  }

  @Test
  void cancellationAndCursorCannotCrossPartners() throws Exception {
    var first = request(buyerKey.token(), "POST", "/partner/v1/orders", order("one", "BUY", "100"));
    request(buyerKey.token(), "POST", "/partner/v1/orders", order("two", "BUY", "90"));
    assertThat(
            request(
                    sellerKey.token(),
                    "POST",
                    "/partner/v1/orders/" + value(first, "orderId") + "/cancel",
                    "{\"requestId\":\"foreign-cancel\"}")
                .statusCode())
        .isEqualTo(404);
    String from =
        Instant.now()
            .minusSeconds(60)
            .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
            .toString();
    String to =
        Instant.now().plusSeconds(60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
    String query = "/partner/v1/orders?from=" + from + "&to=" + to + "&size=1";
    var page = request(buyerKey.token(), "GET", query, null);
    assertThat(page.statusCode()).isEqualTo(200);
    String cursor = value(page, "nextCursor");
    assertThat(request(sellerKey.token(), "GET", query + "&cursor=" + cursor, null).statusCode())
        .isEqualTo(400);
    assertThat(request(buyerKey.token(), "GET", query + "&cursor=" + cursor, null).statusCode())
        .isEqualTo(200);
    assertThat(
            request(
                    buyerKey.token(),
                    "POST",
                    "/partner/v1/orders/" + value(first, "orderId") + "/cancel",
                    "{\"requestId\":\"cancel-one\"}")
                .statusCode())
        .isEqualTo(200);
    assertLedgerAndReservations();
  }

  @Test
  void concurrentSameRequestCreatesOneFinancialCommand() throws Exception {
    try (var pool = Executors.newFixedThreadPool(6)) {
      var requests = new ArrayList<Future<HttpResponse<String>>>();
      for (int i = 0; i < 12; i++) {
        requests.add(
            pool.submit(
                () ->
                    request(
                        buyerKey.token(),
                        "POST",
                        "/partner/v1/orders",
                        order("concurrent", "BUY", "100"))));
      }
      var commands = new HashSet<String>();
      for (var result : requests) {
        var response = result.get();
        assertThat(response.statusCode()).isEqualTo(200);
        commands.add(value(response, "commandId"));
      }
      assertThat(commands).hasSize(1);
    }
    assertThat(count("commands")).isEqualTo(1);
    assertThat(count("partner_callbacks")).isEqualTo(1);
    balance(buyer.accountId(), "TQUOTE", "900", "100");
    assertLedgerAndReservations();
  }

  @Test
  void callbackPersistenceFailureRollsBackFinancialWork() {
    engine.stop();
    sql.execute(
        "CREATE FUNCTION exchange.test_fail_partner() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
            + " RAISE EXCEPTION 'test callback persistence'; END $$");
    sql.execute(
        "CREATE TRIGGER test_fail_partner BEFORE INSERT ON exchange.partner_callbacks FOR EACH ROW"
            + " EXECUTE FUNCTION exchange.test_fail_partner()");
    try {
      assertThatThrownBy(() -> place(buyer.actorId(), "rollback", Side.BUY, "100", "1"))
          .isInstanceOf(RuntimeException.class);
      assertThat(count("commands")).isZero();
      assertThat(count("orders")).isZero();
      balance(buyer.accountId(), "TQUOTE", "1000", "0");
    } finally {
      sql.execute("DROP TRIGGER test_fail_partner ON exchange.partner_callbacks");
      sql.execute("DROP FUNCTION exchange.test_fail_partner()");
    }
  }
}
