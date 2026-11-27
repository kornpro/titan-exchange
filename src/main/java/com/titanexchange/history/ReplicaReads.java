package com.titanexchange.history;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.sql.SQLException;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Only explicitly selected history reads use the replica. Financial transactions stay on primary.
 */
@Component
public class ReplicaReads {
  private final JdbcTemplate primary;
  private final HikariDataSource pool;
  private final SqlSessionFactory sessions;

  public ReplicaReads(
      JdbcTemplate primary,
      @Value("${titan.history.replica-url:}") String url,
      @Value("${titan.history.username:}") String username,
      @Value("${titan.history.password:}") String password)
      throws Exception {
    this.primary = primary;
    if (url.isBlank()) {
      pool = null;
      sessions = null;
      return;
    }
    pool = openPool("history-replica", url, username, password, true);
    var factory = new SqlSessionFactoryBean();
    factory.setDataSource(pool);
    factory.setMapperLocations(
        new PathMatchingResourcePatternResolver().getResources("classpath:mappers/*.xml"));
    var configuration = new org.apache.ibatis.session.Configuration();
    configuration.setDefaultStatementTimeout(3);
    factory.setConfiguration(configuration);
    sessions = factory.getObject();
  }

  static HikariDataSource openPool(
      String name, String url, String user, String password, boolean readOnly) {
    if (!url.startsWith("jdbc:postgresql:") || user.isBlank() || password.isBlank())
      throw new IllegalArgumentException("History DB URL, username and password are required");
    var config = new HikariConfig();
    config.setPoolName(name);
    config.setJdbcUrl(url);
    config.setUsername(user);
    config.setPassword(password);
    config.setMaximumPoolSize(3);
    config.setMinimumIdle(0);
    config.setConnectionTimeout(1000);
    config.setInitializationFailTimeout(-1);
    config.setReadOnly(readOnly);
    config.addDataSourceProperty("connectTimeout", "2");
    config.addDataSourceProperty("socketTimeout", "5");
    config.addDataSourceProperty("cancelSignalTimeout", "2");
    return new HikariDataSource(config);
  }

  public <M, T> T read(Class<M> mapperType, Function<M, T> query, Supplier<T> fallback) {
    if (sessions == null || TransactionSynchronizationManager.isActualTransactionActive())
      return fallback.get();
    // LSN is a position in the committed WAL stream, not a wall-clock estimate of lag.
    String required = primary.queryForObject("SELECT pg_current_wal_lsn()::text", String.class);
    try (var session = sessions.openSession(true)) {
      try (var statement =
          session
              .getConnection()
              .prepareStatement(
                  """
                  SELECT pg_is_in_recovery() AND pg_last_wal_replay_lsn() >= ?::pg_lsn
                  """)) {
        statement.setQueryTimeout(2);
        statement.setString(1, required);
        try (var result = statement.executeQuery()) {
          if (!result.next() || !result.getBoolean(1)) return fallback.get();
        }
      }
      T result = query.apply(session.getMapper(mapperType));
      LoggerFactory.getLogger(getClass()).info("HISTORY_READ source=replica");
      return result;
    } catch (SQLException
        | org.apache.ibatis.exceptions.PersistenceException
        | org.springframework.dao.DataAccessException failure) {
      LoggerFactory.getLogger(getClass())
          .warn("HISTORY_REPLICA_FALLBACK type={}", failure.getClass().getSimpleName());
      return fallback.get();
    }
  }

  @PreDestroy
  public void close() {
    if (pool != null) pool.close();
  }
}
