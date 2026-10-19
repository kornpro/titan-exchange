package com.titanexchange.deposit;

import java.math.BigDecimal;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface SimulatedDepositMapper {
  @Select(
      "SELECT id,root_uuid AS rootUuid FROM simulated_wallet.deposits WHERE"
          + " processed_revision<revision AND next_check_at<=clock_timestamp() ORDER BY"
          + " next_check_at,id LIMIT 1")
  Candidate next();

  @Select(
      "SELECT id,transaction_hash AS transactionHash,event_index AS"
          + " eventIndex,asset,address,memo,amount,confirmations,valid,revision FROM"
          + " simulated_wallet.deposits WHERE id=#{id} FOR UPDATE")
  Row lock(@Param("id") UUID id);

  @Update(
      "UPDATE simulated_wallet.deposits SET processed_revision=CASE WHEN #{done} THEN revision ELSE"
          + " processed_revision END,next_check_at=clock_timestamp()+interval '5 seconds' WHERE"
          + " id=#{id}")
  void finish(@Param("id") UUID id, @Param("done") boolean done);

  record Candidate(UUID id, UUID rootUuid) {}

  record Row(
      UUID id,
      String transactionHash,
      long eventIndex,
      String asset,
      String address,
      String memo,
      BigDecimal amount,
      int confirmations,
      boolean valid,
      long revision) {}
}
