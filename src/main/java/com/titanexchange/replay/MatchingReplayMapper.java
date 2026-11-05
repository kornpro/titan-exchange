package com.titanexchange.replay;

import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface MatchingReplayMapper {
  @Insert(
      "INSERT INTO exchange.matching_replay_cases(sequence,command_id,body,checksum)"
          + " VALUES(#{sequence},#{command},#{body},#{checksum})")
  void insert(
      @Param("sequence") long sequence,
      @Param("command") UUID command,
      @Param("body") String body,
      @Param("checksum") String checksum);

  record Entry(String body, String checksum) {}

  @Select("SELECT body,checksum FROM exchange.matching_replay_cases WHERE sequence=#{sequence}")
  Entry find(@Param("sequence") long sequence);

  record Command(long sequence, String resultCode) {}

  @Select(
      "SELECT command_sequence AS sequence,result_code FROM exchange.commands WHERE"
          + " command_sequence BETWEEN #{from} AND #{through} ORDER BY command_sequence LIMIT 100")
  java.util.List<Command> commands(@Param("from") long from, @Param("through") long through);

  @Insert(
      "INSERT INTO exchange.matching_replay_cancellations(sequence,command_id,body,checksum)"
          + " VALUES(#{sequence},#{command},#{body},#{checksum})")
  void insertCancellation(
      @Param("sequence") long sequence,
      @Param("command") UUID command,
      @Param("body") String body,
      @Param("checksum") String checksum);

  @Select(
      "SELECT body,checksum FROM exchange.matching_replay_cancellations WHERE sequence=#{sequence}")
  Entry findCancellation(@Param("sequence") long sequence);

  @Select(
      "SELECT id,account_id,market_id,market_rule_version AS rule_version,side,limit_price AS"
          + " price,original_quantity,remaining_quantity,priority_sequence FROM exchange.orders"
          + " WHERE status IN ('OPEN','PARTIALLY_FILLED') ORDER BY priority_sequence LIMIT 1001")
  java.util.List<com.titanexchange.matching.LimitOrder> activeOrders();

  @Insert(
      "INSERT INTO exchange.matching_replay_no_changes(sequence,command_id,body,checksum)"
          + " VALUES(#{sequence},#{command},#{body},#{checksum})")
  void insertNoChange(
      @Param("sequence") long sequence,
      @Param("command") UUID command,
      @Param("body") String body,
      @Param("checksum") String checksum);

  @Select(
      "SELECT body,checksum FROM exchange.matching_replay_no_changes WHERE sequence=#{sequence}")
  Entry findNoChange(@Param("sequence") long sequence);
}
