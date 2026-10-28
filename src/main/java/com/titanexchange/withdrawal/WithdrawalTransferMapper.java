package com.titanexchange.withdrawal;

import java.math.BigDecimal;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface WithdrawalTransferMapper {
  default Row next() {
    return nextEnabled(true, false);
  }

  Row nextEnabled(@Param("simulator") boolean simulator, @Param("bitcoin") boolean bitcoin);

  Row find(@Param("id") UUID id);

  Row lock(@Param("id") UUID id);

  boolean due(@Param("id") UUID id);

  boolean owned(@Param("id") UUID id, @Param("attempt") UUID attempt);

  boolean sendEnabled(@Param("id") UUID id);

  int claim(@Param("id") UUID id, @Param("attempt") UUID attempt, @Param("command") UUID command);

  void expire(@Param("id") UUID id);

  void insertAttempt(
      @Param("row") Row row,
      @Param("attempt") UUID attempt,
      @Param("operation") String operation,
      @Param("root") UUID root,
      @Param("parent") UUID parent);

  String operation(@Param("attempt") UUID attempt);

  int finishAttempt(@Param("attempt") UUID attempt, @Param("result") WalletGateway.Result result);

  int finish(
      @Param("id") UUID id,
      @Param("attempt") UUID attempt,
      @Param("status") String status,
      @Param("provider") String provider,
      @Param("terminal") boolean terminal,
      @Param("command") UUID command);

  record Row(
      UUID id,
      UUID accountId,
      String asset,
      String address,
      String memo,
      BigDecimal amount,
      BigDecimal fee,
      String status,
      UUID transferKey,
      String providerId,
      int attemptCount,
      UUID leaseOwner,
      UUID rootUuid,
      UUID parentUuid) {}
}
