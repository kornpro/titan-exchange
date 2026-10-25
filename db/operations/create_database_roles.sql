-- 새 전용 DB에서 관리자 연결로 한 번 실행합니다. 기존 역할이 있으면 중단합니다.
-- 비밀번호는 별도 비밀 관리 절차로 설정합니다. 앱에 migrator 자격 정보를 공급하지 않습니다.
\set ON_ERROR_STOP on
SELECT current_database() AS target_database \gset
BEGIN;
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_namespace WHERE nspname IN ('exchange','simulated_wallet'))
     OR EXISTS (SELECT 1 FROM pg_tables WHERE schemaname='public') THEN
    RAISE EXCEPTION 'Use a new dedicated database before migrations';
  END IF;
END $$;
CREATE ROLE titan_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;
CREATE ROLE titan_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;
REVOKE ALL ON DATABASE :"target_database" FROM PUBLIC;
GRANT CONNECT, CREATE ON DATABASE :"target_database" TO titan_migrator;
GRANT CONNECT ON DATABASE :"target_database" TO titan_app;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO titan_migrator;
COMMIT;
