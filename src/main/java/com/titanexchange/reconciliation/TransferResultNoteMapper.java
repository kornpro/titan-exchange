package com.titanexchange.reconciliation;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface TransferResultNoteMapper {
  boolean canWrite(@Param("adminId") String adminId);

  TransferBatchResult result(
      @Param("batchId") String batchId, @Param("transferId") String transferId);

  Boolean lockResult(@Param("batchId") String batchId, @Param("transferId") String transferId);

  TransferResultNote request(
      @Param("adminId") String adminId, @Param("requestId") String requestId);

  int insert(TransferResultNote note);

  List<TransferResultNote> history(
      @Param("batchId") String batchId,
      @Param("transferId") String transferId,
      @Param("afterId") long afterId);
}
