-- 계정마다 두 자산을 넣어 계정 UUID만으로 커서를 만들면 누락되는 경우를 재현합니다.
INSERT INTO exchange.balance_check_batches(id,status,started_at,completed_at,root_uuid)
SELECT md5('batch-' || n)::uuid,'COMPLETED',timestamptz '2026-01-15',
 timestamptz '2026-01-15' + interval '1 second',md5('root-' || n)::uuid
FROM generate_series(0,1) n;
INSERT INTO exchange.balance_check_issues(
 batch_id,account_id,asset_code,outcome,checked_at,entry_count,
 expected_available,actual_available,expected_reserved,actual_reserved,error_code,uuid)
SELECT md5('batch-' || (((n-1)/2)%2))::uuid,md5('account-' || ((n-1)/2))::uuid,
 CASE WHEN n%2=1 THEN 'BASE' ELSE 'QUOTE' END,
 CASE WHEN n%2=1 THEN 'MISMATCH' ELSE 'ERROR' END,timestamptz '2026-01-15',
 CASE WHEN n%2=1 THEN 1 END,CASE WHEN n%2=1 THEN 1000 END,
 CASE WHEN n%2=1 THEN 999 END,CASE WHEN n%2=1 THEN 100 END,
 CASE WHEN n%2=1 THEN 100 END,CASE WHEN n%2=0 THEN 'TEST_ONLY' END,
 md5('execution-' || n)::uuid
FROM generate_series(1,:rows) n;
UPDATE exchange.balance_check_batches b SET
 checked_count=c.total,mismatch_count=c.mismatches,error_count=c.errors,status='WITH_ERRORS'
FROM (SELECT batch_id,count(*) AS total,count(*) FILTER (WHERE outcome='MISMATCH') AS mismatches,
 count(*) FILTER (WHERE outcome='ERROR') AS errors FROM exchange.balance_check_issues GROUP BY batch_id) c
WHERE b.id=c.batch_id;
VACUUM (ANALYZE) exchange.balance_check_issues;
