-- 개발 DB 관리자 연결. SQL 본문/매개변수는 결과에 노출하지 않습니다.
CREATE EXTENSION IF NOT EXISTS pg_stat_statements;
SELECT queryid,calls,round(mean_exec_time::numeric,2) AS mean_ms,
       shared_blks_hit,shared_blks_read,temp_blks_written
FROM pg_stat_statements ORDER BY total_exec_time DESC LIMIT 20;
