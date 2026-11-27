-- psql -v ON_ERROR_STOP=1 -v start_month=2026-01-01 -v month_count=60 -f db/operations/create_partitions.sql
-- Flyway 배포와 별도로 운영 스케줄러가 실행한다. owner 권한의 관리 연결에서만 실행한다.
-- 부모 테이블의 인덱스/제약은 새 파티션에 상속된다. 삭제/보관은 이 스크립트에서 하지 않는다.
BEGIN;
SET LOCAL TIME ZONE 'UTC';
-- 사용 중인 테이블을 오래 기다리며 잠그지 않습니다. 실패하면 전체 작업을 롤백합니다.
SET LOCAL lock_timeout = '5s';
SELECT set_config('titan.partition_start', :'start_month', true);
SELECT set_config('titan.partition_count', :'month_count', true);
DO $$
DECLARE
    start_date DATE := current_setting('titan.partition_start')::DATE;
    number_of_months INTEGER := current_setting('titan.partition_count')::INTEGER;
    month_start DATE;
    month_end DATE;
    table_name TEXT;
    partition_name TEXT;
    month_offset INTEGER;
BEGIN
    IF start_date <> date_trunc('month', start_date)::DATE THEN
        RAISE EXCEPTION 'start_month must be the first day of a month';
    END IF;
    IF number_of_months NOT BETWEEN 1 AND 60 THEN
        RAISE EXCEPTION 'month_count must be between 1 and 60';
    END IF;
    -- 관리 작업의 동시 실행을 방지한다. 애플리케이션 엔진 락과 별개다.
    PERFORM pg_advisory_xact_lock(71001, 1);
    FOR month_offset IN 0..number_of_months - 1 LOOP
        month_start := (start_date + make_interval(months => month_offset))::DATE;
        month_end := (month_start + INTERVAL '1 month')::DATE;
        FOREACH table_name IN ARRAY ARRAY[
            'trades', 'account_trades', 'ledger_transactions', 'ledger_entries',
            'transaction_events', 'admin_audit_logs'
        ] LOOP
            partition_name := table_name || '_' || to_char(month_start, 'YYYY_MM');
            EXECUTE format(
                'CREATE TABLE IF NOT EXISTS exchange.%I PARTITION OF exchange.%I FOR VALUES FROM (%L) TO (%L)',
                partition_name, table_name, month_start::TIMESTAMPTZ, month_end::TIMESTAMPTZ
            );
        END LOOP;
    END LOOP;
END $$;
COMMIT;
-- 현재 월과 미래 월의 파티션 범위를 감시하고 누락 시 거래 시작 전에 알린다.
