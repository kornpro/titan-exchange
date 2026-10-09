package com.titanexchange.api;

import java.time.Instant;

/** 수량는 문자열로 반환하여 고객 프로그램의 부동소수점 변환을 피합니다. */
public record OrderDetail(
    String orderId,
    String market,
    String side,
    String price,
    String originalQuantity,
    String filledQuantity,
    String canceledQuantity,
    String remainingQuantity,
    String status,
    Instant createdAt,
    Instant updatedAt) {}
