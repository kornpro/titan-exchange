package com.titanexchange.outbox;

import org.apache.ibatis.annotations.*;

@Mapper
public interface OutboxMapper {
  OutboxJob findReady();

  OutboxJob findExpired();

  int claim(@Param("id") String id, @Param("owner") String owner);

  int insertAttempt(@Param("job") OutboxJob job, @Param("uuid") String uuid);

  int finishJob(
      @Param("id") String id,
      @Param("owner") String owner,
      @Param("attempt") int attempt,
      @Param("status") String status,
      @Param("delay") int delay);

  int finishAttempt(
      @Param("id") String id,
      @Param("attempt") int attempt,
      @Param("result") DeliveryResult result);

  int expireJob(@Param("id") String id, @Param("status") String status, @Param("delay") int delay);
}
