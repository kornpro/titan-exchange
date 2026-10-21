package com.titanexchange.config;

import java.net.URI;

/** 서버 설정의 외부 주소만 검사합니다. DNS·연결·인증서 검증을 대신하지 않습니다. */
public final class HttpsEndpoint {
  private HttpsEndpoint() {}

  public static URI require(String value) {
    URI uri;
    try {
      uri = URI.create(value);
    } catch (IllegalArgumentException | NullPointerException invalid) {
      // URI 파싱 오류의 원문·cause에는 주소의 비밀값이 포함될 수 있습니다.
      throw invalidAddress();
    }
    if (!"https".equalsIgnoreCase(uri.getScheme())
        || uri.getHost() == null
        || uri.getUserInfo() != null
        || uri.getFragment() != null
        || uri.getPort() == 0
        || uri.getPort() > 65535) {
      throw invalidAddress();
    }
    return uri;
  }

  public static URI issuer(String value) {
    URI uri = require(value);
    if (uri.getRawQuery() != null) throw invalidAddress();
    return uri;
  }

  private static IllegalArgumentException invalidAddress() {
    return new IllegalArgumentException(
        "외부 주소에 유효한 HTTPS 호스트·포트가 필요하며 사용자 정보·fragment는 허용하지 않습니다. issuer에는 query도 허용하지 않습니다.");
  }
}
