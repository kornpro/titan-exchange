-- 조회 전용 합성 데이터. 실제 발송기·수신 서버는 실행하지 않습니다.
INSERT INTO exchange.principals(id,kind,issuer,subject)
VALUES (md5('system')::uuid,'SYSTEM','benchmark','system');
INSERT INTO exchange.commands(id,actor_id,request_id,command_type,payload_hash,
 command_sequence,status,result_code,result_http_status,root_uuid,execution_uuid,received_at,recorded_at)
VALUES (md5('command')::uuid,md5('system')::uuid,'seed','TEST_FUNDING',repeat('0',64),
 1,'SUCCEEDED','TEST_ONLY',200,md5('root')::uuid,md5('execution')::uuid,
 '2026-01-15 00:00:00+00','2026-01-15 00:00:00+00');
CREATE TABLE exchange.transaction_events_202601 PARTITION OF exchange.transaction_events
FOR VALUES FROM ('2026-01-01') TO ('2026-02-01');
INSERT INTO exchange.transaction_events(recorded_at,id,command_id,transaction_sequence,event_type,root_uuid,uuid)
SELECT '2026-01-15 00:00:00+00',md5('event-' || n)::uuid,md5('command')::uuid,n,
 'TEST_ONLY',md5('root-' || n)::uuid,md5('execution-' || n)::uuid
FROM generate_series(1,:rows) n;
INSERT INTO exchange.outbox(id,event_recorded_at,event_id,destination,delivery_key,root_uuid,parent_uuid,
 status,attempt_count,max_attempts,next_attempt_at,created_at,completed_at)
SELECT md5('outbox-' || n)::uuid,'2026-01-15 00:00:00+00',md5('event-' || n)::uuid,
 'benchmark',md5('delivery-' || n)::uuid,md5('root-' || n)::uuid,md5('execution-' || n)::uuid,
 CASE WHEN n%10=0 THEN 'FAILED' ELSE 'SUCCEEDED' END,5,5,at,at,at
FROM (
 SELECT n,CASE WHEN :same_time THEN timestamptz '2026-01-16 00:00:00+00'
   ELSE timestamptz '2026-01-15 00:00:00+00'
     + ((n-1)/100)::double precision / (:rows/100) * interval '30 days' END AS at
 FROM generate_series(1,:rows) n
) fixture;
VACUUM (ANALYZE) exchange.outbox;
