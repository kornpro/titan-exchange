package com.titanexchange.admin;

import java.time.Instant;
import java.util.UUID;

public record AdminAuditRow(
    Instant occurredAt,
    UUID id,
    UUID adminId,
    UUID commandId,
    String targetId,
    String reason,
    String outcome,
    String beforeValues,
    String afterValues,
    String errorCode,
    UUID rootUuid,
    UUID uuid,
    UUID parentUuid,
    String clientIp) {}
