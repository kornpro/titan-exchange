package com.titan.analytics.titan;

import com.titan.analytics.core.AnalyticsEvent;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 거래소 전용 변환입니다. 공유 모듈에는 고객 ID나 체결의 의미를 넣지 않습니다. */
public final class TitanEvents {
  private final byte[] secret;

  public TitanEvents(String secret) {
    if (secret == null || secret.length() < 32)
      throw new IllegalArgumentException("Analytics HMAC key needs 32+ characters");
    this.secret = secret.getBytes(StandardCharsets.UTF_8);
  }

  public String subject(String principalId) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(principalId.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.GeneralSecurityException error) {
      throw new IllegalStateException(error);
    }
  }

  public AnalyticsEvent business(
      UUID id,
      Instant occurredAt,
      String principal,
      String category,
      String market,
      BigDecimal amount,
      String unit,
      UUID root,
      UUID parent) {
    return new AnalyticsEvent(
        1,
        id,
        occurredAt,
        Instant.now(),
        subject(principal),
        category,
        market,
        amount,
        unit,
        root,
        parent);
  }

  public AnalyticsEvent behavior(
      UUID id, Instant occurredAt, String principal, String page, UUID root, UUID parent) {
    if (!Set.of("TRADE", "SECURITY", "TRANSFERS").contains(page))
      throw new IllegalArgumentException("Unknown page");
    return business(
        id, occurredAt, principal, "PAGE_VIEW", page, BigDecimal.ZERO, "NONE", root, parent);
  }
}
