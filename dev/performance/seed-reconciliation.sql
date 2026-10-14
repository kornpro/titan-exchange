-- 저장된 대사 결과의 조회 전용 데이터입니다. 원장 합산 작업을 실행하지 않습니다.
INSERT INTO exchange.principals(id,kind,issuer,subject)
SELECT md5('customer-' || n)::uuid,'CUSTOMER','benchmark',n::text
FROM generate_series(0,100) n;
INSERT INTO exchange.accounts(id,principal_id,kind,status)
SELECT md5('account-' || n)::uuid,md5('customer-' || n)::uuid,'CUSTOMER','ACTIVE'
FROM generate_series(0,100) n;
INSERT INTO exchange.assets(code,decimal_places) VALUES ('BASE',8),('QUOTE',8);
INSERT INTO exchange.principals(id,kind,issuer,subject)
VALUES (md5('admin-principal')::uuid,'ADMIN','benchmark','admin');
INSERT INTO exchange.admins(id,principal_id,display_name)
VALUES (md5('admin')::uuid,md5('admin-principal')::uuid,'Benchmark admin');

-- 절반은 한 계정의 QUOTE에 집중합니다. 나머지는 다른 계정, 다른 자산,
-- 기간 시작 직전과 끝 경계의 기록으로 구성하여 검색 조건도 대조합니다.
CREATE TEMP TABLE fixture AS
SELECT n,
 CASE WHEN n%2=0 OR n%8 IN (1,3,5) THEN 0 ELSE 1+(n%100) END AS customer,
 CASE WHEN n%8=1 THEN 'BASE' ELSE 'QUOTE' END AS asset,
 CASE
   WHEN n%8=3 THEN timestamptz '2026-01-15 00:00:00+00' - interval '1 microsecond'
   WHEN n%8=5 THEN timestamptz '2026-02-15 00:00:00+00'
   WHEN :same_time THEN timestamptz '2026-01-15 00:00:00+00'
   ELSE timestamptz '2026-01-15 00:00:00+00'
     + ((n-1)/10)::double precision / (:rows/10) * interval '30 days'
 END AS at
FROM generate_series(1,:rows) n;

INSERT INTO exchange.balance_reconciliation_runs(
 id,admin_id,request_id,account_id,asset_code,checked_at,recorded_at,entry_count,
 expected_available,actual_available,expected_reserved,actual_reserved,root_uuid,uuid)
SELECT md5('run-' || n)::uuid,md5('admin')::uuid,md5('request-' || n)::uuid,
 md5('account-' || customer)::uuid,asset,at,at,n,
 1000,CASE WHEN n%10=0 THEN 999 ELSE 1000 END,100,100,
 md5('root-' || n)::uuid,md5('execution-' || n)::uuid
FROM fixture;
VACUUM (ANALYZE) exchange.balance_reconciliation_runs;
