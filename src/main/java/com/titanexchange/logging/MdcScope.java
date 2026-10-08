package com.titanexchange.logging;

import java.util.Map;
import org.slf4j.MDC;

public final class MdcScope implements AutoCloseable {
  private static final ThreadLocal<TraceContext> CURRENT = new ThreadLocal<>();
  private final TraceContext previousContext;
  private final Map<String, String> previousMdc;

  private MdcScope(TraceContext context) {
    previousContext = CURRENT.get();
    previousMdc = MDC.getCopyOfContextMap();
    CURRENT.set(context);
    MDC.clear();
    MDC.put("root_uuid", context.rootUuid());
    MDC.put("uuid", context.uuid());
    MDC.put("X-Header-Token", context.uuid());
    if (context.parentUuid() != null) MDC.put("parent_uuid", context.parentUuid());
  }

  public static MdcScope open(TraceContext context) {
    return new MdcScope(context);
  }

  public static TraceContext current() {
    return CURRENT.get();
  }

  @Override
  public void close() {
    if (previousContext == null) CURRENT.remove();
    else CURRENT.set(previousContext);
    if (previousMdc == null) MDC.clear();
    else MDC.setContextMap(previousMdc);
  }
}
