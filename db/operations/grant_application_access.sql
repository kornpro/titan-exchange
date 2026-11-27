-- titan_migrator로 migration을 실행한 뒤 같은 역할로 실행합니다.
-- exchange 내 DML 권한의 첫 단계입니다. 테이블별·행별 권한 분리는 별도입니다.
\set ON_ERROR_STOP on
BEGIN;
DO $$ BEGIN
  IF current_user <> 'titan_migrator' THEN
    RAISE EXCEPTION 'Run as titan_migrator';
  END IF;
END $$;
GRANT USAGE ON SCHEMA exchange TO titan_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA exchange TO titan_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA exchange TO titan_app;
-- 이후 같은 소유자가 만드는 테이블·파티션에도 적용됩니다. 다른 소유자는 별도 검토합니다.
ALTER DEFAULT PRIVILEGES IN SCHEMA exchange
  REVOKE INSERT, UPDATE, DELETE ON TABLES FROM titan_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA exchange
  GRANT SELECT ON TABLES TO titan_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA exchange
  GRANT USAGE, SELECT ON SEQUENCES TO titan_app;
\set app_role titan_app
\ir restrict_reference_writes.sql
COMMIT;
