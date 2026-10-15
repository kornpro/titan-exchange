-- 조회 전용 합성 회차입니다. 실제 잔고 점검을 실행하지 않습니다.
CREATE TEMP TABLE fixture AS
SELECT n,CASE
 WHEN n%4=1 THEN timestamptz '2026-01-15' - interval '1 microsecond'
 WHEN n%4=3 THEN timestamptz '2026-02-15'
 WHEN :same_time THEN timestamptz '2026-01-15'
 ELSE timestamptz '2026-01-15' + ((n-1)/10)::double precision / (:rows/10) * interval '30 days'
 END AS at
FROM generate_series(1,:rows) n;
INSERT INTO exchange.balance_check_batches(
 id,status,started_at,completed_at,checked_count,mismatch_count,error_count,root_uuid,last_progress_at)
SELECT md5('batch-' || n)::uuid,'COMPLETED',at,at+interval '1 second',100,1,0,
 md5('root-' || n)::uuid,at+interval '1 second' FROM fixture;
VACUUM (ANALYZE) exchange.balance_check_batches;
