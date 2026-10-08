package com.titanexchange.logging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class TracedTask {
  private static final Logger log = LoggerFactory.getLogger(TracedTask.class);

  private TracedTask() {}

  public static Runnable child(Runnable action) {
    TraceContext parent = MdcScope.current();
    if (parent == null) throw new IllegalStateException("부모 추적 정보가 필요합니다.");
    TraceContext child = parent.child();
    log.info("TASK_CREATED child_uuid={}", child.uuid());
    // 제출 시점에 부모를 캡처합니다. 재시도는 새 래퍼를 만들어야 합니다.
    var started = new java.util.concurrent.atomic.AtomicBoolean();
    return () -> {
      if (!started.compareAndSet(false, true)) {
        throw new IllegalStateException("작업 재실행 시 새 추적 래퍼를 만드세요.");
      }
      try (MdcScope ignored = MdcScope.open(child)) {
        log.info("TASK_STARTED");
        try {
          action.run();
          log.info("TASK_COMPLETED");
        } catch (RuntimeException | Error error) {
          log.error("TASK_FAILED type={}", error.getClass().getSimpleName());
          throw error;
        }
      }
    };
  }
}
