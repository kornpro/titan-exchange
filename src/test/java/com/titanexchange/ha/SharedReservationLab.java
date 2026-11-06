package com.titanexchange.ha;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

/** 시장 분할 교육용 구현. 실제 거래 엔진에는 연결하지 않습니다. 금액은 최소 단위 정수입니다. */
public final class SharedReservationLab {
  private final DataSource dataSource;

  public SharedReservationLab(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  public record Reservation(String request, String market, long amount, long remaining) {}

  public Reservation reserve(String request, String market, long epoch, long amount)
      throws SQLException {
    if (amount <= 0) throw new IllegalArgumentException("예약 금액은 양수여야 합니다.");
    return transaction(
        connection -> {
          lockMarket(connection, market, epoch);
          lockAccount(connection);
          var previous = find(connection, request);
          if (previous != null) {
            if (!previous.market().equals(market) || previous.amount() != amount)
              throw new IllegalStateException("REQUEST_CONTENT_CHANGED");
            return previous;
          }
          try (var statement =
              connection.prepareStatement(
                  "UPDATE ha_lab.account SET available=available-?, reserved=reserved+? WHERE id=1"
                      + " AND available>=?")) {
            statement.setLong(1, amount);
            statement.setLong(2, amount);
            statement.setLong(3, amount);
            if (statement.executeUpdate() != 1)
              throw new IllegalStateException("INSUFFICIENT_FUNDS");
          }
          try (var statement =
              connection.prepareStatement(
                  "INSERT INTO ha_lab.reservation(request,market,amount,remaining) VALUES"
                      + " (?,?,?,?)")) {
            statement.setString(1, request);
            statement.setString(2, market);
            statement.setLong(3, amount);
            statement.setLong(4, amount);
            statement.executeUpdate();
          }
          return new Reservation(request, market, amount, amount);
        });
  }

  /** 한 체결 번호는 한 번만 사용합니다. 취소된 예약으로 뒤늦게 체결하면 거절합니다. */
  public void spend(String request, String market, long epoch, String fill, long amount)
      throws SQLException {
    if (amount <= 0) throw new IllegalArgumentException("체결 금액은 양수여야 합니다.");
    transaction(
        connection -> {
          lockMarket(connection, market, epoch);
          lockAccount(connection);
          Reservation reservation = require(connection, request, market);
          try (var statement =
              connection.prepareStatement("SELECT request,amount FROM ha_lab.fill WHERE id=?")) {
            statement.setString(1, fill);
            try (var result = statement.executeQuery()) {
              if (result.next()) {
                if (!result.getString(1).equals(request) || result.getLong(2) != amount)
                  throw new IllegalStateException("FILL_CONTENT_CHANGED");
                return null;
              }
            }
          }
          if (reservation.remaining() < amount)
            throw new IllegalStateException("RESERVATION_EXCEEDED");
          try (var statement =
              connection.prepareStatement(
                  "UPDATE ha_lab.reservation SET remaining=remaining-? WHERE request=?")) {
            statement.setLong(1, amount);
            statement.setString(2, request);
            statement.executeUpdate();
          }
          try (var statement =
              connection.prepareStatement(
                  "UPDATE ha_lab.account SET reserved=reserved-?, spent=spent+? WHERE id=1")) {
            statement.setLong(1, amount);
            statement.setLong(2, amount);
            statement.executeUpdate();
          }
          try (var statement =
              connection.prepareStatement("INSERT INTO ha_lab.fill VALUES (?,?,?)")) {
            statement.setString(1, fill);
            statement.setString(2, request);
            statement.setLong(3, amount);
            statement.executeUpdate();
          }
          return null;
        });
  }

  public void cancel(String request, String market, long epoch) throws SQLException {
    transaction(
        connection -> {
          lockMarket(connection, market, epoch);
          lockAccount(connection);
          Reservation reservation = require(connection, request, market);
          try (var statement =
              connection.prepareStatement(
                  "UPDATE ha_lab.account SET available=available+?, reserved=reserved-? WHERE"
                      + " id=1")) {
            statement.setLong(1, reservation.remaining());
            statement.setLong(2, reservation.remaining());
            statement.executeUpdate();
          }
          try (var statement =
              connection.prepareStatement(
                  "UPDATE ha_lab.reservation SET remaining=0 WHERE request=?")) {
            statement.setString(1, request);
            statement.executeUpdate();
          }
          return null;
        });
  }

  /** 인계는 진행 중인 같은 시장 트랜잭션이 끝난 뒤 새 담당 번호를 발급합니다. */
  public long transfer(String market) throws SQLException {
    return transaction(
        connection -> {
          try (var statement =
              connection.prepareStatement(
                  "UPDATE ha_lab.market SET epoch=epoch+1 WHERE name=? RETURNING epoch")) {
            statement.setString(1, market);
            try (var result = statement.executeQuery()) {
              if (!result.next()) throw new IllegalStateException("UNKNOWN_MARKET");
              return result.getLong(1);
            }
          }
        });
  }

  private void lockMarket(Connection connection, String market, long epoch) throws SQLException {
    try (var statement =
        connection.prepareStatement("SELECT epoch FROM ha_lab.market WHERE name=? FOR UPDATE")) {
      statement.setString(1, market);
      try (var result = statement.executeQuery()) {
        if (!result.next() || result.getLong(1) != epoch)
          throw new IllegalStateException("STALE_MARKET_OWNER");
      }
    }
  }

  private void lockAccount(Connection connection) throws SQLException {
    try (var statement =
        connection.prepareStatement("SELECT id FROM ha_lab.account WHERE id=1 FOR UPDATE")) {
      try (var result = statement.executeQuery()) {
        if (!result.next()) throw new IllegalStateException("ACCOUNT_MISSING");
      }
    }
  }

  private Reservation require(Connection connection, String request, String market)
      throws SQLException {
    Reservation reservation = find(connection, request);
    if (reservation == null || !reservation.market().equals(market))
      throw new IllegalStateException("RESERVATION_MARKET_MISMATCH");
    return reservation;
  }

  private Reservation find(Connection connection, String request) throws SQLException {
    try (var statement =
        connection.prepareStatement(
            "SELECT market,amount,remaining FROM ha_lab.reservation WHERE request=?")) {
      statement.setString(1, request);
      try (var result = statement.executeQuery()) {
        if (!result.next()) return null;
        return new Reservation(request, result.getString(1), result.getLong(2), result.getLong(3));
      }
    }
  }

  @FunctionalInterface
  private interface Work<T> {
    T run(Connection connection) throws SQLException;
  }

  private <T> T transaction(Work<T> work) throws SQLException {
    try (Connection connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (var statement = connection.createStatement()) {
        statement.execute("SET LOCAL lock_timeout='3s'");
        statement.execute("SET LOCAL statement_timeout='5s'");
      }
      try {
        T result = work.run(connection);
        connection.commit();
        return result;
      } catch (SQLException | RuntimeException error) {
        connection.rollback();
        throw error;
      }
    }
  }
}
