package com.titanexchange.admin;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 출금 한 건의 운영 정보만 읽습니다. 고객 API에서는 사용하지 않습니다. */
@Mapper
public interface AdminWithdrawalHistoryMapper {
  @org.apache.ibatis.annotations.Select(
      "SELECT mining_fee AS amount,fee_command_id::text AS commandId,expense_account_id::text AS"
          + " expenseAccount FROM exchange.bitcoin_signed_withdrawals WHERE withdrawal_id=#{id}")
  MiningFee miningFee(@Param("id") UUID id);

  record MiningFee(java.math.BigDecimal amount, String commandId, String expenseAccount) {}

  Transfer transfer(@Param("id") UUID id);

  List<Attempt> attempts(@Param("id") UUID id, @Param("before") Integer before);

  record Transfer(
      UUID rootUuid,
      UUID transferKey,
      String providerId,
      int attemptCount,
      UUID leaseOwner,
      Instant leaseUntil,
      boolean leaseExpired,
      Instant nextCheckAt,
      Instant updatedAt,
      Instant completedAt) {}

  record Attempt(
      UUID id,
      int number,
      String operation,
      String outcome,
      Instant startedAt,
      Instant completedAt,
      Integer httpStatus,
      String errorCode,
      String providerId,
      UUID rootUuid,
      UUID parentUuid) {}
}
