package com.titanexchange.bitcoin;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BitcoinWalletHistoryMapper {
  @Select(
      "SELECT unavailable_count AS unavailableCount,incident_status AS incidentStatus,revision FROM"
          + " exchange.bitcoin_wallet_check_schedule WHERE id=1 AND next_run_at <="
          + " clock_timestamp()")
  State due();

  @Insert(
      """
      INSERT INTO exchange.bitcoin_wallet_check_runs(id,checked_at,status,result_json,root_uuid,alert_enqueued)
      VALUES(#{id},#{result.checkedAt},#{result.status},CAST(#{json} AS jsonb),#{id},#{alert})
      """)
  void insert(
      @Param("id") UUID id,
      @Param("result") BitcoinWalletCheck result,
      @Param("json") String json,
      @Param("alert") boolean alert);

  @Insert(
      "INSERT INTO exchange.operational_alerts(kind,source_id) VALUES(#{kind},#{id}) ON"
          + " CONFLICT(kind,source_id) DO NOTHING")
  int enqueue(@Param("kind") String kind, @Param("id") UUID id);

  @Update(
      """
      UPDATE exchange.bitcoin_wallet_check_schedule
      SET revision=revision+1,next_run_at=clock_timestamp()+#{seconds}*interval '1 second',
        unavailable_count=#{unavailable},incident_status=#{incident,jdbcType=VARCHAR}
      WHERE id=1 AND revision=#{revision}
      """)
  int advance(
      @Param("revision") long revision,
      @Param("seconds") int seconds,
      @Param("unavailable") int unavailable,
      @Param("incident") String incident);

  @Select(
      """
      <script>
      SELECT sequence,id::text,checked_at AS checkedAt,status,result_json->>'message' AS message,
        result_json->>'difference' AS difference,root_uuid::text AS rootUuid,alert_enqueued AS alertEnqueued
      FROM exchange.bitcoin_wallet_check_runs
      <if test="before != null">WHERE sequence &lt; #{before}</if>
      ORDER BY sequence DESC LIMIT 51
      </script>
      """)
  List<Row> page(@Param("before") Long before);

  record State(int unavailableCount, String incidentStatus, long revision) {}

  record Row(
      long sequence,
      String id,
      Instant checkedAt,
      String status,
      String message,
      String difference,
      String rootUuid,
      boolean alertEnqueued) {}
}
