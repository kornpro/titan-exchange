package com.titanexchange.admin;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;

/** 금융 테이블을 COUNT하지 않고 PostgreSQL 통계와 파티션 카탈로그만 읽습니다. */
@Mapper
public interface CapacityMapper {
  record TableSize(String tableName, long estimatedRows, long totalBytes, String analyzedAt) {}

  record Partition(
      String parent, String expectedName, String month, boolean attached, String actualBound) {}

  @Options(timeout = 3)
  @Select(
      """
      WITH candidates AS MATERIALIZED (
        SELECT relid,relname,n_live_tup,last_analyze,last_autoanalyze FROM pg_stat_user_tables
        WHERE schemaname='exchange' ORDER BY n_live_tup DESC,relname LIMIT 50
      ) SELECT relname AS table_name,n_live_tup AS estimated_rows,
        pg_total_relation_size(relid) AS total_bytes,
        COALESCE(GREATEST(last_analyze,last_autoanalyze)::text,'통계 없음') AS analyzed_at
      FROM candidates ORDER BY n_live_tup DESC,relname
      """)
  List<TableSize> tables();

  @Options(timeout = 3)
  @Select(
      """
      WITH expected AS (
        SELECT p.parent, to_char(m.month,'YYYY_MM') AS suffix,to_char(m.month,'YYYY-MM-DD') AS month
        FROM unnest(ARRAY['trades','account_trades','ledger_transactions','ledger_entries',
                         'transaction_events','admin_audit_logs']) p(parent)
        CROSS JOIN generate_series(date_trunc('month',CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
          date_trunc('month',CURRENT_TIMESTAMP AT TIME ZONE 'UTC')+interval '2 months',interval '1 month') m(month)
      ) SELECT e.parent,e.parent||'_'||e.suffix AS expected_name,e.month,
          i.inhrelid IS NOT NULL AS attached,COALESCE(pg_get_expr(c.relpartbound,c.oid),'없음') AS actual_bound
      FROM expected e
      LEFT JOIN pg_class c ON c.oid=to_regclass('exchange.'||e.parent||'_'||e.suffix)
      LEFT JOIN pg_inherits i ON i.inhrelid=c.oid AND i.inhparent=to_regclass('exchange.'||e.parent)
      ORDER BY e.parent,e.month
      """)
  List<Partition> partitions();
}
