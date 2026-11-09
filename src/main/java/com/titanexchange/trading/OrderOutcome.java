package com.titanexchange.trading;

import java.util.UUID;

/** 재요청에 그대로 반환할 처리 당시 결과입니다. 금액·수량은 문자열로 보존합니다. */
public record OrderOutcome(
    UUID commandId,
    String code,
    UUID orderId,
    String status,
    String filledQuantity,
    String canceledQuantity,
    String remainingQuantity,
    UUID rootUuid,
    UUID uuid,
    UUID marketId,
    UUID depositId,
    UUID withdrawalId,
    UUID settlementId,
    UUID rampId) {
  public OrderOutcome(
      UUID commandId,
      String code,
      UUID orderId,
      String status,
      String filledQuantity,
      String canceledQuantity,
      String remainingQuantity,
      UUID rootUuid,
      UUID uuid,
      UUID marketId,
      UUID depositId,
      UUID withdrawalId,
      UUID settlementId) {
    this(
        commandId,
        code,
        orderId,
        status,
        filledQuantity,
        canceledQuantity,
        remainingQuantity,
        rootUuid,
        uuid,
        marketId,
        depositId,
        withdrawalId,
        settlementId,
        null);
  }

  public OrderOutcome(
      UUID commandId,
      String code,
      UUID orderId,
      String status,
      String filledQuantity,
      String canceledQuantity,
      String remainingQuantity,
      UUID rootUuid,
      UUID uuid,
      UUID marketId,
      UUID depositId,
      UUID withdrawalId) {
    this(
        commandId,
        code,
        orderId,
        status,
        filledQuantity,
        canceledQuantity,
        remainingQuantity,
        rootUuid,
        uuid,
        marketId,
        depositId,
        withdrawalId,
        null);
  }

  public OrderOutcome(
      UUID commandId,
      String code,
      UUID orderId,
      String status,
      String filledQuantity,
      String canceledQuantity,
      String remainingQuantity,
      UUID rootUuid,
      UUID uuid,
      UUID marketId,
      UUID depositId) {
    this(
        commandId,
        code,
        orderId,
        status,
        filledQuantity,
        canceledQuantity,
        remainingQuantity,
        rootUuid,
        uuid,
        marketId,
        depositId,
        null);
  }

  public OrderOutcome(
      UUID commandId,
      String code,
      UUID orderId,
      String status,
      String filledQuantity,
      String canceledQuantity,
      String remainingQuantity,
      UUID rootUuid,
      UUID uuid,
      UUID marketId) {
    this(
        commandId,
        code,
        orderId,
        status,
        filledQuantity,
        canceledQuantity,
        remainingQuantity,
        rootUuid,
        uuid,
        marketId,
        null);
  }

  public OrderOutcome(
      UUID commandId,
      String code,
      UUID orderId,
      String status,
      String filledQuantity,
      String canceledQuantity,
      String remainingQuantity,
      UUID rootUuid,
      UUID uuid) {
    this(
        commandId,
        code,
        orderId,
        status,
        filledQuantity,
        canceledQuantity,
        remainingQuantity,
        rootUuid,
        uuid,
        null);
  }
}
