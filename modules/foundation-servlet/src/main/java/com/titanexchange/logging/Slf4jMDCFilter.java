package com.titanexchange.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

public final class Slf4jMDCFilter extends OncePerRequestFilter {
  private static final Logger log = LoggerFactory.getLogger(Slf4jMDCFilter.class);
  private static final String TRACE = Slf4jMDCFilter.class.getName() + ".trace";

  @Override
  protected boolean shouldNotFilterErrorDispatch() {
    return false;
  }

  @Override
  protected boolean shouldNotFilterAsyncDispatch() {
    return false;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    TraceContext context = (TraceContext) request.getAttribute(TRACE);
    if (context == null) {
      // 외부 헤더로 내부 UUID나 사용자 신원을 덮어쓰지 않습니다.
      context = TraceContext.root();
      request.setAttribute(TRACE, context);
    }
    try (MdcScope ignored = MdcScope.open(context)) {
      response.setHeader("X-Header-Token", context.uuid());
      log.info(
          "HTTP_STARTED method={} dispatch={}", request.getMethod(), request.getDispatcherType());
      try {
        chain.doFilter(request, response);
      } catch (IOException | ServletException | RuntimeException error) {
        log.error("HTTP_FAILED type={}", error.getClass().getSimpleName());
        throw error;
      } finally {
        log.info("HTTP_DISPATCH_FINISHED status={}", response.getStatus());
      }
    }
  }
}
