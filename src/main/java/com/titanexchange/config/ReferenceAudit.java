package com.titanexchange.config;

import com.titanexchange.common.JsonSupport;
import com.titanexchange.logging.MdcScope;
import com.titanexchange.logging.TraceContext;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 외래 키 없이 보존한 관계 목록을 PK 커서로 나누어 읽습니다. 값을 자동 수정하지 않습니다. */
@Component
@EnableScheduling
public class ReferenceAudit {
  private final JdbcTemplate sql;
  private final TransactionTemplate transaction;
  private final boolean enabled;
  private final int pageSize;

  public ReferenceAudit(JdbcTemplate sql, PlatformTransactionManager manager,
      @Value("${titan.reference-audit.enabled:true}") boolean enabled,
      @Value("${titan.reference-audit.page-size:1000}") int pageSize) {
    if (pageSize < 1 || pageSize > 5000)
      throw new IllegalArgumentException("참조 점검 페이지는 1~5000건이어야 합니다.");
    this.sql = sql;
    this.enabled = enabled;
    this.pageSize = pageSize;
    this.transaction = new TransactionTemplate(manager);
    transaction.setTimeout(5);
  }

  @Scheduled(fixedDelayString = "${titan.reference-audit.delay-ms:5000}", initialDelay = 60000)
  public void tick() {
    if (!enabled) return;
    try (var scope = MdcScope.open(TraceContext.root())) {
      runOnce();
    } catch (Exception failure) {
      LoggerFactory.getLogger(getClass()).error("REFERENCE_AUDIT_UNAVAILABLE type={}",
          failure.getClass().getSimpleName());
    }
  }

  /** 여러 앱이 있어도 상태 행 잠금으로 한 관계의 같은 페이지를 중복 처리하지 않습니다. */
  public void runOnce() {
    transaction.executeWithoutResult(status -> {
      sql.execute("SET LOCAL statement_timeout='3s'");
      sql.execute("SET LOCAL lock_timeout='1s'");
      var due = sql.queryForList("""
          SELECT rule_name,cursor_key::text FROM exchange.reference_audit_state
          ORDER BY last_checked_at NULLS FIRST,rule_name LIMIT 1 FOR UPDATE SKIP LOCKED
          """);
      if (due.isEmpty()) return;
      String rule = (String) due.getFirst().get("rule_name");
      String cursor = (String) due.getFirst().get("cursor_key");
      // 실패한 SQL 뒤에도 같은 트랜잭션에서 오류 상태를 남기기 위한 savepoint입니다.
      Object savepoint = status.createSavepoint();
      try {
        String body = sql.queryForObject(
            "SELECT exchange.check_reference_page(?,?::jsonb,?)::text",
            String.class, rule, cursor, pageSize);
        var page = JsonSupport.mapper().readTree(body);
        long rows = page.get("rows").asLong();
        long missing = page.get("missing").asLong();
        boolean finished = rows < pageSize;
        sql.update("""
            UPDATE exchange.reference_audit_state SET
              cursor_key=?::jsonb,checked_rows=checked_rows+?,
              cycle_errors=CASE WHEN ? THEN 0 ELSE cycle_errors+? END,
              status=CASE WHEN cycle_errors+? > 0 THEN 'BROKEN'
                          WHEN ? THEN 'OK'
                          WHEN status='BROKEN' THEN 'BROKEN' ELSE 'SCANNING' END,
              sample_key=CASE WHEN ?>0 THEN ?::jsonb
                              WHEN ? AND cycle_errors=0 THEN NULL ELSE sample_key END,
              last_checked_at=clock_timestamp(),
              last_completed_at=CASE WHEN ? THEN clock_timestamp() ELSE last_completed_at END,
              error_type=NULL WHERE rule_name=?
            """, finished ? null : page.get("cursor").toString(), rows,
            finished, missing, missing, finished, missing, page.get("sample").toString(),
            finished, finished, rule);
        status.releaseSavepoint(savepoint);
        if (missing > 0) LoggerFactory.getLogger(getClass()).error(
            "REFERENCE_AUDIT_BROKEN rule={} missing={}", rule, missing);
        else if (finished) LoggerFactory.getLogger(getClass()).info(
            "REFERENCE_AUDIT_CYCLE_FINISHED rule={}", rule);
      } catch (Exception failure) {
        status.rollbackToSavepoint(savepoint);
        status.releaseSavepoint(savepoint);
        sql.update("""
            UPDATE exchange.reference_audit_state
            SET status='ERROR',error_type=?,last_checked_at=clock_timestamp() WHERE rule_name=?
            """, failure.getClass().getSimpleName(), rule);
        LoggerFactory.getLogger(getClass()).error("REFERENCE_AUDIT_FAILED rule={} type={}",
            rule, failure.getClass().getSimpleName());
      }
    });
  }
}
