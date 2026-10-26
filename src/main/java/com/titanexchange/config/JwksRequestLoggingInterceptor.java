package com.titanexchange.config;

import com.titanexchange.alert.JwksFailureMonitor;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/** 공개키 조회 결과만 기록합니다. 주소·헤더·응답 본문·예외 메시지는 기록하지 않습니다. */
final class JwksRequestLoggingInterceptor implements ClientHttpRequestInterceptor {
  private static final Logger log = LoggerFactory.getLogger(JwksRequestLoggingInterceptor.class);

  private final JwksFailureMonitor monitor;

  JwksRequestLoggingInterceptor(JwksFailureMonitor monitor) {
    this.monitor = monitor;
  }

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    long started = System.nanoTime();
    try {
      ClientHttpResponse response = execution.execute(request, body);
      int status = response.getStatusCode().value();
      long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
      if (response.getStatusCode().is2xxSuccessful()) {
        monitor.succeeded();
        log.info("JWKS_FETCH_HTTP_SUCCEEDED status={} duration_ms={}", status, elapsed);
      } else {
        monitor.failed();
        log.warn("JWKS_FETCH_FAILED reason=HTTP_STATUS status={} duration_ms={}", status, elapsed);
      }
      return response;
    } catch (IOException failure) {
      monitor.failed();
      log.warn(
          "JWKS_FETCH_FAILED reason=TRANSPORT_ERROR duration_ms={}",
          TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
      throw failure;
    }
  }
}
