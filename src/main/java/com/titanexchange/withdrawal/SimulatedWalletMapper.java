package com.titanexchange.withdrawal;

import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface SimulatedWalletMapper {
  @Insert(
      "INSERT INTO simulated_wallet.transfers(transfer_key,payload,transaction_id)"
          + " VALUES(#{key},#{payload},#{transaction}) ON CONFLICT(transfer_key) DO NOTHING")
  void insert(
      @Param("key") UUID key,
      @Param("payload") String payload,
      @Param("transaction") String transaction);

  @Select(
      "SELECT payload,transaction_id AS transactionId,accepted_at + interval '3 seconds' <="
          + " clock_timestamp() AS confirmed FROM simulated_wallet.transfers WHERE"
          + " transfer_key=#{key}")
  Row find(@Param("key") UUID key);

  record Row(String payload, String transactionId, boolean confirmed) {}
}
