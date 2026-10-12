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
    // 로그 활성 여부를 확인할 때도 호출되므로 순번은 건너뛸 수 있지만 계속 증가합니다.
    return FilterReply.NEUTRAL;
  }
}
