package com.titan.analytics.streams;

import static org.junit.jupiter.api.Assertions.*;

import com.titan.analytics.core.*;
import com.titan.analytics.kafka.JsonSerde;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.apache.kafka.common.serialization.*;
import org.apache.kafka.streams.*;
import org.junit.jupiter.api.Test;

class AnalyticsTopologyTest {
  @Test
  void deduplicatesSeparatesUnitsAndRejectsMalformedConflictsAndLateEvents() {
    Instant now = Instant.now();
    var config =
        AnalyticsTopology.configuration(
            "test", Map.of("bootstrap.servers", "unused:9092"), "build/test-state", 1);
    try (var driver =
        new TopologyTestDriver(
            AnalyticsTopology.build("test", "input", "output", "bad"), config, now)) {
      var input = driver.createInputTopic("input", new StringSerializer(), new StringSerializer());
      var output =
          driver.createOutputTopic(
              "output",
              new StringDeserializer(),
              new JsonSerde<>(MetricSnapshot.class).deserializer());
      var bad = driver.createOutputTopic("bad", new StringDeserializer(), new StringDeserializer());
      var json = new JsonSerde<>(AnalyticsEvent.class);
      UUID id = UUID.randomUUID();
      var event =
          new AnalyticsEvent(
              1, id, now, now, "alice", "FEE", "BTC/KRW", new BigDecimal("10"), "KRW", id, id);
      input.pipeInput("alice", json.write(event), now);
      input.pipeInput("alice", json.write(event), now);
      var rows = output.readValuesToList();
      assertEquals(2, rows.size());
      assertTrue(
          rows.stream()
              .allMatch(row -> row.version() == 1 && row.amount().compareTo(BigDecimal.TEN) == 0));
      input.pipeInput(
          "alice",
          json.write(
              new AnalyticsEvent(
                  1, id, now, now, "alice", "FEE", "BTC/KRW", BigDecimal.ONE, "KRW", id, id)),
          now);
      assertEquals("EVENT_ID_CONFLICT", bad.readValue());
      UUID second = UUID.randomUUID();
      input.pipeInput(
          "alice",
          json.write(
              new AnalyticsEvent(
                  1, second, now, now, "alice", "FEE", "BTC/KRW", BigDecimal.ONE, "BTC", id, id)),
          now);
      assertTrue(
          output.readValuesToList().stream()
              .allMatch(row -> row.unit().equals("BTC") && row.version() == 1));
      input.pipeInput("alice", "not json", now);
      assertEquals("INVALID_EVENT", bad.readValue());
      input.pipeInput(
          "alice",
          json.write(
              new AnalyticsEvent(
                  1,
                  UUID.randomUUID(),
                  now.minusSeconds(90000),
                  now,
                  "alice",
                  "FEE",
                  "BTC/KRW",
                  BigDecimal.ONE,
                  "KRW",
                  id,
                  id)),
          now);
      assertEquals("LATE_OR_FUTURE_EVENT", bad.readValue());
      assertTrue(output.isEmpty());
    }
  }

  @Test
  void incrementsSnapshotAndKeepsCustomerTotalsSeparate() {
    Instant now = Instant.now();
    var config =
        AnalyticsTopology.configuration(
            "test2", Map.of("bootstrap.servers", "unused:9092"), "build/test-state2", 1);
    try (var driver =
        new TopologyTestDriver(
            AnalyticsTopology.build("test2", "input", "output", "bad"), config, now)) {
      var input =
          driver.createInputTopic(
              "input", new StringSerializer(), new JsonSerde<>(AnalyticsEvent.class).serializer());
      var output =
          driver.createOutputTopic(
              "output",
              new StringDeserializer(),
              new JsonSerde<>(MetricSnapshot.class).deserializer());
      UUID root = UUID.randomUUID();
      for (String customer : List.of("alice", "bob"))
        input.pipeInput(
            customer,
            new AnalyticsEvent(
                1,
                UUID.randomUUID(),
                now,
                now,
                customer,
                "TRADE",
                "BTC/KRW",
                BigDecimal.TEN,
                "KRW",
                root,
                root),
            now);
      var rows = output.readValuesToList();
      var all = rows.stream().filter(row -> row.scope().equals("all")).toList();
      assertEquals(2, all.getLast().version());
      assertEquals(0, new BigDecimal("20").compareTo(all.getLast().amount()));
      assertTrue(
          rows.stream()
              .filter(row -> row.scope().equals("customer"))
              .allMatch(row -> row.version() == 1));
    }
  }
}
