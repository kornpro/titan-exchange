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
    String clientIp,
    String action,
    String targetType) {
  public AdminAuditRow(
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
      String clientIp) {
    this(
        occurredAt,
        id,
        adminId,
        commandId,
        targetId,
        reason,
        outcome,
        beforeValues,
        afterValues,
        errorCode,
        rootUuid,
        uuid,
        parentUuid,
        clientIp,
        "ORDER_CANCEL",
        "ORDER");
  }
}
