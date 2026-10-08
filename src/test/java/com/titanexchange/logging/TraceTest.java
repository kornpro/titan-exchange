package com.titanexchange.logging;

import static org.assertj.core.api.Assertions.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

class TraceTest {
  @Test
  void restoresMdcEvenWhenChildFails() {
    MDC.put("existing", "value");
    TraceContext root = TraceContext.root();
    try (MdcScope ignored = MdcScope.open(root)) {
      Runnable child =
          TracedTask.child(
              () -> {
                assertThat(MDC.get("root_uuid")).isEqualTo(root.uuid());
                assertThat(MDC.get("parent_uuid")).isEqualTo(root.uuid());
                assertThat(MDC.get("uuid")).isNotEqualTo(root.uuid());
                throw new IllegalStateException("test");
              });
      assertThatIllegalStateException().isThrownBy(child::run);
      assertThat(MdcScope.current()).isSameAs(root);
      assertThat(MDC.get("uuid")).isEqualTo(root.uuid());
    }
    assertThat(MdcScope.current()).isNull();
    assertThat(MDC.get("existing")).isEqualTo("value");
    MDC.clear();
  }

  @Test
  void separateTasksHaveSeparateIdsAndDoNotLeakIntoReusedWorker() throws Exception {
    List<String> ids = new ArrayList<>();
    TraceContext root = TraceContext.root();
    try (var pool = Executors.newSingleThreadExecutor();
        MdcScope ignored = MdcScope.open(root)) {
      pool.submit(TracedTask.child(() -> ids.add(MDC.get("uuid")))).get();
      pool.submit(TracedTask.child(() -> ids.add(MDC.get("uuid")))).get();
      assertThat(pool.submit(() -> MDC.getCopyOfContextMap()).get()).isNull();
      assertThat(ids).hasSize(2).doesNotHaveDuplicates().doesNotContain(root.uuid());
    }
  }

  @Test
  void parallelBranchesKeepTheirOwnUuid() throws Exception {
    var ids = java.util.concurrent.ConcurrentHashMap.<String>newKeySet();
    var entered = new java.util.concurrent.CountDownLatch(2);
    TraceContext root = TraceContext.root();
    Runnable action =
        () -> {
          String ownUuid = MDC.get("uuid");
          ids.add(ownUuid);
          entered.countDown();
          try {
            assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(MDC.get("uuid")).isEqualTo(ownUuid);
            assertThat(MDC.get("parent_uuid")).isEqualTo(root.uuid());
          } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(error);
          }
        };
    try (var pool = Executors.newFixedThreadPool(2);
        MdcScope ignored = MdcScope.open(root)) {
      var first = pool.submit(TracedTask.child(action));
      var second = pool.submit(TracedTask.child(action));
      first.get(10, java.util.concurrent.TimeUnit.SECONDS);
      second.get(10, java.util.concurrent.TimeUnit.SECONDS);
      assertThat(ids).hasSize(2).doesNotContain(root.uuid());
    }
  }

  @Test
  void retryRequiresNewWrapper() {
    try (MdcScope ignored = MdcScope.open(TraceContext.root())) {
      Runnable child = TracedTask.child(() -> {});
      child.run();
      assertThatIllegalStateException().isThrownBy(child::run);
    }
  }

  @Test
  void logEventsHaveIncreasingSequence() {
    Logger logger = (Logger) LoggerFactory.getLogger("trace-test");
    var filter = new TraceSequenceFilter();
    filter.start();
    logger.getLoggerContext().addTurboFilter(filter);
    List<Long> sequence = new ArrayList<>();
    var appender =
        new AppenderBase<ILoggingEvent>() {
          protected void append(ILoggingEvent event) {
            sequence.add(Long.parseLong(event.getMDCPropertyMap().get("sequence")));
          }
        };
    appender.start();
    logger.addAppender(appender);
    try (MdcScope ignored = MdcScope.open(TraceContext.root())) {
      logger.info("first");
      logger.info("second");
      assertThat(sequence).hasSize(2);
      assertThat(sequence.get(1)).isGreaterThan(sequence.get(0));
    } finally {
      logger.detachAppender(appender);
      logger.getLoggerContext().getTurboFilterList().remove(filter);
    }
  }
}
