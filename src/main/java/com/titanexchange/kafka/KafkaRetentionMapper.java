package com.titanexchange.kafka;

import java.time.Instant;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface KafkaRetentionMapper {
  String CANDIDATES =
      """
      SELECT d.outbox_id FROM exchange.kafka_order_deliveries d
      WHERE d.delivered_at < #{cutoff}
        AND d.command_sequence < (SELECT max(command_sequence) FROM exchange.kafka_order_deliveries)
        AND EXISTS (SELECT 1 FROM exchange.kafka_order_receipts r
                    WHERE r.event_id=d.outbox_id AND r.command_sequence=d.command_sequence
                      AND r.received_at < #{cutoff})
      ORDER BY d.delivered_at,d.outbox_id LIMIT 100
      """;

  @Select("SELECT count(*) FROM (" + CANDIDATES + ") candidates")
  @Options(timeout = 3)
  int preview(@Param("cutoff") Instant cutoff);

  @Select(
      value =
          "WITH candidates AS ("
              + CANDIDATES
              + " FOR UPDATE OF d SKIP LOCKED), removed AS (DELETE FROM"
              + " exchange.kafka_order_deliveries d USING candidates c WHERE"
              + " d.outbox_id=c.outbox_id RETURNING d.outbox_id) SELECT count(*) FROM removed",
      affectData = true)
  @Options(flushCache = Options.FlushCachePolicy.TRUE, timeout = 3)
  int deleteBatch(@Param("cutoff") Instant cutoff);

  @Insert(
      "INSERT INTO exchange.kafka_retention_runs(id,cutoff,dry_run,affected_count)"
          + " VALUES(#{id},#{cutoff},#{dryRun},#{count})")
  void record(
      @Param("id") UUID id,
      @Param("cutoff") Instant cutoff,
      @Param("dryRun") boolean dryRun,
      @Param("count") int count);
}
