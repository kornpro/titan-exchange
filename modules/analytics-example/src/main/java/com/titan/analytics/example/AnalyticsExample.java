package com.titan.analytics.example;

import com.titan.analytics.clickhouse.*;
import com.titan.analytics.core.*;
import com.titan.analytics.ingestion.EventIngestion;
import com.titan.analytics.kafka.KafkaEventPublisher;
import com.titan.analytics.streams.AnalyticsTopology;
import java.math.BigDecimal;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import org.apache.kafka.streams.KafkaStreams;

/** Titan DB 없이 동작하는 예제입니다. 쇼핑몰도 이벤트 이름만 바꿔 같은 모듈을 씁니다. */
public final class AnalyticsExample {
  public static void main(String[] args) throws Exception {
    String mode = args.length == 0 ? "report" : args[0];
    String bootstrap = env("ANALYTICS_KAFKA", "127.0.0.1:19092");
    String prefix = env("ANALYTICS_PREFIX", "titan-analytics-v1");
    Map<String, Object> connection = Map.of("bootstrap.servers", bootstrap);
    switch (mode) {
      case "trace" -> {
        UUID root = UUID.randomUUID();
        try (var trace = new com.titan.analytics.kafka.EventTrace(root, root)) {
          trace.step("EXAMPLE_STARTED");
          trace.step("EXAMPLE_FINISHED");
        }
      }
      case "init" -> store().initialize();
      case "report" -> System.out.print(store().report(prefix, 24));
      case "send" -> {
        try (var publisher = new KafkaEventPublisher(connection, prefix + ".events")) {
          var ingestion =
              new EventIngestion(publisher, Set.of("PURCHASE"), Clock.systemUTC(), 1000);
          UUID id = UUID.randomUUID();
          UUID trace = UUID.randomUUID();
          var event =
              new AnalyticsEvent(
                  1,
                  id,
                  Instant.now(),
                  Instant.now(),
                  "example-customer",
                  "PURCHASE",
                  "BOOK",
                  new BigDecimal("10000"),
                  "KRW",
                  trace,
                  trace);
          ingestion.accept(List.of(event, event)); // 두 번 보내도 집계는 한 번입니다.
          System.out.println("Sent duplicate event " + id);
        }
      }
      case "streams" -> {
        var topology =
            AnalyticsTopology.build(
                prefix, prefix + ".events", prefix + ".metrics", prefix + ".rejected");
        var config =
            AnalyticsTopology.configuration(
                prefix,
                connection,
                env("ANALYTICS_STATE", "dev/runtime/analytics-state"),
                Integer.parseInt(env("ANALYTICS_REPLICATION", "1")));
        try (var streams = new KafkaStreams(topology, config)) {
          var stopped = new CountDownLatch(1);
          var failed = new java.util.concurrent.atomic.AtomicBoolean();
          streams.setUncaughtExceptionHandler(
              error -> {
                failed.set(true);
                stopped.countDown();
                return org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler
                    .StreamThreadExceptionResponse.SHUTDOWN_CLIENT;
              });
          Runtime.getRuntime()
              .addShutdownHook(
                  new Thread(
                      () -> {
                        streams.close(Duration.ofSeconds(15));
                        stopped.countDown();
                      }));
          streams.start();
          stopped.await();
          if (failed.get())
            throw new IllegalStateException("Streams stopped after a processing failure");
        }
      }
      case "sink" -> {
        // 저장 오류는 프로세스를 종료시킵니다. 재시작하면 확정하지 않은 위치부터 다시 읽습니다.
        var sink =
            new ClickHouseSink(connection, prefix + ".metrics", prefix + "-clickhouse", store());
        var stopping = new java.util.concurrent.atomic.AtomicBoolean();
        var finished = new CountDownLatch(1);
        Thread hook =
            new Thread(
                () -> {
                  stopping.set(true);
                  sink.wakeup();
                  try {
                    finished.await(10, java.util.concurrent.TimeUnit.SECONDS);
                  } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                  }
                });
        Runtime.getRuntime().addShutdownHook(hook);
        try {
          while (!stopping.get()) sink.runOnce();
        } catch (org.apache.kafka.common.errors.WakeupException error) {
          if (!stopping.get()) throw error;
        } finally {
          try {
            sink.close();
          } finally {
            finished.countDown();
          }
          try {
            Runtime.getRuntime().removeShutdownHook(hook);
          } catch (IllegalStateException ignored) {
            /* JVM 종료 중에는 hook을 제거하지 않습니다. */
          }
        }
      }
      default -> throw new IllegalArgumentException("Use init, send, streams, sink, report, trace");
    }
  }

  private static ClickHouseAnalytics store() {
    return new ClickHouseAnalytics(
        URI.create(env("ANALYTICS_CLICKHOUSE", "http://127.0.0.1:18123")),
        env("ANALYTICS_USER", "analytics"),
        required("ANALYTICS_PASSWORD"));
  }

  private static String env(String name, String fallback) {
    return System.getenv().getOrDefault(name, fallback);
  }

  private static String required(String name) {
    String value = System.getenv(name);
    if (value == null || value.isBlank()) throw new IllegalArgumentException("Set " + name);
    return value;
  }
}
