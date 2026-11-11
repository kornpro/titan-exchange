package com.titanexchange.common;

import com.titanexchange.logging.TraceContext;
import org.springframework.http.HttpHeaders;

/** 기존 추적 문맥을 전달합니다. 새로운 비동기 실행은 TracedTask/MdcScope에서 만듭니다. */
public final class TraceHeaders {
  private TraceHeaders() {}

  public static void write(HttpHeaders headers, TraceContext trace) {
    headers.set("X-Header-Token", trace.uuid());
    headers.set("X-Root-UUID", trace.rootUuid());
    headers.set("X-Parent-UUID", trace.parentUuid() == null ? trace.uuid() : trace.parentUuid());
  }
}
