package com.titanexchange.replay;

import java.util.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface FinancialArchiveMapper {
  record Archive(
      UUID id,
      UUID datasetId,
      long fromSequence,
      long throughSequence,
      String fileChecksum,
      String reason) {}

  record Action(UUID archiveId, long expectedSequence, int affected, String reason) {}

  @Select("SELECT dataset_id FROM exchange.financial_replay_identity WHERE id=1")
  String dataset();

  @Select(
      "SELECT id,dataset_id,from_sequence,through_sequence,file_checksum,reason FROM"
          + " exchange.financial_replay_archives WHERE id=#{id}")
  @Results(id = "financialArchive")
  @ConstructorArgs({
    @Arg(
        column = "id",
        javaType = UUID.class,
        typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
    @Arg(
        column = "dataset_id",
        javaType = UUID.class,
        typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
    @Arg(column = "from_sequence", javaType = long.class),
    @Arg(column = "through_sequence", javaType = long.class),
    @Arg(column = "file_checksum", javaType = String.class),
    @Arg(column = "reason", javaType = String.class)
  })
  Archive archive(@Param("id") UUID id);

  @Select(
      "SELECT id,dataset_id,from_sequence,through_sequence,file_checksum,reason FROM"
          + " exchange.financial_replay_archives ORDER BY recorded_at DESC,id DESC LIMIT 20")
  @ResultMap("financialArchive")
  List<Archive> archives();

  @Select(
      "SELECT archive_id,expected_sequence,affected,reason FROM"
          + " exchange.financial_replay_maintenance WHERE admin_id=#{admin} AND"
          + " request_id=#{request} AND action=#{action}")
  @ConstructorArgs({
    @Arg(
        column = "archive_id",
        javaType = UUID.class,
        typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
    @Arg(column = "expected_sequence", javaType = long.class),
    @Arg(column = "affected", javaType = int.class),
    @Arg(column = "reason", javaType = String.class)
  })
  Action previous(
      @Param("admin") UUID admin, @Param("request") UUID request, @Param("action") String action);

  @Insert(
      """
      INSERT INTO exchange.financial_replay_archives(id,dataset_id,from_sequence,through_sequence,file_checksum,admin_id,request_id,reason)
      VALUES(#{id},#{dataset},#{from},#{through},#{checksum},#{admin},#{request},#{reason})
      """)
  void insert(
      @Param("id") UUID id,
      @Param("dataset") UUID dataset,
      @Param("from") long from,
      @Param("through") long through,
      @Param("checksum") String checksum,
      @Param("admin") UUID admin,
      @Param("request") UUID request,
      @Param("reason") String reason);

  @Update(
      """
      UPDATE exchange.financial_replay_snapshot SET sequence=#{sequence},body=#{body},
      checksum=#{checksum},admin_id=#{admin},reason=#{reason},recorded_at=CURRENT_TIMESTAMP WHERE id=1
      """)
  int replace(
      @Param("sequence") long sequence,
      @Param("body") String body,
      @Param("checksum") String checksum,
      @Param("admin") UUID admin,
      @Param("reason") String reason);

  @Delete(
      """
      DELETE FROM exchange.financial_replay_journal WHERE sequence IN
      (SELECT sequence FROM exchange.financial_replay_journal WHERE sequence>#{from} AND sequence<=#{through}
       ORDER BY sequence LIMIT 1000)
      """)
  int prune(@Param("from") long from, @Param("through") long through);

  @Insert(
      """
      INSERT INTO exchange.financial_replay_maintenance(admin_id,request_id,archive_id,action,
      expected_sequence,affected,reason,before_body,before_checksum,root_uuid,uuid)
      VALUES(#{admin},#{request},#{archive},#{action},#{sequence},#{affected},#{reason},#{before},#{checksum},#{root},#{uuid})
      """)
  void audit(
      @Param("admin") UUID admin,
      @Param("request") UUID request,
      @Param("archive") UUID archive,
      @Param("action") String action,
      @Param("sequence") long sequence,
      @Param("affected") int affected,
      @Param("reason") String reason,
      @Param("before") String before,
      @Param("checksum") String checksum,
      @Param("root") UUID root,
      @Param("uuid") UUID uuid);
}
