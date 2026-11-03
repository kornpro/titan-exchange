package com.titanexchange.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** 순번 필터만 비교합니다. JSON 인코딩·파일 출력·HTTP 비용은 포함하지 않습니다. */
public final class TraceFilterAllocation {
  public static void main(String[] args) throws Exception {
    var memory = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    if (!memory.isThreadAllocatedMemorySupported()) {
      throw new IllegalStateException("Thread allocation measurement unavailable");
    }
    memory.setThreadAllocatedMemoryEnabled(true);
    var results = new ArrayList<Map<String, Object>>();
    var context = new LoggerContext();
    try {
      var logger = context.getLogger("allocation-check");
      logger.setLevel(Level.INFO);
      var filter = new TraceSequenceFilter();
      for (String scenario : new String[] {"enabled-probe", "disabled-debug", "enabled-info"}) {
        Level level = scenario.equals("disabled-debug") ? Level.DEBUG : Level.INFO;
        String message = scenario.equals("enabled-probe") ? null : "ORDER_EXECUTION_STARTED";
        try (var scope = MdcScope.open(TraceContext.root())) {
          for (int i = 0; i < 100_000; i++) filter.decide(null, logger, level, message, null, null);
          long thread = Thread.currentThread().threadId();
          long before = memory.getThreadAllocatedBytes(thread);
          long started = System.nanoTime();
          for (int i = 0; i < 1_000_000; i++)
            filter.decide(null, logger, level, message, null, null);
          long elapsed = System.nanoTime() - started;
          long allocated = memory.getThreadAllocatedBytes(thread) - before;
          results.add(
              Map.of(
                  "scenario",
                  scenario,
                  "calls",
                  1_000_000,
                  "allocatedBytes",
                  allocated,
                  "bytesPerCall",
                  allocated / 1_000_000.0,
                  "nanosPerCall",
                  elapsed / 1_000_000.0));
        }
      }
    } finally {
      context.stop();
    }
    Path report = Path.of(args[0]);
    Files.createDirectories(report.toAbsolutePath().getParent());
    Files.writeString(
        report,
        JsonMapper.builder()
            .build()
            .writerWithDefaultPrettyPrinter()
            .writeValueAsString(
                Map.of(
                    "java",
                    System.getProperty("java.runtime.version"),
                    "scope",
                    "direct trace filter calls, no encoder or I/O",
                    "results",
                    results)));
  }
}
