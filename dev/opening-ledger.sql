-- 개발 전용: 알려진 시작 자금의 출처를 보완합니다. 현재 고객 잔고를 덮어쓰지 않습니다.
-- 한 DO 문 전체가 하나의 트랜잭션입니다. 어느 단계든 실패하면 전부 취소됩니다.
DO $$
DECLARE
  system_actor UUID := '00000000-0000-0000-0000-000000000004';
  funding_account UUID := '00000000-0000-0000-0000-00000000000e';
  buyer_account UUID := '00000000-0000-0000-0000-00000000000b';
  seller_account UUID := '00000000-0000-0000-0000-00000000000c';
  command_id UUID := gen_random_uuid();
  trace_id UUID := gen_random_uuid();
  recorded TIMESTAMPTZ := clock_timestamp();
  next_sequence BIGINT;
  transaction_id UUID;
  funding RECORD;
  operation INTEGER := 0;
BEGIN
  IF current_database() NOT IN ('titan_demo','titan_test') THEN
    RAISE EXCEPTION 'Opening ledger is allowed only in dedicated demo/test databases';
  END IF;
  PERFORM set_config('search_path','exchange,public',true);
  PERFORM set_config('lock_timeout','3s',true);
  -- 엔진이 실행 중이면 잠금 대기 후 실패합니다. 시작 전 한 번만 수행합니다.
  PERFORM pg_advisory_xact_lock(71002,1);
  SELECT last_command_sequence+1 INTO STRICT next_sequence FROM engine_state WHERE id=1 FOR UPDATE;

  IF EXISTS (SELECT 1 FROM commands WHERE actor_id=system_actor AND request_id='demo-opening-v1') THEN
    RAISE NOTICE 'Opening ledger already exists; balances are unchanged';
    RETURN;
  END IF;

  -- 이 코드가 알고 있는 두 개발 계정인지 확인합니다. 임의 계정을 대상으로 실행하지 않습니다.
  IF (SELECT COUNT(*) FROM accounts a JOIN principals p ON p.id=a.principal_id
      WHERE a.kind='CUSTOMER' AND p.kind='CUSTOMER'
        AND p.issuer='https://localhost:18444/realms/titan-demo'
        AND ((a.id=buyer_account AND p.subject='10000000-0000-0000-0000-000000000001')
          OR (a.id=seller_account AND p.subject='10000000-0000-0000-0000-000000000002'))) <> 2 THEN
    RAISE EXCEPTION 'Known demo customer identities are required';
  END IF;
  IF EXISTS (SELECT 1 FROM accounts WHERE id=funding_account)
      OR EXISTS (SELECT 1 FROM principals WHERE id=system_actor) THEN
    RAISE EXCEPTION 'Opening identity already exists without its completed command';
  END IF;
  IF (SELECT COUNT(*) FROM balances WHERE
      (account_id=buyer_account AND asset_code='TQUOTE')
      OR (account_id=seller_account AND asset_code='TBASE')) <> 2 THEN
    RAISE EXCEPTION 'Opening balances are missing';
  END IF;
  -- 신규 DB와 기존 거래가 있는 DB 모두 같은 검사를 합니다.
  -- 실제 차액을 초기 금액으로 삼지 않고, seed.sql의 고정 초기 금액과 비교합니다.
  IF EXISTS (
    SELECT 1 FROM balances b
    LEFT JOIN (
      SELECT account_id,asset_code,
        COALESCE(SUM(amount) FILTER (WHERE bucket='AVAILABLE'),0) AS available,
        COALESCE(SUM(amount) FILTER (WHERE bucket='RESERVED'),0) AS reserved
      FROM ledger_entries GROUP BY account_id,asset_code
    ) l ON l.account_id=b.account_id AND l.asset_code=b.asset_code
    WHERE b.available-COALESCE(l.available,0) <>
      CASE WHEN b.account_id=buyer_account AND b.asset_code='TQUOTE' THEN 1000000
           WHEN b.account_id=seller_account AND b.asset_code='TBASE' THEN 10000 ELSE 0 END
      OR b.reserved-COALESCE(l.reserved,0) <> 0
  ) THEN
    RAISE EXCEPTION 'Opening evidence does not match: investigate balances and retained ledger; no adjustment made';
  END IF;

  INSERT INTO principals(id,kind,issuer,subject)
    VALUES(system_actor,'SYSTEM','titan-local-demo','opening-ledger-v1');
  INSERT INTO accounts(id,kind,status) VALUES(funding_account,'TEST_FUNDING','ACTIVE');
  INSERT INTO commands(id,actor_id,request_id,command_type,payload_hash,command_sequence,status,
      result_code,result_http_status,root_uuid,execution_uuid,received_at,recorded_at)
    VALUES(command_id,system_actor,'demo-opening-v1','TEST_FUNDING',
      encode(sha256(convert_to('demo-opening-v1:buyer:TQUOTE:1000000:seller:TBASE:10000','UTF8')),'hex'),
      next_sequence,'SUCCEEDED','DEMO_OPENING_RECORDED',200,trace_id,trace_id,recorded,recorded);
  INSERT INTO command_results(command_id,response_body)
    VALUES(command_id,'{"code":"DEMO_OPENING_RECORDED","source":"dev/seed.sql","customerBalancesChanged":false}');

  FOR funding IN SELECT * FROM (VALUES
      (buyer_account,'TQUOTE',1000000::numeric),
      (seller_account,'TBASE',10000::numeric)
    ) AS initial(account_id,asset,amount)
  LOOP
    operation := operation+1;
    transaction_id := gen_random_uuid();
    -- 자산을 발행한 개발용 반대 계정만 음수입니다. 고객·수수료 계정에는 허용하지 않습니다.
    INSERT INTO balances(account_id,account_kind,asset_code,available,updated_at)
      VALUES(funding_account,'TEST_FUNDING',funding.asset,-funding.amount,recorded);
    INSERT INTO ledger_transactions(recorded_at,id,command_id,operation_index,type)
      VALUES(recorded,transaction_id,command_id,operation,'TEST_FUNDING');
    INSERT INTO ledger_entries(recorded_at,id,ledger_transaction_id,entry_index,account_id,asset_code,bucket,amount)
      VALUES(recorded,gen_random_uuid(),transaction_id,1,funding.account_id,funding.asset,'AVAILABLE',funding.amount),
            (recorded,gen_random_uuid(),transaction_id,2,funding_account,funding.asset,'AVAILABLE',-funding.amount);
  END LOOP;
  UPDATE engine_state SET last_command_sequence=next_sequence,updated_at=recorded WHERE id=1;
  RAISE NOTICE 'Opening ledger recorded; existing customer balances and orders are unchanged';
END $$;
