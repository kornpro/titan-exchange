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
}
