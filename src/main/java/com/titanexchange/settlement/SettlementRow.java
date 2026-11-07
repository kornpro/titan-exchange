package com.titanexchange.settlement;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** DB 행을 읽기 위한 값. 돈과 주소의 계약은 생성 시 고정합니다. */
public record SettlementRow(
    String id,
    String partnerId,
    String accountId,
    String clearingAccountId,
    String feeAccountId,
    String asset,
    BigDecimal amount,
    BigDecimal fee,
    String beneficiary,
    String zoneId,
    LocalDate businessDate,
    Instant submitBefore,
    Instant dueAt,
    String status,
    BigDecimal paid,
    BigDecimal chargedFee,
    BigDecimal reservedAmount,
    String providerId,
    Instant completedAt,
    int attempts,
    String owner,
    Instant leaseUntil,
    Instant nextAt,
    String checkStatus,
    String rootUuid,
    String parentUuid,
    boolean canSend) {}
