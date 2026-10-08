package com.titanexchange.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.MDC;
import org.slf4j.Marker;

public final class TraceSequenceFilter extends TurboFilter {
  @Override
  public FilterReply decide(
      Marker marker,
      Logger logger,
      Level level,
      String format,
      Object[] parameters,
      Throwable error) {
    TraceContext context = MdcScope.current();
    if (context != null) {
      MDC.put("sequence", Long.toString(context.nextSequence()));
    }
    // isEnabled 확인でも呼ばれるため欠番は許容。順序は単調増加します。
    return FilterReply.NEUTRAL;
  }
}
