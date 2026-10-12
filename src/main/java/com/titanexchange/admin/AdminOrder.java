package com.titanexchange.admin;

import java.time.Instant;

public record AdminOrder(
    String orderId,
    String accountId,
    String market,
    String side,
    String price,
    String originalQuantity,
    String filledQuantity,
    String canceledQuantity,
    String remainingQuantity,
    String status,
    Instant createdAt,
    Instant updatedAt,
    String createdRootUuid,
    String lastRootUuid) {}
