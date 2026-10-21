-- 조회 전용 합성 이력입니다. 실제 거래·원장 정합성을 재현하지 않습니다.
INSERT INTO exchange.principals(id,kind,issuer,subject)
VALUES(md5('perf-principal')::uuid,'ADMIN','test','performance');
INSERT INTO exchange.admins(id,principal_id,display_name)
VALUES(md5('perf-admin')::uuid,md5('perf-principal')::uuid,'performance');
CREATE TEMP TABLE fixture AS SELECT n,
 CASE WHEN :same_time THEN timestamptz '2026-01-15'
 ELSE timestamptz '2026-01-15'+((n-1)/10)::double precision/(:rows/10)*interval '30 days' END AS at
FROM generate_series(1,:rows) n;
INSERT INTO exchange.transfer_check_batches(id,admin_id,request_id,kind,from_time,to_time,status,created_at,completed_at,
 checked_count,mismatch_count,error_count,root_uuid,last_progress_at)
SELECT md5('batch-'||n)::uuid,md5('perf-admin')::uuid,md5('request-'||n)::uuid,'DEPOSIT',
 timestamptz '2026-01-15',timestamptz '2026-02-15','COMPLETED',
 CASE WHEN n%4=1 THEN timestamptz '2026-01-15'-interval '1 microsecond'
      WHEN n%4=3 THEN timestamptz '2026-02-15' ELSE at END,
 at+interval '1 second',100,1,0,md5('root-'||n)::uuid,at FROM fixture;
INSERT INTO exchange.transfer_check_results(batch_id,transfer_id,target_created_at,outcome,checked_at,report,error_code,uuid)
SELECT md5(CASE WHEN n%2=0 THEN 'batch-2' ELSE 'batch-4' END)::uuid,md5('transfer-'||n)::uuid,at,
 CASE WHEN n%10=0 THEN 'ERROR' WHEN n%10=2 THEN 'MISMATCH' ELSE 'MATCH' END,at+interval '1 second',
 CASE WHEN n%10=0 THEN NULL ELSE jsonb_build_object(
 'id',md5('transfer-'||n)::uuid,'kind','DEPOSIT','status','HELD','rootUuid',md5('root-'||n)::uuid,
 'checkedAt','2026-01-15T00:00:00Z','items',jsonb_build_array(jsonb_build_object(
 'name','합성 비교','expected','0','actual',CASE WHEN n%10=2 THEN '1' ELSE '0' END,'passed',n%10<>2))) END,
 CASE WHEN n%10=0 THEN 'TEST_ONLY' ELSE NULL END,md5('execution-'||n)::uuid FROM fixture;
INSERT INTO exchange.transfer_result_notes(admin_id,request_id,batch_id,transfer_id,kind,memo,created_at,root_uuid,uuid)
SELECT md5('perf-admin')::uuid,md5('note-request-'||n)::uuid,
 md5(CASE WHEN n%2=0 THEN 'batch-2' ELSE 'batch-4' END)::uuid,
 md5(CASE WHEN n%2=0 THEN 'transfer-2' ELSE 'transfer-1' END)::uuid,
 CASE WHEN n%4=0 THEN 'ACKNOWLEDGED' ELSE 'ACTION_NOTE' END,
 '합성 메모 '||n||E'\n'||repeat('확인 내용 ',32),at,md5('note-root-'||n)::uuid,md5('note-uuid-'||n)::uuid
FROM fixture ORDER BY n;
VACUUM (ANALYZE) exchange.transfer_check_batches;
VACUUM (ANALYZE) exchange.transfer_check_results;
VACUUM (ANALYZE) exchange.transfer_result_notes;
