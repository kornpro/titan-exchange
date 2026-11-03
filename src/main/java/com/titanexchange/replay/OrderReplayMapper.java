package com.titanexchange.replay;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface OrderReplayMapper {
  record Entry(long sequence, String body, String checksum) {}

  @Select("SELECT sequence,body,checksum FROM exchange.order_replay_snapshot WHERE id=1")
  Entry snapshot();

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
}
