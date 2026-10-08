package com.titanexchange.market;

import static org.assertj.core.api.Assertions.*;

import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("database")
@org.junit.jupiter.api.extension.ExtendWith(
    org.springframework.boot.test.system.OutputCaptureExtension.class)
class MarketDatabaseTest {
  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    String url = System.getenv("TEST_DB_URL");
    if (url == null || !url.contains("titan_test")) {
      throw new IllegalStateException("전용 titan_test DB의 TEST_DB_URL이 필요합니다.");
    }
    registry.add("spring.datasource.url", () -> url);
    registry.add("spring.datasource.username", () -> System.getenv("TEST_DB_USER"));
    registry.add(
        "spring.datasource.password", () -> System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
  }

  @org.springframework.boot.test.web.server.LocalServerPort int port;

  @Test
  void publicHttpEndpointValidatesInputAndPrivateEndpointsStayClosed(
      org.springframework.boot.test.system.CapturedOutput output) throws Exception {
    try (var client = java.net.http.HttpClient.newHttpClient()) {
      String base = "http://127.0.0.1:" + port;
      var request =
          java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/v1/markets?size=2"))
              .build();
      var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).contains("\"items\":[]", "\"hasNext\":false");
      assertThat(response.headers().firstValue("X-Header-Token")).isPresent();
      String requestUuid = response.headers().firstValue("X-Header-Token").orElseThrow();
      var json = tools.jackson.databind.json.JsonMapper.builder().build();
      long lastSequence = 0;
      int traceLines = 0;
      for (String line : output.getOut().split("\\R")) {
        if (!line.startsWith("{")) continue;
        var event = json.readTree(line);
        if (!requestUuid.equals(event.path("uuid").asString())) continue;
        assertThat(event.path("root_uuid").asString()).isEqualTo(requestUuid);
        long sequence = event.path("sequence").asLong();
        assertThat(sequence).isGreaterThan(lastSequence);
        lastSequence = sequence;
        traceLines++;
      }
      assertThat(traceLines).isGreaterThanOrEqualTo(2);

      var invalid =
          java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/v1/markets?size=201"))
              .build();
      assertThat(
              client.send(invalid, java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode())
          .isEqualTo(400);
      var denied =
          java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/admin")).build();
      assertThat(
              client.send(denied, java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode())
          .isEqualTo(403);
    }
  }

  @Autowired MarketQueryService service;
  @Autowired DataSource dataSource;
  @Autowired PlatformTransactionManager transactionManager;

  @Test
  void migratesSchemaAndReadsXmlCursorWithoutDuplicates() {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              var connection =
                  org.springframework.jdbc.datasource.DataSourceUtils.getConnection(dataSource);
              try (var sql = connection.createStatement()) {
                sql.execute(
                    "INSERT INTO exchange.assets VALUES ('TBASE', 8, TRUE), ('TQUOTE', 2, TRUE)");
                for (String symbol : new String[] {"TEST-A", "TEST-B", "TEST-C"}) {
                  UUID id = UUID.randomUUID();
                  sql.execute(
                      "INSERT INTO"
                          + " exchange.markets(id,symbol,base_asset,quote_asset,status,current_rule_version)"
                          + " VALUES ('"
                          + id
                          + "','"
                          + symbol
                          + "','TBASE','TQUOTE','OPEN',1)");
                  sql.execute(
                      "INSERT INTO"
                          + " exchange.market_rules(market_id,version,price_tick,quantity_step,min_order_amount,max_order_amount,max_order_quantity,fee_rate)"
                          + " VALUES ('"
                          + id
                          + "',1,1,1,1,1000,1000,0)");
                }
                sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
                MarketPage first = service.findPage(null, 2);
                assertThat(first.items())
                    .extracting(MarketSummary::symbol)
                    .containsExactly("TEST-A", "TEST-B");
                MarketPage second = service.findPage(first.nextCursor(), 2);
                assertThat(second.items())
                    .extracting(MarketSummary::symbol)
                    .containsExactly("TEST-C");
                assertThat(second.hasNext()).isFalse();
              } catch (java.sql.SQLException error) {
                throw new IllegalStateException(error);
              } finally {
                status.setRollbackOnly();
              }
            });
  }
}
