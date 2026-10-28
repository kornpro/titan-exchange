package com.titanexchange.trading;

import java.math.BigDecimal;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface DepositMapper {
  int finishCommand(
      @Param("id") UUID id, @Param("code") String code, @Param("succeeded") boolean succeeded);

  boolean systemActor(@Param("actor") UUID actor);

  boolean clearingAccount(@Param("account") UUID account);

  Integer assetScale(@Param("asset") String asset);

  Address address(@Param("request") ObserveDeposit request, @Param("network") String network);

  Row findEvent(
      @Param("hash") String hash, @Param("index") long index, @Param("network") String network);

  Row find(@Param("id") UUID id);

  boolean creditEnabled(@Param("id") UUID id);

  void insert(
      @Param("id") UUID id,
      @Param("request") ObserveDeposit request,
      @Param("network") String network,
      @Param("address") Address address,
      @Param("status") String status,
      @Param("reason") String reason,
      @Param("command") TradingRows.Command command);

  void observe(
      @Param("id") UUID id,
      @Param("confirmations") int confirmations,
      @Param("status") String status,
      @Param("reason") String reason);

  int credit(@Param("id") UUID id, @Param("command") UUID command);

  void event(
      @Param("id") UUID id,
      @Param("command") TradingRows.Command command,
      @Param("from") String from,
      @Param("to") String to,
      @Param("reason") String reason);

  record Address(UUID id, UUID accountId, int version, boolean enabled) {}

  record Row(
      UUID id,
      String asset,
      String transactionHash,
      long eventIndex,
      String address,
      String memo,
      BigDecimal amount,
      int confirmations,
      String status,
      UUID accountId,
      int requiredConfirmations) {}
}
