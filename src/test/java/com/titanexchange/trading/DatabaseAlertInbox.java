package com.titanexchange.trading;

import java.util.*;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 시험 전용 수신처. 수신 기록과 모의 업무 변경을 같은 DB 트랜잭션에 저장합니다. */
final class DatabaseAlertInbox {
  enum Result {
    CREATED,
    DUPLICATE,
    CONFLICT
  }

  private final JdbcTemplate sql;
  private final TransactionTemplate transaction;
  private final String schema;

  DatabaseAlertInbox(DataSource dataSource, String schema) {
    if (!schema.matches("receiver_test_[a-f0-9]+")) {
      throw new IllegalArgumentException("test schema required");
    }
    this.schema = schema;
    sql = new JdbcTemplate(dataSource);
    transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
    transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    transaction.setTimeout(15);
  }

  static DatabaseAlertInbox fromEnvironment() {
    String schema = System.getenv("RECEIVER_DB_SCHEMA");
    if (schema == null) return null;
    String url = System.getenv("DB_URL");
    if (url == null || !java.net.URI.create(url.substring(5)).getPath().equals("/titan_test"))
      throw new IllegalStateException("dedicated receiver test database required");
    var source =
        new DriverManagerDataSource(
            url, System.getenv("RECEIVER_DB_USER"), System.getenv("RECEIVER_DB_PASSWORD"));
    return new DatabaseAlertInbox(source, schema);
  }

  Map<String, String> effects() {
    Map<String, String> result = new HashMap<>();
    sql.query(
        "SELECT request_id, body FROM " + schema + ".effects",
        row -> {
          String key = row.getString("request_id");
          if (result.put(key, row.getString("body")) != null)
            throw new IllegalStateException("duplicate business effect");
        });
    return result;
  }

  Map<String, String> effectVersions() {
    Map<String, String> result = new HashMap<>();
    sql.query(
        "SELECT request_id, to_jsonb(e)::text AS version FROM " + schema + ".effects e",
        row -> {
          result.put(row.getString("request_id"), row.getString("version"));
        });
    return result;
  }

  Result receive(UUID key, String body) {
    return receive(key, body, () -> {}, () -> {});
  }

  // 두 콜백은 중간 실패를 재현하기 위한 시험 지점입니다.
  Result receive(UUID key, String body, Runnable afterClaim, Runnable afterEffect) {
    return transaction.execute(
        status -> {
          int inserted =
              sql.update(
                  "INSERT INTO "
                      + schema
                      + ".inbox(request_id, body) VALUES (?, ?)"
                      + " ON CONFLICT (request_id) DO NOTHING",
                  key,
                  body);
          if (inserted == 0) {
            String original =
                sql.queryForObject(
                    "SELECT body FROM " + schema + ".inbox WHERE request_id=?", String.class, key);
            return body.equals(original) ? Result.DUPLICATE : Result.CONFLICT;
          }
          afterClaim.run();
          // 업무 쪽에는 요청 키의 유일 제약을 두지 않아 중복 실행을 숨기지 않습니다.
          sql.update(
              "INSERT INTO " + schema + ".effects(request_id, body) VALUES (?, ?)", key, body);
          afterEffect.run();
          return Result.CREATED;
        });
  }
}
