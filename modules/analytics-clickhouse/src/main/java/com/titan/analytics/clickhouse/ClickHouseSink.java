package com.titan.analytics.clickhouse;

import com.titan.analytics.core.MetricSnapshot;
import com.titan.analytics.kafka.JsonSerde;
import java.time.Duration;
import java.util.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.serialization.StringDeserializer;

/** 저장 성공 후에만 Kafka 위치를 확정합니다. 재전송은 최신 스냅샷 조회로 흡수합니다. */
public final class ClickHouseSink implements AutoCloseable {
  private boolean failed;
  private final Consumer<String, String> consumer;
  private final ClickHouseAnalytics store;
  private final JsonSerde<MetricSnapshot> json = new JsonSerde<>(MetricSnapshot.class);

  public ClickHouseSink(
      Map<String, Object> connection, String topic, String group, ClickHouseAnalytics store) {
    var config = new HashMap<>(connection);
    config.put("group.id", group);
    config.put("enable.auto.commit", false);
    config.put("auto.offset.reset", "earliest");
    config.put("isolation.level", "read_committed");
    config.put("allow.auto.create.topics", false);
    config.put("max.poll.records", 200);
    consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer());
    consumer.subscribe(List.of(topic));
    this.store = store;
  }

  public int runOnce() {
    if (failed) throw new IllegalStateException("Recreate sink after failed batch");
    try {
      var records = consumer.poll(Duration.ofMillis(500));
      if (records.isEmpty()) return 0;
      List<MetricSnapshot> rows = new ArrayList<>();
      for (var record : records) rows.add(json.read(record.value()));
      // 실패하면 이 인스턴스를 닫고 다시 시작합니다. 다음 poll로 실패 배치를 건너뛰면 안 됩니다.
      store.save(rows);
      for (var row : rows) {
        try (var trace =
            new com.titan.analytics.kafka.EventTrace(row.rootUuid(), row.parentUuid())) {
          trace.step("CLICKHOUSE_SAVED");
        }
      }
      consumer.commitSync();
      return rows.size();
    } catch (RuntimeException error) {
      failed = true;
      throw error;
    }
  }

  /** 소비 스레드 밖에서 종료를 요청할 때만 사용합니다. */
  public void wakeup() {
    consumer.wakeup();
  }

  public void close() {
    consumer.close(Duration.ofSeconds(5));
  }
}
