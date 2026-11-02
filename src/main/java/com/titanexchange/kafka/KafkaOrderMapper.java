package com.titanexchange.kafka;

import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface KafkaOrderMapper {
  record Pending(UUID eventId, long commandSequence, UUID rootUuid, UUID parentUuid, String body) {}

  @Select(
      """
      SELECT d.outbox_id AS event_id,d.command_sequence,o.root_uuid,o.parent_uuid,p.body::text
      FROM exchange.kafka_order_deliveries d
      JOIN exchange.outbox o ON o.id=d.outbox_id
      LEFT JOIN exchange.outbox_payloads p ON p.outbox_id=d.outbox_id
      WHERE d.delivered_at IS NULL ORDER BY d.command_sequence LIMIT 1
      """)
  Pending head();

  @Select(
      """
      SELECT count(*) >= #{limit} FROM (
        SELECT command_sequence FROM exchange.kafka_order_deliveries
        WHERE delivered_at IS NULL ORDER BY command_sequence LIMIT #{limit}
      ) pending
      """)
  @Options(timeout = 3)
  boolean pendingLimitReached(@Param("limit") int limit);

  @Select(
      "SELECT m.symbol FROM exchange.orders o JOIN exchange.markets m ON m.id=o.market_id WHERE"
          + " o.id=#{id}")
  String orderMarket(@Param("id") UUID id);

  @Select("SELECT last_sequence FROM exchange.kafka_order_checkpoint WHERE id=1 FOR UPDATE")
  long lockCheckpoint();

  @Select("SELECT command_sequence FROM exchange.kafka_order_receipts WHERE event_id=#{id}")
  Long receivedSequence(@Param("id") UUID id);

  @Select(
      "SELECT body=CAST(#{body} AS jsonb) FROM exchange.kafka_order_receipts WHERE event_id=#{id}")
  boolean sameBody(@Param("id") UUID id, @Param("body") String body);

  @Insert(
      "INSERT INTO exchange.kafka_order_receipts(event_id,command_sequence,body)"
          + " VALUES(#{id},#{sequence},CAST(#{body} AS jsonb))")
  void insertReceipt(
      @Param("id") UUID id, @Param("sequence") long sequence, @Param("body") String body);

  @Update("UPDATE exchange.kafka_order_checkpoint SET last_sequence=#{sequence} WHERE id=1")
  void advance(@Param("sequence") long sequence);
}
