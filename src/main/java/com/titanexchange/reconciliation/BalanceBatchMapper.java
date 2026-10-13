package com.titanexchange.reconciliation;

import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BalanceBatchMapper {
  record Target(String accountId, String asset) {}

  boolean acquire();

  BalanceBatch running();

  boolean due(@Param("intervalSeconds") int intervalSeconds);

  Target upper();

  void start(
      @Param("id") String id, @Param("rootUuid") String rootUuid, @Param("upper") Target upper);

  Target next(BalanceBatch batch);

  void issue(BalanceIssue issue);

  void advance(
      @Param("id") String id,
      @Param("target") Target target,
      @Param("mismatch") int mismatch,
      @Param("error") int error);

  void complete(@Param("id") String id);

  BalanceBatch find(@Param("id") String id);

  List<BalanceBatch> history(
      @Param("from") Instant from,
      @Param("to") Instant to,
      @Param("afterTime") Instant afterTime,
      @Param("afterId") String afterId);

  List<BalanceIssue> issues(
      @Param("batchId") String batchId,
      @Param("afterAccount") String afterAccount,
      @Param("afterAsset") String afterAsset);
}
