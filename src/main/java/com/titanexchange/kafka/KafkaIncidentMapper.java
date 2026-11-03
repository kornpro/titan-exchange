package com.titanexchange.kafka;

import java.time.Instant;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface KafkaIncidentMapper {
  record Checkpoint(int id, UUID incidentId, Instant lastObservedAt) {}

  @Select(
      "SELECT id,incident_id,last_observed_at FROM exchange.kafka_health_checkpoint WHERE id=1 FOR"
          + " UPDATE")
  Checkpoint lock();

  @Insert(
      "INSERT INTO"
          + " exchange.kafka_health_incidents(id,first_state,last_state,started_at,last_observed_at)"
          + " VALUES(#{id},#{state},#{state},#{at},#{at})")
  void open(@Param("id") UUID id, @Param("state") String state, @Param("at") Instant at);

  @Update(
      "UPDATE exchange.kafka_health_incidents SET"
          + " last_state=#{state},last_observed_at=#{at},recovered_at=CASE WHEN #{recovered} THEN"
          + " #{at} ELSE recovered_at END WHERE id=#{id}")
  void update(
      @Param("id") UUID id,
      @Param("state") String state,
      @Param("at") Instant at,
      @Param("recovered") boolean recovered);

  @Update(
      "UPDATE exchange.kafka_health_checkpoint SET incident_id=#{id},last_observed_at=#{at} WHERE"
          + " id=1")
  void advance(@Param("id") UUID id, @Param("at") Instant at);

  @Insert(
      "INSERT INTO exchange.operational_alerts(kind,source_id) VALUES(#{kind},#{id}) ON"
          + " CONFLICT(kind,source_id) DO NOTHING")
  void enqueue(@Param("kind") String kind, @Param("id") UUID id);
}
