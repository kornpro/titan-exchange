package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TradingReadinessDatabaseTest extends TradingDatabaseSupport {
  @LocalServerPort int port;
  @Autowired TradingEngine engine;
  @Autowired ApplicationContext context;
  @Autowired HealthContributorRegistry healthRegistry;

  @AfterEach
  void stopEngine() {
    engine.stop();
    AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
  }

  @Test
  void disabledStoppedAndRunningEngineHaveDifferentReadinessButSameLiveness() throws Exception {
    try (var http = HttpClient.newHttpClient()) {
      assertThat(engine.isAutoStartup()).isFalse();
      assertThat(engine.state()).isEqualTo(TradingEngine.State.STOPPED);
      health(http, "readiness", 503, "OUT_OF_SERVICE");
      health(http, "liveness", 200, "UP");
      engine.start();
      health(http, "readiness", 200, "UP");
      engine.stop();
      health(http, "readiness", 503, "OUT_OF_SERVICE");
      health(http, "liveness", 200, "UP");
    }
  }

  @Test
  void refusingTrafficOverridesRunningEngineAndOtherActuatorPathsStayPrivate() throws Exception {
    try (var http = HttpClient.newHttpClient()) {
      engine.start();
      health(http, "readiness", 200, "UP");
      AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
      health(http, "readiness", 503, "OUT_OF_SERVICE");
      health(http, "liveness", 200, "UP");
      AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
      health(http, "readiness", 200, "UP");
      for (String path :
          new String[] {"/actuator/env", "/actuator/health/db", "/actuator/health/readiness/db"}) {
        assertThat(get(http, path).statusCode()).isEqualTo(403);
      }
      assertThat(count("commands")).isZero();
    }
  }

  @Test
  void databaseFailureRemovesReadinessWithoutFailingLiveness() throws Exception {
    engine.start();
    // DB 연결 자체를 끊는 대신 DB health 결과만 대체해 그룹의 집계 정책을 검증합니다.
    var original = healthRegistry.unregisterContributor("db");
    assertThat(original).isNotNull();
    try (var http = HttpClient.newHttpClient()) {
      healthRegistry.registerContributor("db", (HealthIndicator) () -> Health.down().build());
      health(http, "readiness", 503, "DOWN");
      health(http, "liveness", 200, "UP");
    } finally {
      healthRegistry.unregisterContributor("db");
      healthRegistry.registerContributor("db", original);
    }
    try (var http = HttpClient.newHttpClient()) {
      health(http, "readiness", 200, "UP");
    }
  }

  private void health(HttpClient http, String group, int code, String status) throws Exception {
    var response = get(http, "/actuator/health/" + group);
    assertThat(response.statusCode()).isEqualTo(code);
    var json = JsonMapper.builder().build();
    assertThat(json.readTree(response.body()))
        .isEqualTo(json.readTree("{\"status\":\"" + status + "\"}"));
  }

  private HttpResponse<String> get(HttpClient http, String path) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build();
    return http.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
