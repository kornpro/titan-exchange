package com.titanexchange.trading;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import jdk.jfr.Recording;
import jdk.jfr.consumer.*;
import tools.jackson.databind.json.JsonMapper;

/** 테스트 부하 구간만 기록합니다. 샘플의 가중치는 정확한 객체 수나 주문당 할당량이 아닙니다. */
final class TradingAllocationRecording implements AutoCloseable {
  private static final Path DIRECTORY = Path.of("build/reports/trading-allocation");
  private final Recording recording;

  private TradingAllocationRecording(Recording recording) {
    this.recording = recording;
  }

  static TradingAllocationRecording start() {
    if (!Boolean.getBoolean("titan.profile.allocations")) {
      return new TradingAllocationRecording(null);
    }
    Recording recording = new Recording();
    recording.enable("jdk.ObjectAllocationSample").with("throttle", "150/s").withStackTrace();
    recording.enable("jdk.GarbageCollection").withThreshold(Duration.ZERO);
    recording.enable("jdk.GCPhasePause").withThreshold(Duration.ZERO);
    recording.start();
    return new TradingAllocationRecording(recording);
  }

  @Override
  public void close() throws IOException {
    if (recording == null) return;
    Files.createDirectories(DIRECTORY);
    Path file = DIRECTORY.resolve("trading.jfr");
    try (recording) {
      recording.stop();
      recording.dump(file);
    }
    summarize(file);
  }

  private static void summarize(Path file) throws IOException {
    Map<String, Long> weights = new HashMap<>();
    long samples = 0;
    long collections = 0;
    long pauseNanos = 0;
    try (RecordingFile events = new RecordingFile(file)) {
      while (events.hasMoreEvents()) {
        RecordedEvent event = events.readEvent();
        switch (event.getEventType().getName()) {
          case "jdk.ObjectAllocationSample" -> {
            samples++;
            String thread = event.getThread().getJavaName();
            String key =
                thread
                    + " | "
                    + event.getClass("objectClass").getName()
                    + " | "
                    + applicationFrame(event);
            weights.merge(key, event.getLong("weight"), Long::sum);
          }
          case "jdk.GarbageCollection" -> collections++;
          case "jdk.GCPhasePause" -> pauseNanos += event.getDuration().toNanos();
          default -> {}
        }
      }
    }
    var ranked =
        weights.entrySet().stream()
            .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
            .map(
                entry ->
                    Map.of(
                        "threadClassFrame", entry.getKey(), "sampleWeightBytes", entry.getValue()))
            .toList();
    Map<String, Object> report = new LinkedHashMap<>();
    report.put("javaVersion", System.getProperty("java.runtime.version"));
    report.put(
        "scope",
        "HTTP load test only; includes clients, server, engine and test framework; sampled weights"
            + " are not exact allocations");
    report.put("allocationSamples", samples);
    report.put("garbageCollections", collections);
    report.put("gcPauseMillis", pauseNanos / 1_000_000.0);
    report.put("rankedAllocations", ranked);
    Files.writeString(
        DIRECTORY.resolve("allocation.json"),
        JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(report));
  }

  private static String applicationFrame(RecordedEvent event) {
    if (event.getStackTrace() == null) return "no stack";
    for (RecordedFrame frame : event.getStackTrace().getFrames()) {
      var method = frame.getMethod();
      String type = method.getType().getName();
      if (type.startsWith("com.titanexchange."))
        return type + "." + method.getName() + ":" + frame.getLineNumber();
    }
    return "no application frame in captured stack";
  }
}
