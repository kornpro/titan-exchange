package com.titan.analytics.streams;

import com.titan.analytics.core.AnalyticsEvent;
import com.titan.analytics.core.MetricSnapshot;
import com.titan.analytics.kafka.JsonSerde;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.utils.Bytes;
import org.apache.kafka.streams.*;
import org.apache.kafka.streams.kstream.*;
import org.apache.kafka.streams.state.Stores;
import org.apache.kafka.streams.state.WindowStore;

/** 업무 이벤트를 1분 단위 고객/전체 지표로 만듭니다. 단위가 다른 금액은 합치지 않습니다. */
public final class AnalyticsTopology {
  private AnalyticsTopology() {}

  public static Topology build(String pipeline, String input, String output, String rejected) {
    StreamsBuilder builder = new StreamsBuilder();
    builder.addStateStore(
        Stores.windowStoreBuilder(
            Stores.persistentWindowStore(
                EventGate.STORE, Duration.ofHours(25), Duration.ofHours(25), false),
            Serdes.String(),
            Serdes.String()));
    var gated =
        builder.stream(input, Consumed.with(Serdes.String(), Serdes.String()))
            .process(EventGate::new, Named.as("event-gate"), EventGate.STORE);
    // 서로 다른 출력 타입을 명확히 나눠 잘못된 입력은 계산에 들어가지 않게 합니다.
    var accepted =
        gated
            .filter((key, value) -> value instanceof AnalyticsEvent, Named.as("accepted-events"))
            .mapValues(value -> (AnalyticsEvent) value);
    gated
        .filter((key, value) -> value instanceof String, Named.as("rejected-events"))
        .mapValues(value -> (String) value)
        .to(rejected, Produced.with(Serdes.String(), Serdes.String()));
    aggregate(accepted, "customer", pipeline, output);
    aggregate(accepted, "all", pipeline, output);
    return builder.build();
  }

  private static void aggregate(
      KStream<String, AnalyticsEvent> events, String scope, String pipeline, String output) {
    var grouped =
        events.groupBy(
            (key, event) -> metricKey(scope, event),
            Grouped.with(Serdes.String(), new JsonSerde<>(AnalyticsEvent.class)));
    var totals =
        grouped
            .windowedBy(TimeWindows.ofSizeAndGrace(Duration.ofMinutes(1), Duration.ofHours(24)))
            .aggregate(
                MetricTotal::empty,
                (key, event, total) -> total.add(event),
                Materialized.<String, MetricTotal, WindowStore<Bytes, byte[]>>as("totals-" + scope)
                    .withKeySerde(Serdes.String())
                    .withValueSerde(new JsonSerde<>(MetricTotal.class))
                    .withRetention(Duration.ofHours(25)));
    totals
        .toStream()
        .map(
            (window, total) -> {
              String[] parts = window.key().split("\\|", -1);
              var snapshot =
                  new MetricSnapshot(
                      pipeline,
                      scope,
                      parts[0],
                      parts[1],
                      parts[2],
                      parts[3],
                      window.window().start(),
                      total.count(),
                      total.amount(),
                      total.rootUuid(),
                      total.parentUuid());
              String key =
                  pipeline + "|" + scope + "|" + window.key() + "|" + window.window().start();
              return KeyValue.pair(key, snapshot);
            })
        .to(output, Produced.with(Serdes.String(), new JsonSerde<>(MetricSnapshot.class)));
  }

  private static String metricKey(String scope, AnalyticsEvent event) {
    String subject = scope.equals("all") ? "all" : event.subject();
    return subject + "|" + event.category() + "|" + event.dimension() + "|" + event.unit();
  }

  public static Properties configuration(
      String applicationId,
      Map<String, Object> connection,
      String stateDirectory,
      int replicationFactor) {
    var properties = new Properties();
    properties.putAll(connection);
    properties.put(StreamsConfig.APPLICATION_ID_CONFIG, applicationId);
    properties.put(StreamsConfig.PROCESSING_GUARANTEE_CONFIG, StreamsConfig.EXACTLY_ONCE_V2);
    properties.put(StreamsConfig.STATE_DIR_CONFIG, stateDirectory);
    properties.put(StreamsConfig.REPLICATION_FACTOR_CONFIG, replicationFactor);
    properties.put(StreamsConfig.COMMIT_INTERVAL_MS_CONFIG, 1000);
    properties.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 0);
    properties.put(StreamsConfig.consumerPrefix("auto.offset.reset"), "earliest");
    return properties;
  }
}
