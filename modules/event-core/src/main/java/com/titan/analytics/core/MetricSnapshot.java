package com.titan.analytics.core;

import java.math.BigDecimal;

/** 누적 스냅샷입니다. 저장할 때 amount를 다시 더하지 말고 version별 최신 행을 읽습니다. */
public record MetricSnapshot(
    String pipeline,
    String scope,
    String subject,
    String category,
    String dimension,
    String unit,
    long minute,
    long version,
    BigDecimal amount,
    java.util.UUID rootUuid,
    java.util.UUID parentUuid) {}
