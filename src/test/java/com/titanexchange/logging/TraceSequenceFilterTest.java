package com.titanexchange.logging;

import static org.assertj.core.api.Assertions.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class TraceSequenceFilterTest {
  @Test
  void skippedLogsPreserveMdcWhileEnabledLogsKeepBranchIdsAndOrder() {
    var context = new LoggerContext();
    context.setMDCAdapter(MDC.getMDCAdapter());
    context.getLogger("ROOT").setLevel(Level.INFO);
    var logger = context.getLogger("trace.branch");
    var filter = new TraceSequenceFilter();
    filter.start();
    context.addTurboFilter(filter);
    var entries = new ArrayList<Map<String, String>>();
    var appender =
        new AppenderBase<ILoggingEvent>() {
          protected void append(ILoggingEvent event) {
            entries.add(Map.copyOf(event.getMDCPropertyMap()));
          }
        };
    appender.setContext(context);
    appender.start();
    logger.addAppender(appender);
    TraceContext root = TraceContext.root();
    try (var scope = MdcScope.open(root)) {
      logger.info("first");
      String sequence = MDC.get("sequence");
      assertThat(logger.isDebugEnabled()).isFalse();
      logger.debug("not emitted");
      assertThat(MDC.get("sequence")).isEqualTo(sequence);
      assertThat(entries).hasSize(1);
      // null 메시지와 활성 여부 확인 호출을 억지로 구분하지 않습니다.
      logger.info((String) null);
      try (var child = MdcScope.open(root.child())) {
        logger.warn("child");
      }
      logger.setLevel(Level.DEBUG);
      logger.debug("now emitted");
      assertThat(entries).hasSize(4);
      assertThat(entries.get(0).get("uuid")).isEqualTo(root.uuid());
      assertThat(entries.get(1).get("uuid")).isEqualTo(root.uuid());
      assertThat(entries.get(2).get("uuid")).isNotEqualTo(root.uuid());
      assertThat(entries.get(2).get("parent_uuid")).isEqualTo(root.uuid());
      assertThat(entries.get(2).get("root_uuid")).isEqualTo(root.uuid());
      assertThat(entries.get(3).get("uuid")).isEqualTo(root.uuid());
      assertThat(Long.parseLong(entries.get(1).get("sequence")))
          .isGreaterThan(Long.parseLong(entries.get(0).get("sequence")));
      assertThat(Long.parseLong(entries.get(3).get("sequence")))
          .isGreaterThan(Long.parseLong(entries.get(1).get("sequence")));
    } finally {
      context.stop();
    }
  }
}
