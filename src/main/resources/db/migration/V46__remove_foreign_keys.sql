-- 물리 외래 키를 제거하되 관계 정의는 페이지 단위 정합성 점검용으로 보존한다.
-- 기존 migration은 변경하지 않는다. PK/UNIQUE/CHECK와 업무 데이터는 유지한다.
SET LOCAL lock_timeout='5s';

CREATE TABLE exchange.reference_rules (
    name text PRIMARY KEY,
    child_table text NOT NULL,
    parent_table text NOT NULL,
    child_columns text[] NOT NULL,
    parent_columns text[] NOT NULL,
    primary_columns text[] NOT NULL,
    page_sql text NOT NULL
);
CREATE TABLE exchange.reference_audit_state (
    rule_name text PRIMARY KEY,
    cursor_key jsonb,
    checked_rows bigint NOT NULL DEFAULT 0,
    cycle_errors bigint NOT NULL DEFAULT 0,
    status text NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','SCANNING','OK','BROKEN','ERROR')),
    last_checked_at timestamptz,
    last_completed_at timestamptz,
    sample_key jsonb,
    error_type text
);

DO $$
DECLARE
    rule record;
    child_cols text[];
    parent_cols text[];
    pk_cols text[];
    selection text;
    ordering text;
    cursor_ordering text;
    last_ordering text;
    key_json text;
    present text;
    relation_match text;
    page_query text;
BEGIN
    FOR rule IN
        SELECT c.*, t.relname AS child_name, p.relname AS parent_name
        FROM pg_constraint c JOIN pg_class t ON t.oid=c.conrelid
        JOIN pg_class p ON p.oid=c.confrelid
        JOIN pg_namespace n ON n.oid=t.relnamespace
        WHERE c.contype='f' AND c.conparentid=0 AND NOT t.relispartition
          AND n.nspname='exchange'
        ORDER BY t.relname,c.conname
    LOOP
        SELECT array_agg(a.attname ORDER BY k.position) INTO child_cols
        FROM unnest(rule.conkey) WITH ORDINALITY k(number,position)
        JOIN pg_attribute a ON a.attrelid=rule.conrelid AND a.attnum=k.number;
        SELECT array_agg(a.attname ORDER BY k.position) INTO parent_cols
        FROM unnest(rule.confkey) WITH ORDINALITY k(number,position)
        JOIN pg_attribute a ON a.attrelid=rule.confrelid AND a.attnum=k.number;
        SELECT array_agg(a.attname ORDER BY k.position) INTO pk_cols
        FROM pg_constraint pk CROSS JOIN LATERAL unnest(pk.conkey) WITH ORDINALITY k(number,position)
        JOIN pg_attribute a ON a.attrelid=pk.conrelid AND a.attnum=k.number
        WHERE pk.conrelid=rule.conrelid AND pk.contype='p';
        IF pk_cols IS NULL OR rule.confmatchtype <> 's' THEN
            RAISE EXCEPTION 'Unsupported reference audit shape: %',rule.conname;
        END IF;
        SELECT string_agg(format('c.%I',col),','),
               string_agg(format('k.%I',col),','),
               string_agg(format('c.%I DESC',col),','),
               string_agg(format('%L,c.%I',col,col),',')
        INTO ordering,cursor_ordering,last_ordering,key_json FROM unnest(pk_cols) col;
        SELECT string_agg(format('c.%I IS NOT NULL',child_cols[i]),' AND '),
               string_agg(format('p.%I=c.%I',parent_cols[i],child_cols[i]),' AND ')
        INTO present,relation_match FROM generate_subscripts(child_cols,1) i;
        SELECT string_agg(format('c.%I',col),',') INTO selection
        FROM (SELECT DISTINCT unnest(pk_cols || child_cols) AS col) needed;
        -- 실제 PK 타입으로 커서를 복원한다. 전체 COUNT/OFFSET 없이 한 페이지를 읽는다.
        page_query := format($query$
            WITH page AS MATERIALIZED (
                SELECT %s FROM exchange.%I c
                CROSS JOIN jsonb_populate_record(NULL::exchange.%I,$1) k
                WHERE $1 IS NULL OR ROW(%s) > ROW(%s)
                ORDER BY %s LIMIT $2
            ), broken AS MATERIALIZED (
                SELECT jsonb_build_object(%s) AS key FROM page c
                WHERE %s AND NOT EXISTS (SELECT 1 FROM exchange.%I p WHERE %s)
            )
            SELECT jsonb_build_object(
                'rows',(SELECT count(*) FROM page),
                'missing',(SELECT count(*) FROM broken),
                'sample',(SELECT key FROM broken LIMIT 1),
                'cursor',(SELECT jsonb_build_object(%s) FROM page c ORDER BY %s LIMIT 1)
            )
        $query$,selection,rule.child_name,rule.child_name,ordering,cursor_ordering,ordering,
          key_json,present,rule.parent_name,relation_match,key_json,last_ordering);
        INSERT INTO exchange.reference_rules VALUES (
            rule.child_name||'.'||rule.conname,rule.child_name,rule.parent_name,
            child_cols,parent_cols,pk_cols,page_query);
        INSERT INTO exchange.reference_audit_state(rule_name)
            VALUES (rule.child_name||'.'||rule.conname);
    END LOOP;
    -- 부모 제약 제거 시 파티션에 복제된 외래 키도 함께 제거된다.
    FOR rule IN
        SELECT c.conname,t.relname FROM pg_constraint c
        JOIN pg_class t ON t.oid=c.conrelid JOIN pg_namespace n ON n.oid=t.relnamespace
        WHERE c.contype='f' AND c.conparentid=0 AND n.nspname='exchange'
    LOOP
        EXECUTE format('ALTER TABLE exchange.%I DROP CONSTRAINT %I',rule.relname,rule.conname);
    END LOOP;
END $$;

CREATE FUNCTION exchange.check_reference_page(rule_name text, cursor_key jsonb, page_size integer)
RETURNS jsonb LANGUAGE plpgsql AS $$
DECLARE query text; result jsonb;
BEGIN
    IF page_size IS NULL OR page_size NOT BETWEEN 1 AND 5000 THEN
        RAISE EXCEPTION 'Reference page size must be 1..5000';
    END IF;
    SELECT page_sql INTO STRICT query FROM exchange.reference_rules WHERE name=rule_name;
    EXECUTE query INTO result USING cursor_key,page_size;
    RETURN result;
END $$;
-- 이름/SQL의 변경은 migration 관리 연결에서만 허용한다.
REVOKE ALL ON exchange.reference_rules FROM PUBLIC;
REVOKE ALL ON FUNCTION exchange.check_reference_page(text,jsonb,integer) FROM PUBLIC;
