package com.titan.analytics.kafka;

import java.util.*;
import org.slf4j.*;

/** 비동기 실행마다 UUID를 분리합니다. scope 종료 시 이전 MDC를 복원합니다. */
public final class EventTrace implements AutoCloseable {
  private static final Logger log = LoggerFactory.getLogger(EventTrace.class);
  private final Map<String, String> previous = MDC.getCopyOfContextMap();
  private final UUID execution = UUID.randomUUID();
  private long sequence;

  public EventTrace(UUID root, UUID parent) {
    MDC.clear();
    MDC.put("root_uuid", root.toString());
    MDC.put("parent_uuid", parent.toString());
    MDC.put("uuid", execution.toString());
  }

  public UUID execution() {
    return execution;
  }

  public void step(String stage) {
    MDC.put("sequence", Long.toString(++sequence));
    log.info("ANALYTICS stage=" + stage);
  }

  public void close() {
    if (previous == null) MDC.clear();
    else MDC.setContextMap(previous);
  }
}
