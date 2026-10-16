package com.titanexchange.trading;

import java.math.BigDecimal;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface WithdrawalMapper {
  Rule rule(@Param("asset") String asset);

  boolean canDecide(
      @Param("request") AdminWithdrawalDecision request, @Param("permission") String permission);

  Row find(@Param("id") UUID id);

  Row findOwned(@Param("id") UUID id, @Param("account") UUID account);

  void insert(
      @Param("id") UUID id,
      @Param("account") UUID account,
      @Param("request") RequestWithdrawal request,
      @Param("rule") Rule rule,
      @Param("reserved") BigDecimal reserved,
      @Param("command") TradingRows.Command command);

  int change(
      @Param("id") UUID id,
      @Param("status") String status,
      @Param("reserved") BigDecimal reserved,
      @Param("command") UUID command);

  void event(
      @Param("id") UUID id,
      @Param("command") TradingRows.Command command,
      @Param("from") String from,
      @Param("to") String to);

  int finishCommand(
      @Param("id") UUID id, @Param("code") String code, @Param("succeeded") boolean succeeded);

  record Rule(
      int version, int decimalPlaces, BigDecimal minimum, BigDecimal maximum, BigDecimal fee) {}

  record Row(
      UUID id,
      UUID accountId,
      String asset,
      String status,
      BigDecimal amount,
      BigDecimal fee,
      BigDecimal reservedAmount) {}
}
