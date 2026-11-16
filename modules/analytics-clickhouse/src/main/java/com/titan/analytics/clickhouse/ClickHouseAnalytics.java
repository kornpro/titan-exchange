package com.titan.analytics.clickhouse;

import com.titan.analytics.core.MetricSnapshot;
import com.titan.analytics.kafka.JsonSerde;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

/** HTTP 접속과 명시적인 분석 SQL만 담당합니다. 거래 원장을 수정하지 않습니다. */
public final class ClickHouseAnalytics {
  private final HttpClient client;
  private final URI endpoint;
  private final String user;
  private final String password;
  private final JsonSerde<MetricSnapshot> json = new JsonSerde<>(MetricSnapshot.class);

  public ClickHouseAnalytics(URI endpoint, String user, String password) {
    if (!Set.of("http", "https").contains(endpoint.getScheme())
        || endpoint.getHost() == null
        || endpoint.getRawQuery() != null
        || endpoint.getUserInfo() != null)
      throw new IllegalArgumentException("Use a plain HTTP(S) ClickHouse endpoint");
    this.endpoint = endpoint;
    this.user = user;
    this.password = password;
    client =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
  }

  public void initialize() {
    execute("CREATE DATABASE IF NOT EXISTS analytics");
    execute(
        """
        CREATE TABLE IF NOT EXISTS analytics.minute_metrics (
          pipeline String, scope LowCardinality(String), subject String,
          category LowCardinality(String), dimension String, unit LowCardinality(String),
          minute Int64, version UInt64, amount Decimal(38,18), rootUuid UUID, parentUuid UUID
        ) ENGINE=ReplacingMergeTree(version)
        PARTITION BY toYYYYMM(fromUnixTimestamp64Milli(minute))
        ORDER BY (pipeline,scope,subject,category,dimension,unit,minute)
        TTL fromUnixTimestamp64Milli(minute) + INTERVAL 90 DAY
        """);
  }

  public void save(List<MetricSnapshot> snapshots) {
    if (snapshots.isEmpty()) return;
    if (snapshots.size() > 500)
      throw new IllegalArgumentException("At most 500 snapshots per batch");
    StringBuilder body =
        new StringBuilder("INSERT INTO analytics.minute_metrics FORMAT JSONEachRow\n");
    for (MetricSnapshot snapshot : snapshots) body.append(json.write(snapshot)).append('\n');
    execute(body.toString());
  }

  public String report(String pipeline, int hours) {
    if (!pipeline.matches("[a-zA-Z0-9_.-]{1,80}") || hours < 1 || hours > 168)
      throw new IllegalArgumentException("Invalid report range");
    // FINAL은 병합 전 재전송 행도 제거합니다. 자산별 단위를 유지한 채 합산합니다.
    String sql =
        """
        SELECT category, dimension, unit, event_count,
               toString(total_amount) AS amount,
               toString(total_amount / event_count) AS average_amount
        FROM (
          SELECT category, dimension, unit, sum(version) AS event_count,
                 sum(amount) AS total_amount
          FROM analytics.minute_metrics FINAL
          WHERE pipeline='%s' AND scope='all'
            AND minute >= toUnixTimestamp64Milli(now64()) - %d*3600000
          GROUP BY category, dimension, unit
        )
        ORDER BY category, dimension, unit
        LIMIT 200 FORMAT JSONEachRow
        """
            .formatted(pipeline, hours);
    return execute(sql);
  }

  private String execute(String sql) {
    HttpRequest request =
        HttpRequest.newBuilder(endpoint)
            .timeout(Duration.ofSeconds(10))
            .header("X-ClickHouse-User", user)
            .header("X-ClickHouse-Key", password)
            .POST(HttpRequest.BodyPublishers.ofString(sql))
            .build();
    try {
      var response = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200)
        throw new IllegalStateException(
            "ClickHouse status "
                + response.statusCode()
                + " code "
                + response.headers().firstValue("X-ClickHouse-Exception-Code").orElse("unknown"));
      return response.body();
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("ClickHouse interrupted", error);
    } catch (java.io.IOException error) {
      throw new IllegalStateException("ClickHouse unavailable", error);
    }
  }
}
