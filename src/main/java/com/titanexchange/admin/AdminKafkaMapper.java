package com.titanexchange.admin;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AdminKafkaMapper {
  record Pending(
      long commandSequence, int attemptCount, UUID lastAttemptUuid, Instant lastAttemptAt) {}

  record Progress(long registeredSequence, long receivedSequence, Instant receivedAt) {}

  // 전체 COUNT 대신 인덱스에서 앞의 21건만 읽습니다. 화면에는 20건까지 표시합니다.
  @Select(
      """
      SELECT command_sequence,attempt_count,last_attempt_uuid,last_attempt_at
      FROM exchange.kafka_order_deliveries WHERE delivered_at IS NULL
      ORDER BY command_sequence LIMIT 21
      """)
  List<Pending> pending();

  @Select(
      """
      SELECT COALESCE((SELECT command_sequence FROM exchange.kafka_order_deliveries
                      ORDER BY command_sequence DESC LIMIT 1),0) AS registered_sequence,
             c.last_sequence AS received_sequence, r.received_at
      FROM exchange.kafka_order_checkpoint c
      LEFT JOIN exchange.kafka_order_receipts r ON r.command_sequence=c.last_sequence
      WHERE c.id=1
      """)
  Progress progress();
}
