-- psql -v app_role=titan_app. 관리 연결에서 실행합니다.
-- 물리 삭제/식별자 변경은 앱의 상태 변경과 구분하여 운영 관리 절차로 제한합니다.
SELECT format('REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON exchange.reference_rules FROM %I', :'app_role') \gexec
SELECT format('GRANT EXECUTE ON FUNCTION exchange.check_reference_page(text,jsonb,integer) TO %I', :'app_role') \gexec
SELECT format('REVOKE DELETE, TRUNCATE, UPDATE ON exchange.%I FROM %I',parent_table, :'app_role')
FROM (SELECT DISTINCT parent_table FROM exchange.reference_rules) parents \gexec
WITH protected AS (
  SELECT DISTINCT parent_table,unnest(parent_columns) AS column_name FROM exchange.reference_rules
), editable AS (
  SELECT t.relname,string_agg(format('%I',a.attname),',' ORDER BY a.attnum) AS columns
  FROM pg_class t JOIN pg_namespace n ON n.oid=t.relnamespace
  JOIN pg_attribute a ON a.attrelid=t.oid AND a.attnum>0 AND NOT a.attisdropped
  WHERE n.nspname='exchange' AND t.relname IN (SELECT parent_table FROM protected)
    AND NOT EXISTS (SELECT 1 FROM protected p WHERE p.parent_table=t.relname AND p.column_name=a.attname)
  GROUP BY t.relname
)
SELECT format('GRANT UPDATE (%s) ON exchange.%I TO %I',columns,relname, :'app_role') FROM editable \gexec
-- 부모의 변경을 제한해도 자식에 직접 권한이 남으면 우회가 가능하므로 같이 제한합니다.
SELECT format('REVOKE INSERT,UPDATE,DELETE,TRUNCATE ON %s FROM %I',c.oid::regclass, :'app_role')
FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
WHERE n.nspname='exchange' AND c.relispartition AND c.relkind IN ('r','p') \gexec

-- 이력 분할 완료 표시는 운영 준비 도구만 변경합니다.
SELECT format('REVOKE INSERT,UPDATE,DELETE,TRUNCATE ON exchange.history_topology FROM %I', :'app_role')
WHERE to_regclass('exchange.history_topology') IS NOT NULL \gexec
