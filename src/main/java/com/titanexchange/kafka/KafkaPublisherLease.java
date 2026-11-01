package com.titanexchange.kafka;

import java.sql.*;
import java.util.UUID;
import javax.sql.DataSource;

/** 한 DB의 발행자를 한 명으로 제한합니다. 외부 발송 중 DB 트랜잭션은 열지 않습니다. */
public final class KafkaPublisherLease implements AutoCloseable {
  private final Connection connection;

  private KafkaPublisherLease(Connection connection) {
    this.connection = connection;
  }

  public static KafkaPublisherLease acquire(DataSource source) throws SQLException {
    Connection connection = source.getConnection();
    try {
      connection.setAutoCommit(true);
      try (var statement = connection.prepareStatement("SELECT pg_try_advisory_lock(71003,1)")) {
        statement.setQueryTimeout(3);
        try (var result = statement.executeQuery()) {
          if (!result.next() || !result.getBoolean(1))
            throw new SQLException("KAFKA_PUBLISHER_ALREADY_OWNED");
        }
      }
      return new KafkaPublisherLease(connection);
    } catch (SQLException | RuntimeException error) {
      abort(connection);
      throw error;
    }
  }

  public void attempted(UUID id, UUID trace) throws SQLException {
    try (var statement =
        connection.prepareStatement(
            """
            UPDATE exchange.kafka_order_deliveries SET attempt_count=attempt_count+1,
              last_attempt_uuid=?,last_attempt_at=CURRENT_TIMESTAMP
            WHERE outbox_id=? AND delivered_at IS NULL
            """)) {
      statement.setQueryTimeout(3);
      statement.setObject(1, trace);
      statement.setObject(2, id);
      if (statement.executeUpdate() != 1) throw new SQLException("KAFKA_HEAD_CHANGED");
    }
  }

  public void delivered(UUID id) throws SQLException {
    try (var statement =
        connection.prepareStatement(
            "UPDATE exchange.kafka_order_deliveries SET delivered_at=CURRENT_TIMESTAMP WHERE"
                + " outbox_id=? AND delivered_at IS NULL")) {
      statement.setQueryTimeout(3);
      statement.setObject(1, id);
      if (statement.executeUpdate() != 1) throw new SQLException("KAFKA_HEAD_CHANGED");
    }
  }

  @Override
  public void close() {
    try {
      try (var statement = connection.prepareStatement("SELECT pg_advisory_unlock(71003,1)")) {
        statement.setQueryTimeout(3);
        statement.execute();
      }
      connection.close();
    } catch (SQLException error) {
      // 세션 잠금 해제가 불확실한 연결을 풀에 그대로 돌려주지 않습니다.
      abort(connection);
    }
  }

  private static void abort(Connection connection) {
    try {
      connection.abort(Runnable::run);
    } catch (SQLException ignored) {
    }
    try {
      connection.close();
    } catch (SQLException ignored) {
    }
  }
}
