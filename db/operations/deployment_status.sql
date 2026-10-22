-- 배포 전·종료 후·새 버전 시작 후 각각 실행하여 결과를 별도로 보관합니다.
-- psql -X -v ON_ERROR_STOP=1 -f db/operations/deployment_status.sql
-- 접속 정보는 PG 서비스 파일 등으로 제공합니다. 비밀번호를 명령에 넣지 않습니다.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '5s';
SET LOCAL lock_timeout = '1s';

SELECT clock_timestamp() AS observed_at,
       current_database() AS database_name,
       current_setting('transaction_read_only') AS read_only,
       pg_is_in_recovery() AS is_replica;

-- 현재 적용 상태입니다. 이전 앱과 스키마의 호환성을 자동 판정하지 않습니다.
SELECT installed_rank, version, description, success
FROM public.flyway_schema_history
ORDER BY installed_rank DESC
LIMIT 10;

SELECT epoch, owner_uuid, last_command_sequence, updated_at
FROM exchange.engine_state
WHERE id = 1;

-- EngineLease의 두 정수 advisory lock(71002, 1)을 관측만 합니다.
-- owner_uuid는 표시 값입니다. 실제 세션 락과 함께 판단해야 합니다.
SELECT pid, granted, mode
FROM pg_catalog.pg_locks
WHERE locktype = 'advisory'
  AND database = (SELECT oid FROM pg_catalog.pg_database WHERE datname = current_database())
  AND classid = 71002::oid
  AND objid = 1::oid
  AND objsubid = 2
ORDER BY pid;
COMMIT;
