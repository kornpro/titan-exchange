package com.titanexchange.reconciliation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface OrderCheckMapper {
  Order findOrder(@Param("orderId") UUID orderId);

  TradeTotals tradeTotals(@Param("orderId") UUID orderId, @Param("createdAt") Instant createdAt);

  long mismatchedSettlements(
      @Param("orderId") UUID orderId,
      @Param("createdAt") Instant createdAt,
      @Param("feeAccount") String feeAccount);

  BigDecimal reservedBalance(@Param("accountId") String accountId, @Param("asset") String asset);

  BigDecimal reservedOrders(@Param("accountId") String accountId, @Param("asset") String asset);

  record Order(
      String orderId,
      String accountId,
      String side,
      BigDecimal price,
      BigDecimal remainingQuantity,
      BigDecimal filledQuantity,
      String reservedAsset,
      BigDecimal reservedAmount,
      String baseAsset,
      String quoteAsset,
      BigDecimal feeRate,
      int quoteDecimalPlaces,
      Instant createdAt,
      Instant checkedAt) {}

  record TradeTotals(BigDecimal quantity, long tradeCount, long brokenLinks, long brokenLedgers) {}
}
