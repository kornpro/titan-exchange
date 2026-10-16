package com.titanexchange.api;

import java.time.Instant;

public record WithdrawalView(
    String id,
    String accountId,
    String asset,
    String network,
    String address,
    String memo,
    String amount,
    String fee,
    String reservedAmount,
    String status,
    Instant createdAt,
    Instant updatedAt) {}
