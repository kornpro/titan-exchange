package com.titanexchange.api;

import java.time.Instant;

public record DepositView(
    String id,
    String accountId,
    String asset,
    String network,
    String transactionHash,
    long eventIndex,
    String address,
    String memo,
    String amount,
    int confirmations,
    Integer requiredConfirmations,
    String status,
    String reasonCode,
    String rootUuid,
    Instant createdAt,
    Instant updatedAt) {}
