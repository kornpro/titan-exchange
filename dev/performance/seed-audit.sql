-- root UUID가 매우 긴 흐름을 가리키는 극단적인 조회용 합성 데이터입니다.
CREATE TABLE exchange.admin_audit_logs_202512 PARTITION OF exchange.admin_audit_logs FOR VALUES FROM ('2025-12-01') TO ('2026-01-01');
CREATE TABLE exchange.admin_audit_logs_202601 PARTITION OF exchange.admin_audit_logs FOR VALUES FROM ('2026-01-01') TO ('2026-02-01');
CREATE TABLE exchange.admin_audit_logs_202602 PARTITION OF exchange.admin_audit_logs FOR VALUES FROM ('2026-02-01') TO ('2026-03-01');
CREATE TABLE exchange.admin_audit_logs_202603 PARTITION OF exchange.admin_audit_logs FOR VALUES FROM ('2026-03-01') TO ('2026-04-01');
INSERT INTO exchange.admin_audit_logs(occurred_at,id,action,target_type,target_id,reason,
 outcome,before_values,after_values,error_code,root_uuid,uuid,client_ip)
SELECT timestamptz '2026-01-15 00:00:00+00'
   + ((n-1)/10)::double precision / (:rows/10) * interval '30 days',
 md5('audit-' || n)::uuid,'CANCEL_ORDER','ORDER',md5('target-' || n),
 'synthetic audit ' || md5(n::text),'REJECTED',
 jsonb_build_object('status','OPEN','reference',md5(n::text)),NULL,'TEST_ONLY',
 md5('root-' || CASE WHEN n%2=0 THEN 0 ELSE n END)::uuid,md5('execution-' || n)::uuid,'127.0.0.1'
FROM generate_series(1,:rows) n;
VACUUM (ANALYZE) exchange.admin_audit_logs;
ANALYZE exchange.admin_audit_logs;
