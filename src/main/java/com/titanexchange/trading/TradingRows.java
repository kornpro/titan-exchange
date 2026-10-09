package com.titanexchange.trading;

import com.titanexchange.matching.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Mapper와 서비스 사이에서 사용하는 명시적인 DB 행입니다. */
public final class TradingRows {
  private TradingRows() {}

  public record EngineState(long epoch, UUID owner, long sequence) {}

  public record Customer(UUID id, String status) {}

  public record SavedCommand(String payloadHash, String responseBody) {}

  public record Market(
      UUID marketId,
      String baseAsset,
      String quoteAsset,
      String status,
      boolean baseEnabled,
      boolean quoteEnabled,
      int version,
      int baseDecimalPlaces,
      int quoteDecimalPlaces,
      BigDecimal priceTick,
      BigDecimal quantityStep,
      BigDecimal minOrderAmount,
      BigDecimal maxOrderAmount,
      BigDecimal maxOrderQuantity,
      BigDecimal feeRate) {
    public MarketRules rules() {
      return new MarketRules(
          marketId,
          version,
          baseDecimalPlaces,
          quoteDecimalPlaces,
          priceTick,
          quantityStep,
          minOrderAmount,
          maxOrderAmount,
          maxOrderQuantity,
          feeRate);
    }
  }

  public record ActiveOrder(
      UUID id,
      UUID accountId,
      UUID marketId,
      int ruleVersion,
      Side side,
      BigDecimal price,
      BigDecimal originalQuantity,
      BigDecimal remainingQuantity,
      long prioritySequence,
      String reservedAsset,
      BigDecimal reservedAmount) {
    public LimitOrder order() {
      return new LimitOrder(
          id,
          accountId,
          marketId,
          ruleVersion,
          side,
          price,
          originalQuantity,
          remainingQuantity,
          prioritySequence);
    }
  }

  public record Command(
      UUID id,
      UUID actorId,
      String requestId,
      String payloadHash,
      long sequence,
      UUID rootUuid,
      UUID executionUuid,
      UUID parentUuid,
      Instant receivedAt,
      Instant recordedAt,
      String type) {
    public Command(
        UUID id,
        UUID actorId,
        String requestId,
        String payloadHash,
        long sequence,
        UUID rootUuid,
        UUID executionUuid,
        UUID parentUuid,
        Instant receivedAt,
        Instant recordedAt) {
      this(
          id,
          actorId,
          requestId,
          payloadHash,
          sequence,
          rootUuid,
          executionUuid,
          parentUuid,
          receivedAt,
          recordedAt,
          "PLACE_ORDER");
    }
  }

  public record CancelTarget(
      UUID id,
      UUID marketId,
      String status,
      BigDecimal filledQuantity,
      BigDecimal canceledQuantity,
      BigDecimal remainingQuantity,
      String reservedAsset,
      BigDecimal reservedAmount) {}
}
