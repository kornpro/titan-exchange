package com.titanexchange.bitcoin;

import java.math.BigDecimal;
import java.time.Instant;

/** 시작 자금 변경 자체가 감사 기록입니다. 예전 기록은 덮어쓰지 않습니다. */
public record BitcoinWalletOpening(
    long id,
    String walletKey,
    String clearingAccountId,
    long previousId,
    BigDecimal amount,
    String evidence,
    String reason,
    String adminId,
    String requestId,
    Instant createdAt,
    String rootUuid,
    String uuid) {}
