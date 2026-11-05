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
}
