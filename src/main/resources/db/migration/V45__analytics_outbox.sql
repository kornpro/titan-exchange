-- 분석 수집은 기본 꺼짐입니다. Kafka/ClickHouse 장애는 이 테이블의 발송에만 영향을 줍니다.
CREATE TABLE exchange.analytics_capture_settings (
  id SMALLINT PRIMARY KEY CHECK(id=1), enabled BOOLEAN NOT NULL DEFAULT FALSE
);
INSERT INTO exchange.analytics_capture_settings(id) VALUES(1);
CREATE TABLE exchange.analytics_outbox (
  sequence BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  event_id UUID NOT NULL UNIQUE DEFAULT gen_random_uuid(),
  occurred_at TIMESTAMPTZ NOT NULL, principal_id TEXT NOT NULL,
  category VARCHAR(80) NOT NULL, dimension VARCHAR(128) NOT NULL,
  amount NUMERIC(38,18) NOT NULL, unit VARCHAR(20) NOT NULL,
  root_uuid UUID NOT NULL, parent_uuid UUID NOT NULL
);
-- actor_id는 내부 식별자입니다. Kafka로 나갈 때 HMAC 가명으로 변환합니다.
CREATE FUNCTION exchange.capture_analytics_command() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT (SELECT enabled FROM exchange.analytics_capture_settings WHERE id=1) THEN RETURN NEW; END IF;
  IF NOT EXISTS(SELECT 1 FROM exchange.principals WHERE id=NEW.actor_id AND kind='CUSTOMER') THEN RETURN NEW; END IF;
  INSERT INTO exchange.analytics_outbox(occurred_at,principal_id,category,dimension,amount,unit,root_uuid,parent_uuid)
  VALUES(NEW.recorded_at,NEW.actor_id::text,NEW.command_type||'.'||NEW.status,'NONE',0,'NONE',NEW.root_uuid,NEW.execution_uuid);
  RETURN NEW;
END $$;
CREATE TRIGGER analytics_command AFTER INSERT ON exchange.commands
FOR EACH ROW EXECUTE FUNCTION exchange.capture_analytics_command();

CREATE FUNCTION exchange.capture_analytics_trade() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE market exchange.markets; command exchange.commands; buyer TEXT; seller TEXT;
BEGIN
  IF NOT (SELECT enabled FROM exchange.analytics_capture_settings WHERE id=1) THEN RETURN NEW; END IF;
  SELECT * INTO STRICT market FROM exchange.markets WHERE id=NEW.market_id;
  SELECT * INTO STRICT command FROM exchange.commands WHERE id=NEW.command_id;
  SELECT a.principal_id::text INTO STRICT buyer FROM exchange.orders o JOIN exchange.accounts a ON a.id=o.account_id WHERE o.id=NEW.buyer_order_id;
  SELECT a.principal_id::text INTO STRICT seller FROM exchange.orders o JOIN exchange.accounts a ON a.id=o.account_id WHERE o.id=NEW.seller_order_id;
  INSERT INTO exchange.analytics_outbox(occurred_at,principal_id,category,dimension,amount,unit,root_uuid,parent_uuid)
  VALUES
    (NEW.recorded_at,'market','TRADE',market.symbol,NEW.quote_amount,market.quote_asset,command.root_uuid,command.execution_uuid),
    (NEW.recorded_at,buyer,'BUY_TRADE',market.symbol,NEW.quote_amount,market.quote_asset,command.root_uuid,command.execution_uuid),
    (NEW.recorded_at,seller,'SELL_TRADE',market.symbol,NEW.quote_amount,market.quote_asset,command.root_uuid,command.execution_uuid),
    (NEW.recorded_at,buyer,'FEE',market.symbol,NEW.buyer_fee,market.quote_asset,command.root_uuid,command.execution_uuid),
    (NEW.recorded_at,seller,'FEE',market.symbol,NEW.seller_fee,market.quote_asset,command.root_uuid,command.execution_uuid);
  RETURN NEW;
END $$;
CREATE TRIGGER analytics_trade AFTER INSERT ON exchange.trades
FOR EACH ROW EXECUTE FUNCTION exchange.capture_analytics_trade();

-- 입금은 관찰 시작→잔고 반영, 출금은 신청→체인 확인까지의 시간입니다.
CREATE FUNCTION exchange.capture_analytics_deposit() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE principal TEXT;
BEGIN
  IF NEW.status <> 'CREDITED' OR OLD.status = 'CREDITED'
    OR NOT (SELECT enabled FROM exchange.analytics_capture_settings WHERE id=1) THEN RETURN NEW; END IF;
  SELECT principal_id::text INTO STRICT principal FROM exchange.accounts WHERE id=NEW.account_id;
  INSERT INTO exchange.analytics_outbox(occurred_at,principal_id,category,dimension,amount,unit,root_uuid,parent_uuid)
  VALUES (NEW.updated_at,principal,'DEPOSIT_CREDITED',NEW.network_code,NEW.amount,NEW.asset_code,NEW.root_uuid,NEW.parent_uuid),
    (NEW.updated_at,principal,'DEPOSIT_DURATION',NEW.network_code,greatest(0,extract(epoch FROM (NEW.updated_at-NEW.created_at))*1000),'MS',NEW.root_uuid,NEW.parent_uuid);
  RETURN NEW;
END $$;
CREATE TRIGGER analytics_deposit AFTER UPDATE OF status ON exchange.deposits
FOR EACH ROW EXECUTE FUNCTION exchange.capture_analytics_deposit();
CREATE FUNCTION exchange.capture_analytics_withdrawal() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE principal TEXT;
BEGIN
  IF NEW.status <> 'CONFIRMED' OR OLD.status = 'CONFIRMED'
    OR NOT (SELECT enabled FROM exchange.analytics_capture_settings WHERE id=1) THEN RETURN NEW; END IF;
  SELECT principal_id::text INTO STRICT principal FROM exchange.accounts WHERE id=NEW.account_id;
  INSERT INTO exchange.analytics_outbox(occurred_at,principal_id,category,dimension,amount,unit,root_uuid,parent_uuid)
  VALUES (NEW.completed_at,principal,'WITHDRAWAL_CONFIRMED',NEW.network_code,NEW.amount,NEW.asset_code,NEW.root_uuid,NEW.parent_uuid),
    (NEW.completed_at,principal,'WITHDRAWAL_DURATION',NEW.network_code,greatest(0,extract(epoch FROM (NEW.completed_at-NEW.created_at))*1000),'MS',NEW.root_uuid,NEW.parent_uuid);
  RETURN NEW;
END $$;
CREATE TRIGGER analytics_withdrawal AFTER UPDATE OF status ON exchange.withdrawals
FOR EACH ROW EXECUTE FUNCTION exchange.capture_analytics_withdrawal();
