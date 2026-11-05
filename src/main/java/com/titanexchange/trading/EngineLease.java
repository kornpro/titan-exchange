package com.titanexchange.trading;

import java.sql.*;
import java.util.UUID;
import javax.sql.DataSource;

/** 세션 advisory lock은 전용 연결을 유지해야 하므로 이 작은 클래스에서만 JDBC를 직접 씁니다. */
final class EngineLease implements AutoCloseable {
  private final Connection connection;
  private final EngineToken token;
  private boolean closed;

  private EngineLease(Connection connection, EngineToken token) {
    this.connection = connection;
    this.token = token;
  }

  static EngineLease acquire(DataSource dataSource) {
    EngineLease lease = tryAcquire(dataSource);
    if (lease == null) throw new IllegalStateException("ENGINE_ALREADY_OWNED");
    return lease;
  }

  static EngineLease tryAcquire(DataSource dataSource) {
    Connection connection = null;
    try {
      connection = dataSource.getConnection();
      connection.setAutoCommit(true);
      try (PreparedStatement lock =
          connection.prepareStatement("SELECT pg_try_advisory_lock(71002,1)")) {
        lock.setQueryTimeout(3);
        try (ResultSet result = lock.executeQuery()) {
          if (!result.next()) throw new SQLException("소유권 조회 결과가 없습니다.");
          if (!result.getBoolean(1)) {
            connection.close();
            return null;
          }
        }
      }
      UUID owner = UUID.randomUUID();
      try (PreparedStatement claim =
          connection.prepareStatement(
              "UPDATE exchange.engine_state SET owner_uuid=?, epoch=epoch+1,"
                  + " updated_at=CURRENT_TIMESTAMP WHERE id=1 RETURNING epoch")) {
        claim.setQueryTimeout(5);
        claim.setObject(1, owner);
        try (ResultSet result = claim.executeQuery()) {
          if (!result.next()) throw new IllegalStateException("엔진 상태 행이 없습니다.");
          return new EngineLease(connection, new EngineToken(owner, result.getLong(1)));
        }
      }
    } catch (SQLException | RuntimeException error) {
      abort(connection);
      throw new IllegalStateException("엔진 소유권을 확보하지 못했습니다.", error);
    }
  }

  EngineToken token() {
    return token;
  }

  void verifyConnection() {
    try {
      if (closed || !connection.isValid(2)) throw new IllegalStateException("ENGINE_LEASE_LOST");
    } catch (SQLException error) {
      throw new IllegalStateException("ENGINE_LEASE_LOST", error);
    }
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    try {
      try (PreparedStatement release =
          connection.prepareStatement(
              "UPDATE exchange.engine_state SET owner_uuid=NULL, updated_at=CURRENT_TIMESTAMP WHERE"
                  + " id=1 AND owner_uuid=? AND epoch=?")) {
        release.setQueryTimeout(3);
        release.setObject(1, token.owner());
        release.setLong(2, token.epoch());
        release.executeUpdate();
      }
      try (PreparedStatement unlock =
          connection.prepareStatement("SELECT pg_advisory_unlock(71002,1)")) {
        unlock.setQueryTimeout(3);
        unlock.execute();
      }
      connection.close();
    } catch (SQLException error) {
      // 락을 보유한 세션을 풀에 반환하지 않도록 물리 연결을 종료합니다.
      abort(connection);
    }
  }

  private static void abort(Connection connection) {
    if (connection == null) return;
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
