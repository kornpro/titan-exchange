package com.titanexchange.admin;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AdminOutboxMapper {
  record Job(
      String id,
      String status,
      int attemptCount,
      int maxAttempts,
      String deliveryKey,
      String rootUuid,
      String destination,
      Instant createdAt) {}

  record Attempt(
      int number,
      String outcome,
      Integer httpStatus,
      String errorCode,
      String uuid,
      Instant startedAt) {}

  record Result(
      String requestId,
      String outboxId,
      String reason,
      String code,
      String rootUuid,
      String uuid) {}

  boolean canRetry(@Param("adminId") UUID adminId);

  List<Job> failed(AdminOutboxSearch search);

  Job find(@Param("id") UUID id);

  Job lock(@Param("id") UUID id);

  List<Attempt> attempts(@Param("id") UUID id, @Param("after") int after);

  int startRequest(@Param("adminId") UUID adminId, @Param("result") Result result);

  Result result(@Param("adminId") UUID adminId, @Param("requestId") String requestId);

  int finishRequest(
      @Param("adminId") UUID adminId,
      @Param("requestId") String requestId,
      @Param("code") String code);

  int schedule(@Param("id") UUID id);
}
