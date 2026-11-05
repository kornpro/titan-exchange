package com.titanexchange.replay;

import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BalanceDecisionMapper {
  @Insert(
      "INSERT INTO exchange.balance_decision_replay(sequence,command_id,body,checksum)"
          + " VALUES(#{sequence},#{command},#{body},#{checksum})")
  void insert(
      @Param("sequence") long sequence,
      @Param("command") UUID command,
      @Param("body") String body,
      @Param("checksum") String checksum);

  @Select("SELECT body,checksum FROM exchange.balance_decision_replay WHERE sequence=#{sequence}")
  MatchingReplayMapper.Entry find(@Param("sequence") long sequence);
}
