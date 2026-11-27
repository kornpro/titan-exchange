package com.titanexchange.common;

import java.net.http.HttpClient;
import java.time.Duration;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 통신 설정과 안전한 계측을 공유합니다. 자동 재시도/리다이렉트는 하지 않습니다. */
public final class RestClients {
  private RestClients() {}

  public static HttpClient transport(Duration connectTimeout) {
    requirePositive(connectTimeout, "HTTP 연결 제한 시간");
    return HttpClient.newBuilder()
        .connectTimeout(connectTimeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  /** transport는 소유한 Spring Bean이 close합니다. URL/본문/헤더는 로그에 넣지 않습니다. */
  public static RestClient create(HttpClient transport, Duration readTimeout) {
    java.util.Objects.requireNonNull(transport, "HTTP 전송 객체가 필요합니다.");
    requirePositive(readTimeout, "HTTP 응답 제한 시간");
    var factory = new JdkClientHttpRequestFactory(transport);
    factory.setReadTimeout(readTimeout);
    return RestClient.builder()
        .requestFactory(factory)
        .requestInterceptor(
            (request, body, execution) -> {
              long start = System.nanoTime();
              try {
                var response = execution.execute(request, body);
                LoggerFactory.getLogger(RestClients.class)
                    .info(
                        "HTTP_REMOTE_RESPONSE method={} status={} elapsed_ms={}",
                        request.getMethod(),
                        response.getStatusCode().value(),
                        (System.nanoTime() - start) / 1_000_000);
                return response;
              } catch (java.io.IOException | RuntimeException error) {
                LoggerFactory.getLogger(RestClients.class)
                    .warn(
                        "HTTP_REMOTE_UNKNOWN method={} type={} elapsed_ms={}",
                        request.getMethod(),
                        error.getClass().getSimpleName(),
                        (System.nanoTime() - start) / 1_000_000);
                throw error;
              }
            })
        .build();
  }

  private static void requirePositive(Duration timeout, String name) {
    if (timeout == null || timeout.isNegative() || timeout.isZero()) {
      throw new IllegalArgumentException(name + "은 양수여야 합니다.");
    }
  }
}
