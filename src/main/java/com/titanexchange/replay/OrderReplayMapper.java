package com.titanexchange.replay;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface OrderReplayMapper {
  record Entry(long sequence, String body, String checksum) {}

  @Select("SELECT sequence,body,checksum FROM exchange.order_replay_snapshot WHERE id=1")
  Entry snapshot();

  @Select(
      "SELECT sequence,body,checksum FROM exchange.order_replay_snapshot_history WHERE"
          + " sequence=#{sequence}")
  Entry archivedSnapshot(@Param("sequence") long sequence);

  @Select("SELECT last_command_sequence FROM exchange.engine_state WHERE id=1 FOR UPDATE")
  long lockSequence();

  @Select("SELECT last_command_sequence FROM exchange.engine_state WHERE id=1")
  long sequence();

  @Select(
      "SELECT body::text FROM exchange.order_replay_rows WHERE status IN"
          + " ('OPEN','PARTIALLY_FILLED') ORDER BY priority_sequence LIMIT 10001")
  List<String> activeOrders();

  @Insert(
      "INSERT INTO exchange.order_replay_snapshot(id,sequence,body,checksum)"
          + " VALUES(1,#{sequence},#{body},#{checksum})")
  void saveSnapshot(
      @Param("sequence") long sequence,
      @Param("body") String body,
      @Param("checksum") String checksum);

  @Select(
      "SELECT sequence,body,checksum FROM exchange.order_replay_journal WHERE sequence>#{after} AND"
          + " sequence<=#{through} ORDER BY sequence LIMIT 100")
  List<Entry> page(@Param("after") long after, @Param("through") long through);

  record Rotation(long sequence, long nextSequence, String reason) {}

  @Select(
      "SELECT sequence,next_sequence,reason FROM exchange.order_replay_snapshot_history WHERE"
          + " admin_id=#{admin} AND request_id=#{request}")
  Rotation previousRequest(
      @Param("admin") java.util.UUID admin, @Param("request") java.util.UUID request);

  @Insert(
      "INSERT INTO"
          + " exchange.order_replay_snapshot_history(sequence,body,checksum,next_sequence,next_checksum,admin_id,request_id,reason,root_uuid,uuid)"
          + " VALUES(#{old.sequence},#{old.body},#{old.checksum},#{next},#{nextChecksum},#{admin},#{request},#{reason},#{root},#{uuid})")
  void archive(
      @Param("old") Entry old,
      @Param("next") long next,
      @Param("nextChecksum") String nextChecksum,
      @Param("admin") java.util.UUID admin,
      @Param("request") java.util.UUID request,
      @Param("reason") String reason,
      @Param("root") java.util.UUID root,
      @Param("uuid") java.util.UUID uuid);

  @Update(
      "UPDATE exchange.order_replay_snapshot SET"
          + " sequence=#{next},body=#{body},checksum=#{checksum},recorded_at=CURRENT_TIMESTAMP"
          + " WHERE id=1 AND sequence=#{previous}")
  int replaceSnapshot(
      @Param("previous") long previous,
      @Param("next") long next,
      @Param("body") String body,
      @Param("checksum") String checksum);

  record History(
      long sequence,
      long nextSequence,
      String adminId,
      String requestId,
      String reason,
      java.time.Instant recordedAt) {}

  @Select(
      "SELECT sequence,next_sequence,admin_id::text,request_id::text,reason,recorded_at FROM"
          + " exchange.order_replay_snapshot_history ORDER BY sequence DESC LIMIT 20")
  List<History> history();

  record Restoration(
      long sourceSequence, long previousSequence, long restoredSequence, String reason) {}

  @Select(
      "SELECT source_sequence,previous_sequence,restored_sequence,reason FROM"
          + " exchange.order_replay_snapshot_restorations WHERE admin_id=#{admin} AND"
          + " request_id=#{request}")
  Restoration previousRestoration(
      @Param("admin") java.util.UUID admin, @Param("request") java.util.UUID request);

  @Insert(
      "INSERT INTO"
          + " exchange.order_replay_snapshot_restorations(admin_id,request_id,source_sequence,previous_sequence,previous_body,previous_checksum,restored_sequence,restored_checksum,reason,root_uuid,uuid)"
          + " VALUES(#{admin},#{request},#{source},#{old.sequence},#{old.body},#{old.checksum},#{next},#{checksum},#{reason},#{root},#{uuid})")
  void recordRestoration(
      @Param("admin") java.util.UUID admin,
      @Param("request") java.util.UUID request,
      @Param("source") long source,
      @Param("old") Entry old,
      @Param("next") long next,
      @Param("checksum") String checksum,
      @Param("reason") String reason,
      @Param("root") java.util.UUID root,
      @Param("uuid") java.util.UUID uuid);

  record RestorationHistory(
      long id,
      long sourceSequence,
      long previousSequence,
      long restoredSequence,
      String adminId,
      String requestId,
      String reason,
      java.time.Instant recordedAt) {}

  @Select(
      "SELECT"
          + " id,source_sequence,previous_sequence,restored_sequence,admin_id::text,request_id::text,reason,recorded_at"
          + " FROM exchange.order_replay_snapshot_restorations ORDER BY id DESC LIMIT 20")
  List<RestorationHistory> restorations();
}
