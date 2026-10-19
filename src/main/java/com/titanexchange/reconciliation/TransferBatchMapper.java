package com.titanexchange.reconciliation;

import java.time.Instant;
import java.util.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface TransferBatchMapper {
  record Target(String id, Instant createdAt) {}

  boolean acquire();

  TransferBatch pending();

  TransferBatch find(@Param("id") UUID id);

  TransferBatch request(@Param("adminId") UUID adminId, @Param("requestId") UUID requestId);

  void insert(
      @Param("id") UUID id,
      @Param("adminId") UUID adminId,
      @Param("requestId") UUID requestId,
      @Param("kind") String kind,
      @Param("from") Instant from,
      @Param("to") Instant to,
      @Param("root") UUID root);

  Target next(TransferBatch batch);

  void save(TransferBatchResult result);

  void advance(
      @Param("id") String id,
      @Param("target") Target target,
      @Param("mismatch") int mismatch,
      @Param("error") int error);

  void complete(@Param("id") String id);

  List<TransferBatch> history(TransferBatchSearch search);

  List<TransferBatchResult> results(
      @Param("batchId") UUID batchId,
      @Param("afterTime") Instant afterTime,
      @Param("afterId") UUID afterId,
      @Param("issuesOnly") boolean issuesOnly);
}
