package com.titanexchange.outbox;

/** DB에서 읽은 발송 대상. URL은 이 행이나 본문에서 받지 않습니다. */
public record OutboxJob(
    String id,
    String deliveryKey,
    String rootUuid,
    String parentUuid,
    String destination,
    String body,
    int attemptCount,
    int maxAttempts) {}
