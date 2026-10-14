package com.titanexchange.reconciliation;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BalanceIssueNoteMapper {
  boolean canWrite(@Param("adminId") String adminId);

  BalanceIssue issue(
      @Param("batchId") String batchId,
      @Param("accountId") String accountId,
      @Param("asset") String asset);

  Boolean lockIssue(
      @Param("batchId") String batchId,
      @Param("accountId") String accountId,
      @Param("asset") String asset);

  BalanceIssueNote request(@Param("adminId") String adminId, @Param("requestId") String requestId);

  int insert(BalanceIssueNote note);

  List<BalanceIssueNote> history(
      @Param("batchId") String batchId,
      @Param("accountId") String accountId,
      @Param("asset") String asset,
      @Param("afterId") long afterId);
}
