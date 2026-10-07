-- 현물 거래 시스템 PostgreSQL 스키마 v1
-- 파티션은 db/operations/create_partitions.sql로 서비스 시작 전에 준비한다.
-- PostgreSQL 18 대상. 금액 계산, 역할별 접근, 상태 전이는 Java 서비스에서 검증한다.
CREATE SCHEMA exchange;
SET search_path TO exchange, public;

-- NUMERIC의 NaN이 금액 검사를 통과하지 못하게 한다.
-- 소수점 초과 입력의 반올림은 JDBC 바인딩 이전 Java 검증으로 금지한다.
CREATE DOMAIN decimal_amount AS NUMERIC(38,18)
    CHECK (VALUE <> 'NaN'::NUMERIC);

-- 1. 인증 주체: 고객, 관리자, 시스템을 명령 실행자로 공통 참조한다.
CREATE TABLE principals (
    id UUID PRIMARY KEY,
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('CUSTOMER', 'ADMIN', 'SYSTEM')),
    issuer VARCHAR(300) NOT NULL,
    subject VARCHAR(200) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (issuer, subject)
);

CREATE TABLE accounts (
    id UUID PRIMARY KEY,
    principal_id UUID UNIQUE REFERENCES principals(id),
    kind VARCHAR(20) NOT NULL CHECK (kind IN ('CUSTOMER', 'FEE', 'TEST_FUNDING')),
    status VARCHAR(24) NOT NULL CHECK (status IN ('ACTIVE', 'TRADING_BLOCKED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (id, kind),
    CHECK ((kind = 'CUSTOMER' AND principal_id IS NOT NULL)
        OR (kind <> 'CUSTOMER' AND principal_id IS NULL))
);

CREATE TABLE assets (
    code VARCHAR(20) PRIMARY KEY,
    decimal_places SMALLINT NOT NULL CHECK (decimal_places BETWEEN 0 AND 18),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    CHECK (code ~ '^[A-Z0-9]{2,20}$')
);

CREATE TABLE markets (
    id UUID PRIMARY KEY,
    symbol VARCHAR(45) NOT NULL UNIQUE,
    base_asset VARCHAR(20) NOT NULL REFERENCES assets(code),
    quote_asset VARCHAR(20) NOT NULL REFERENCES assets(code),
    status VARCHAR(12) NOT NULL CHECK (status IN ('OPEN', 'PAUSED')),
    current_rule_version INTEGER NOT NULL CHECK (current_rule_version > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (base_asset <> quote_asset)
);

-- 과거 주문에 적용된 규칙은 수정하지 않고 새 버전으로 추가한다.
CREATE TABLE market_rules (
    market_id UUID NOT NULL REFERENCES markets(id),
    version INTEGER NOT NULL CHECK (version > 0),
    price_tick decimal_amount NOT NULL CHECK (price_tick > 0),
    quantity_step decimal_amount NOT NULL CHECK (quantity_step > 0),
    min_order_amount decimal_amount NOT NULL CHECK (min_order_amount > 0),
    max_order_amount decimal_amount NOT NULL CHECK (max_order_amount >= min_order_amount),
    max_order_quantity decimal_amount NOT NULL CHECK (max_order_quantity > 0),
    fee_rate decimal_amount NOT NULL CHECK (fee_rate >= 0 AND fee_rate < 1),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (market_id, version)
);
ALTER TABLE markets ADD CONSTRAINT fk_markets_current_rule
    FOREIGN KEY (id, current_rule_version) REFERENCES market_rules(market_id, version)
    DEFERRABLE INITIALLY DEFERRED;

-- 2. 현재 잔고: 테스트 발행 반대 계정만 available 음수를 허용한다.
CREATE TABLE balances (
    account_id UUID NOT NULL,
    account_kind VARCHAR(20) NOT NULL,
    asset_code VARCHAR(20) NOT NULL REFERENCES assets(code),
    available decimal_amount NOT NULL DEFAULT 0,
    reserved decimal_amount NOT NULL DEFAULT 0 CHECK (reserved >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (account_id, asset_code),
    FOREIGN KEY (account_id, account_kind) REFERENCES accounts(id, kind),
    CHECK (account_kind = 'TEST_FUNDING' OR available >= 0),
    CHECK (account_kind = 'CUSTOMER' OR reserved = 0)
);

-- 3. 확정 명령. 서버 재시작 후에도 모든 기간에 걸쳐 중복을 방지한다.
CREATE TABLE commands (
    id UUID PRIMARY KEY,
    actor_id UUID NOT NULL REFERENCES principals(id),
    request_id VARCHAR(128) NOT NULL CHECK (length(request_id) > 0),
    command_type VARCHAR(40) NOT NULL CHECK (command_type IN (
        'PLACE_ORDER', 'CANCEL_ORDER', 'PAUSE_MARKET', 'RESUME_MARKET',
        'UPDATE_MARKET_RULES', 'BLOCK_ACCOUNT', 'UNBLOCK_ACCOUNT', 'TEST_FUNDING')),
    payload_hash CHAR(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    command_sequence BIGINT NOT NULL UNIQUE CHECK (command_sequence > 0),
    status VARCHAR(12) NOT NULL CHECK (status IN ('SUCCEEDED', 'REJECTED')),
    result_code VARCHAR(64) NOT NULL,
    result_http_status SMALLINT NOT NULL CHECK (result_http_status BETWEEN 200 AND 499),
    root_uuid UUID NOT NULL,
    execution_uuid UUID NOT NULL,
    parent_uuid UUID,
    received_at TIMESTAMPTZ NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    UNIQUE (actor_id, request_id),
    UNIQUE (id, recorded_at)
);
CREATE INDEX idx_commands_root ON commands(root_uuid);

-- 큰 응답은 명령 검색 인덱스와 분리한다. 비밀번호, 인증 헤더는 저장하지 않는다.
CREATE TABLE command_results (
    command_id UUID PRIMARY KEY REFERENCES commands(id),
    response_body JSONB NOT NULL
);

-- 엔진의 단일 실행 권한은 전용 DB 연결의 advisory lock + 명령 tx의 행 잠금으로 확인한다.
-- epoch 검증 없는 단순 만료시각 방식의 리더 선출은 사용하지 않는다.
CREATE TABLE engine_state (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    epoch BIGINT NOT NULL DEFAULT 0 CHECK (epoch >= 0),
    owner_uuid UUID,
    last_command_sequence BIGINT NOT NULL DEFAULT 0 CHECK (last_command_sequence >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO engine_state(id) VALUES (1);

-- 4. 주문 현재 상태. 과거에 접수된 주문도 활성 상태일 수 있으므로 날짜 분할하지 않는다.
CREATE TABLE orders (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id),
    market_id UUID NOT NULL REFERENCES markets(id),
    market_rule_version INTEGER NOT NULL,
    created_command_id UUID NOT NULL UNIQUE REFERENCES commands(id),
    last_command_id UUID NOT NULL REFERENCES commands(id),
    side VARCHAR(4) NOT NULL CHECK (side IN ('BUY', 'SELL')),
    limit_price decimal_amount NOT NULL CHECK (limit_price > 0),
    original_quantity decimal_amount NOT NULL CHECK (original_quantity > 0),
    filled_quantity decimal_amount NOT NULL DEFAULT 0 CHECK (filled_quantity >= 0),
    canceled_quantity decimal_amount NOT NULL DEFAULT 0 CHECK (canceled_quantity >= 0),
    remaining_quantity decimal_amount NOT NULL CHECK (remaining_quantity >= 0),
    reserved_asset VARCHAR(20) NOT NULL,
    reserved_amount decimal_amount NOT NULL CHECK (reserved_amount >= 0),
    priority_sequence BIGINT NOT NULL UNIQUE CHECK (priority_sequence > 0),
    status VARCHAR(24) NOT NULL CHECK (status IN ('OPEN','PARTIALLY_FILLED','FILLED','CANCELED')),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (id, market_id),
    FOREIGN KEY (market_id, market_rule_version) REFERENCES market_rules(market_id, version),
    FOREIGN KEY (account_id, reserved_asset) REFERENCES balances(account_id, asset_code),
    CHECK (original_quantity = filled_quantity + canceled_quantity + remaining_quantity),
    CHECK (
        (status = 'OPEN' AND filled_quantity = 0 AND canceled_quantity = 0
            AND remaining_quantity > 0 AND reserved_amount > 0)
        OR (status = 'PARTIALLY_FILLED' AND filled_quantity > 0 AND canceled_quantity = 0
            AND remaining_quantity > 0 AND reserved_amount > 0)
        OR (status = 'FILLED' AND filled_quantity = original_quantity
            AND remaining_quantity = 0 AND canceled_quantity = 0 AND reserved_amount = 0)
        OR (status = 'CANCELED' AND canceled_quantity > 0
            AND remaining_quantity = 0 AND reserved_amount = 0)
    )
);
CREATE INDEX idx_orders_account_page ON orders(account_id, created_at DESC, id DESC);
CREATE INDEX idx_orders_market_page ON orders(market_id, created_at DESC, id DESC);
CREATE INDEX idx_orders_admin_page ON orders(created_at DESC, id DESC);
CREATE INDEX idx_orders_active_book ON orders(market_id, side, limit_price, priority_sequence)
    WHERE status IN ('OPEN', 'PARTIALLY_FILLED');

-- 5. 확정 이력: recorded_at는 명령에서 한 번 결정해 하위 행에 그대로 전달한다.
-- 파티션 키를 포함한 FK로 같은 명령을 다른 달에 중복 저장하지 못하게 한다.
CREATE TABLE trades (
    recorded_at TIMESTAMPTZ NOT NULL,
    id UUID NOT NULL,
    command_id UUID NOT NULL,
    match_index INTEGER NOT NULL CHECK (match_index > 0),
    market_id UUID NOT NULL REFERENCES markets(id),
    buyer_order_id UUID NOT NULL,
    seller_order_id UUID NOT NULL,
    maker_side VARCHAR(4) NOT NULL CHECK (maker_side IN ('BUY', 'SELL')),
    price decimal_amount NOT NULL CHECK (price > 0),
    quantity decimal_amount NOT NULL CHECK (quantity > 0),
    quote_amount decimal_amount NOT NULL CHECK (quote_amount > 0),
    buyer_fee decimal_amount NOT NULL CHECK (buyer_fee >= 0),
    seller_fee decimal_amount NOT NULL CHECK (seller_fee >= 0 AND seller_fee <= quote_amount),
    PRIMARY KEY (recorded_at, id),
    UNIQUE (recorded_at, command_id, match_index),
    FOREIGN KEY (command_id, recorded_at) REFERENCES commands(id, recorded_at),
    FOREIGN KEY (buyer_order_id, market_id) REFERENCES orders(id, market_id),
    FOREIGN KEY (seller_order_id, market_id) REFERENCES orders(id, market_id),
    CHECK (buyer_order_id <> seller_order_id),
    CHECK (quote_amount = price * quantity)
) PARTITION BY RANGE (recorded_at);
CREATE INDEX idx_trades_market_page ON trades(market_id, recorded_at DESC, id DESC);
CREATE INDEX idx_trades_buyer_order ON trades(buyer_order_id, recorded_at DESC, id DESC);
CREATE INDEX idx_trades_seller_order ON trades(seller_order_id, recorded_at DESC, id DESC);

-- 사용자별 체결 조회 전용 얇은 테이블. 체결 한 건당 BUY/SELL 두 행을 같은 tx에 쓴다.
CREATE TABLE account_trades (
    recorded_at TIMESTAMPTZ NOT NULL,
    trade_id UUID NOT NULL,
    account_id UUID NOT NULL REFERENCES accounts(id),
    side VARCHAR(4) NOT NULL CHECK (side IN ('BUY','SELL')),
    PRIMARY KEY (recorded_at, trade_id, side),
    FOREIGN KEY (recorded_at, trade_id) REFERENCES trades(recorded_at, id)
) PARTITION BY RANGE (recorded_at);
CREATE INDEX idx_account_trades_page ON account_trades(account_id, recorded_at DESC, trade_id DESC);

CREATE TABLE ledger_transactions (
    recorded_at TIMESTAMPTZ NOT NULL,
    id UUID NOT NULL,
    command_id UUID NOT NULL,
    operation_index INTEGER NOT NULL CHECK (operation_index > 0),
    trade_id UUID,
    order_id UUID REFERENCES orders(id),
    type VARCHAR(32) NOT NULL CHECK (type IN ('ORDER_RESERVE', 'TRADE_SETTLEMENT',
        'RESERVATION_RELEASE', 'ORDER_CANCEL_RELEASE', 'TEST_FUNDING')),
    PRIMARY KEY (recorded_at, id),
    UNIQUE (recorded_at, command_id, operation_index),
    FOREIGN KEY (command_id, recorded_at) REFERENCES commands(id, recorded_at),
    FOREIGN KEY (recorded_at, trade_id) REFERENCES trades(recorded_at, id),
    CHECK ((type = 'TRADE_SETTLEMENT') = (trade_id IS NOT NULL))
) PARTITION BY RANGE (recorded_at);
CREATE INDEX idx_ledger_transactions_order ON ledger_transactions(order_id, recorded_at, id);

CREATE TABLE ledger_entries (
    recorded_at TIMESTAMPTZ NOT NULL,
    id UUID NOT NULL,
    ledger_transaction_id UUID NOT NULL,
    entry_index INTEGER NOT NULL CHECK (entry_index > 0),
    account_id UUID NOT NULL,
    asset_code VARCHAR(20) NOT NULL,
    bucket VARCHAR(12) NOT NULL CHECK (bucket IN ('AVAILABLE','RESERVED')),
    amount decimal_amount NOT NULL CHECK (amount <> 0),
    PRIMARY KEY (recorded_at, id),
    UNIQUE (recorded_at, ledger_transaction_id, entry_index),
    FOREIGN KEY (recorded_at, ledger_transaction_id) REFERENCES ledger_transactions(recorded_at, id),
    FOREIGN KEY (account_id, asset_code) REFERENCES balances(account_id, asset_code)
) PARTITION BY RANGE (recorded_at);
CREATE INDEX idx_ledger_entries_account_page ON ledger_entries(account_id, asset_code, recorded_at DESC, id DESC);

CREATE TABLE transaction_events (
    recorded_at TIMESTAMPTZ NOT NULL,
    id UUID NOT NULL,
    command_id UUID NOT NULL,
    transaction_sequence INTEGER NOT NULL CHECK (transaction_sequence > 0),
    event_type VARCHAR(64) NOT NULL,
    root_uuid UUID NOT NULL,
    uuid UUID NOT NULL,
    parent_uuid UUID,
    details JSONB NOT NULL DEFAULT '{}'::JSONB,
    PRIMARY KEY (recorded_at, id),
    UNIQUE (recorded_at, command_id, transaction_sequence),
    FOREIGN KEY (command_id, recorded_at) REFERENCES commands(id, recorded_at)
) PARTITION BY RANGE (recorded_at);
CREATE INDEX idx_events_root ON transaction_events(root_uuid, recorded_at, transaction_sequence);
CREATE INDEX idx_events_uuid ON transaction_events(uuid, recorded_at, transaction_sequence);

-- 6. 알림 작업. 외부 부작용은 idempotency key를 지원하는 연동 또는 결과 대사가 필요하다.
CREATE TABLE outbox (
    id UUID PRIMARY KEY,
    event_recorded_at TIMESTAMPTZ NOT NULL,
    event_id UUID NOT NULL,
    destination VARCHAR(100) NOT NULL,
    delivery_key UUID NOT NULL UNIQUE,
    root_uuid UUID NOT NULL,
    parent_uuid UUID NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING','PROCESSING','RETRY_WAIT','SUCCEEDED','FAILED')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    max_attempts INTEGER NOT NULL DEFAULT 5 CHECK (max_attempts > 0),
    next_attempt_at TIMESTAMPTZ NOT NULL,
    lease_owner UUID,
    lease_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ,
    UNIQUE (event_recorded_at, event_id, destination),
    FOREIGN KEY (event_recorded_at, event_id) REFERENCES transaction_events(recorded_at, id),
    CHECK ((status = 'PROCESSING' AND lease_owner IS NOT NULL AND lease_until IS NOT NULL)
        OR (status <> 'PROCESSING' AND lease_owner IS NULL AND lease_until IS NULL)),
    CHECK ((status IN ('SUCCEEDED','FAILED')) = (completed_at IS NOT NULL))
);
CREATE INDEX idx_outbox_ready ON outbox(next_attempt_at, id)
    WHERE status IN ('PENDING','RETRY_WAIT');
CREATE INDEX idx_outbox_expired_lease ON outbox(lease_until, id) WHERE status = 'PROCESSING';

CREATE TABLE outbox_payloads (
    outbox_id UUID PRIMARY KEY REFERENCES outbox(id),
    body JSONB NOT NULL
);

CREATE TABLE outbox_attempts (
    id UUID PRIMARY KEY,
    outbox_id UUID NOT NULL REFERENCES outbox(id),
    attempt_number INTEGER NOT NULL CHECK (attempt_number > 0),
    uuid UUID NOT NULL UNIQUE,
    root_uuid UUID NOT NULL,
    parent_uuid UUID NOT NULL,
    started_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    outcome VARCHAR(16) NOT NULL CHECK (outcome IN ('RUNNING','SUCCEEDED','FAILED','UNKNOWN')),
    http_status SMALLINT CHECK (http_status BETWEEN 100 AND 599),
    error_code VARCHAR(64),
    UNIQUE (outbox_id, attempt_number),
    CHECK ((outcome = 'RUNNING') = (completed_at IS NULL))
);
CREATE INDEX idx_attempts_root ON outbox_attempts(root_uuid, started_at);

-- 7. 관리자. 인증 비밀번호/세션 테이블은 로그인 공급자 결정 후 별도 migration으로 추가한다.
CREATE TABLE admins (
    id UUID PRIMARY KEY,
    principal_id UUID NOT NULL UNIQUE REFERENCES principals(id),
    display_name VARCHAR(100) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE admin_roles (
    id UUID PRIMARY KEY,
    code VARCHAR(40) NOT NULL UNIQUE,
    name VARCHAR(100) NOT NULL
);
CREATE TABLE admin_permissions (
    code VARCHAR(64) PRIMARY KEY,
    description VARCHAR(200) NOT NULL
);
CREATE TABLE admin_role_members (
    admin_id UUID NOT NULL REFERENCES admins(id),
    role_id UUID NOT NULL REFERENCES admin_roles(id),
    PRIMARY KEY (admin_id, role_id)
);
CREATE INDEX idx_role_members_role ON admin_role_members(role_id, admin_id);
CREATE TABLE admin_role_permissions (
    role_id UUID NOT NULL REFERENCES admin_roles(id),
    permission_code VARCHAR(64) NOT NULL REFERENCES admin_permissions(code),
    PRIMARY KEY (role_id, permission_code)
);
CREATE TABLE admin_audit_logs (
    occurred_at TIMESTAMPTZ NOT NULL,
    id UUID NOT NULL,
    admin_id UUID REFERENCES admins(id),
    command_id UUID REFERENCES commands(id),
    action VARCHAR(64) NOT NULL,
    target_type VARCHAR(40) NOT NULL,
    target_id VARCHAR(128),
    reason VARCHAR(1000),
    outcome VARCHAR(16) NOT NULL CHECK (outcome IN ('SUCCEEDED','REJECTED','FAILED','UNKNOWN')),
    before_values JSONB,
    after_values JSONB,
    error_code VARCHAR(64),
    root_uuid UUID NOT NULL,
    uuid UUID NOT NULL,
    parent_uuid UUID,
    client_ip INET,
    PRIMARY KEY (occurred_at, id)
) PARTITION BY RANGE (occurred_at);
CREATE INDEX idx_audit_admin_page ON admin_audit_logs(admin_id, occurred_at DESC, id DESC);
CREATE INDEX idx_audit_root ON admin_audit_logs(root_uuid, occurred_at, id);

-- 8. 집계는 원본에서 다시 만들 수 있는 파생 데이터다.
CREATE TABLE market_daily_stats (
    day_utc DATE NOT NULL,
    market_id UUID NOT NULL REFERENCES markets(id),
    trade_count BIGINT NOT NULL CHECK (trade_count >= 0),
    base_volume decimal_amount NOT NULL CHECK (base_volume >= 0),
    quote_volume decimal_amount NOT NULL CHECK (quote_volume >= 0),
    fee_total decimal_amount NOT NULL CHECK (fee_total >= 0),
    updated_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (day_utc, market_id)
);
CREATE TABLE projection_checkpoints (
    name VARCHAR(100) PRIMARY KEY,
    last_command_sequence BIGINT NOT NULL DEFAULT 0 CHECK (last_command_sequence >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- DB 도구에서 조회할 수 있는 컬럼 설명
SET search_path TO exchange, public;
COMMENT ON COLUMN principals.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN principals.kind IS '주체 또는 계정 종류';
COMMENT ON COLUMN principals.issuer IS '인증 정보 발급자';
COMMENT ON COLUMN principals.subject IS '발급자 내부의 사용자 식별자';
COMMENT ON COLUMN principals.enabled IS '활성 여부';
COMMENT ON COLUMN principals.created_at IS '최초 생성 시각 UTC';
COMMENT ON COLUMN accounts.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN accounts.principal_id IS '인증 실행 주체 ID';
COMMENT ON COLUMN accounts.kind IS '주체 또는 계정 종류';
COMMENT ON COLUMN accounts.status IS '현재 상태. 허용값은 SQL CHECK 참조';
COMMENT ON COLUMN accounts.created_at IS '최초 생성 시각 UTC';
COMMENT ON COLUMN assets.code IS '고유 코드';
COMMENT ON COLUMN assets.decimal_places IS '허용 소수 자릿수';
COMMENT ON COLUMN assets.enabled IS '활성 여부';
COMMENT ON COLUMN markets.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN markets.symbol IS '거래쌍 외부 심볼';
COMMENT ON COLUMN markets.base_asset IS '매매 대상 자산';
COMMENT ON COLUMN markets.quote_asset IS '가격 및 수수료의 결제 자산';
COMMENT ON COLUMN markets.status IS '현재 상태. 허용값은 SQL CHECK 참조';
COMMENT ON COLUMN markets.current_rule_version IS '현재 적용 규칙 버전';
COMMENT ON COLUMN markets.created_at IS '최초 생성 시각 UTC';
COMMENT ON COLUMN markets.updated_at IS 'Java 저장 코드에서 갱신하는 최종 변경 시각';
COMMENT ON COLUMN market_rules.market_id IS '거래쌍 ID';
COMMENT ON COLUMN market_rules.version IS '변경하지 않고 보존하는 규칙 버전';
COMMENT ON COLUMN market_rules.price_tick IS '가격 최소 입력 단위';
COMMENT ON COLUMN market_rules.quantity_step IS '수량 최소 입력 단위';
COMMENT ON COLUMN market_rules.min_order_amount IS '최소 주문 대금';
COMMENT ON COLUMN market_rules.max_order_amount IS '최대 주문 대금';
COMMENT ON COLUMN market_rules.max_order_quantity IS '최대 주문 수량';
COMMENT ON COLUMN market_rules.fee_rate IS '수수료율';
COMMENT ON COLUMN market_rules.created_at IS '최초 생성 시각 UTC';
COMMENT ON COLUMN balances.account_id IS '자산 계정 ID';
COMMENT ON COLUMN balances.account_kind IS '계정 종류. 복합 FK로 계정 테이블과 일치';
COMMENT ON COLUMN balances.asset_code IS '자산 코드';
COMMENT ON COLUMN balances.available IS '사용 가능 자산량';
COMMENT ON COLUMN balances.reserved IS '예약 자산량';
COMMENT ON COLUMN balances.updated_at IS 'Java 저장 코드에서 갱신하는 최종 변경 시각';
COMMENT ON COLUMN commands.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN commands.actor_id IS '명령 실행 주체 ID';
COMMENT ON COLUMN commands.request_id IS '실행 주체 범위의 중복 방지 키';
COMMENT ON COLUMN commands.command_type IS '명령 종류';
COMMENT ON COLUMN commands.payload_hash IS '정규화 명령의 SHA-256 소문자 16진수';
COMMENT ON COLUMN commands.command_sequence IS '엔진 명령 처리 순번';
COMMENT ON COLUMN commands.status IS '현재 상태. 허용값은 SQL CHECK 참조';
COMMENT ON COLUMN commands.result_code IS '확정 업무 결과 코드';
COMMENT ON COLUMN commands.result_http_status IS '재요청에 반환할 업무 HTTP 상태';
COMMENT ON COLUMN commands.root_uuid IS '최초 요청 UUID';
COMMENT ON COLUMN commands.execution_uuid IS '명령 실행 구간 UUID';
COMMENT ON COLUMN commands.parent_uuid IS '상위 실행 구간 UUID. 부모가 HTTP 로그에만 존재할 수 있어 FK 없음';
COMMENT ON COLUMN commands.received_at IS '최초 요청 수신 시각';
COMMENT ON COLUMN commands.recorded_at IS '명령에서 고정한 UTC 기준 시각 및 파티션 키. 커밋 완료 시각은 아님';
COMMENT ON COLUMN command_results.command_id IS '확정 명령 ID';
COMMENT ON COLUMN command_results.response_body IS '확정 응답 본문. 현재 호출 추적값은 응답 조립 시 별도 주입';
COMMENT ON COLUMN engine_state.id IS '단일 엔진 상태 행. 값은 1';
COMMENT ON COLUMN engine_state.epoch IS '엔진 소유 세대';
COMMENT ON COLUMN engine_state.owner_uuid IS '현재 엔진 소유 인스턴스';
COMMENT ON COLUMN engine_state.last_command_sequence IS '마지막으로 확정 처리한 명령 순번';
COMMENT ON COLUMN engine_state.updated_at IS 'Java 저장 코드에서 갱신하는 최종 변경 시각';
COMMENT ON COLUMN orders.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN orders.account_id IS '자산 계정 ID';
COMMENT ON COLUMN orders.market_id IS '거래쌍 ID';
COMMENT ON COLUMN orders.market_rule_version IS '주문에 적용한 규칙 버전';
COMMENT ON COLUMN orders.created_command_id IS '주문 생성 명령';
COMMENT ON COLUMN orders.last_command_id IS '주문 상태의 최종 변경 명령';
COMMENT ON COLUMN orders.side IS 'BUY 또는 SELL';
COMMENT ON COLUMN orders.limit_price IS '지정가';
COMMENT ON COLUMN orders.original_quantity IS '원래 주문 수량';
COMMENT ON COLUMN orders.filled_quantity IS '누적 체결 수량';
COMMENT ON COLUMN orders.canceled_quantity IS '취소 수량';
COMMENT ON COLUMN orders.remaining_quantity IS '미체결 잔여 수량';
COMMENT ON COLUMN orders.reserved_asset IS '주문 예약 자산. 매수는 결제 자산, 매도는 판매 자산';
COMMENT ON COLUMN orders.reserved_amount IS '해당 주문의 현재 예약 자산량';
COMMENT ON COLUMN orders.priority_sequence IS '주문 접수 우선순위. Java에서 생성 명령 순번 사용';
COMMENT ON COLUMN orders.status IS '현재 상태. 허용값은 SQL CHECK 참조';
COMMENT ON COLUMN orders.created_at IS '최초 생성 시각 UTC';
COMMENT ON COLUMN orders.updated_at IS 'Java 저장 코드에서 갱신하는 최종 변경 시각';
COMMENT ON COLUMN trades.recorded_at IS '명령에서 고정한 UTC 기준 시각 및 파티션 키. 커밋 완료 시각은 아님';
COMMENT ON COLUMN trades.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN trades.command_id IS '확정 명령 ID';
COMMENT ON COLUMN trades.match_index IS '명령 내 체결 순번';
COMMENT ON COLUMN trades.market_id IS '거래쌍 ID';
COMMENT ON COLUMN trades.buyer_order_id IS '매수 주문 ID. BUY 방향은 Java에서 검증';
COMMENT ON COLUMN trades.seller_order_id IS '매도 주문 ID. SELL 방향은 Java에서 검증';
COMMENT ON COLUMN trades.maker_side IS '주문장에 먼저 있던 주문의 방향';
COMMENT ON COLUMN trades.price IS '체결 가격';
COMMENT ON COLUMN trades.quantity IS '체결 수량';
COMMENT ON COLUMN trades.quote_amount IS '가격과 수량을 곱한 정확한 대금';
COMMENT ON COLUMN trades.buyer_fee IS '매수자 결제 자산 수수료';
COMMENT ON COLUMN trades.seller_fee IS '매도자 결제 자산 수수료';
COMMENT ON COLUMN account_trades.recorded_at IS '명령에서 고정한 UTC 기준 시각 및 파티션 키. 커밋 완료 시각은 아님';
COMMENT ON COLUMN account_trades.trade_id IS '체결 ID. 외래 키에는 기준 시각을 함께 사용';
COMMENT ON COLUMN account_trades.account_id IS '자산 계정 ID';
COMMENT ON COLUMN account_trades.side IS 'BUY 또는 SELL';
COMMENT ON COLUMN ledger_transactions.recorded_at IS '명령에서 고정한 UTC 기준 시각 및 파티션 키. 커밋 완료 시각은 아님';
COMMENT ON COLUMN ledger_transactions.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN ledger_transactions.command_id IS '확정 명령 ID';
COMMENT ON COLUMN ledger_transactions.operation_index IS '명령 내 원장 이동 묶음 순번';
COMMENT ON COLUMN ledger_transactions.trade_id IS '체결 ID. 외래 키에는 기준 시각을 함께 사용';
COMMENT ON COLUMN ledger_transactions.order_id IS '관련 주문 ID';
COMMENT ON COLUMN ledger_transactions.type IS '업무 종류. SQL CHECK 참조';
COMMENT ON COLUMN ledger_entries.recorded_at IS '명령에서 고정한 UTC 기준 시각 및 파티션 키. 커밋 완료 시각은 아님';
COMMENT ON COLUMN ledger_entries.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN ledger_entries.ledger_transaction_id IS '원장 이동 묶음 ID';
COMMENT ON COLUMN ledger_entries.entry_index IS '원장 묶음 내 항목 순번';
COMMENT ON COLUMN ledger_entries.account_id IS '자산 계정 ID';
COMMENT ON COLUMN ledger_entries.asset_code IS '자산 코드';
COMMENT ON COLUMN ledger_entries.bucket IS 'AVAILABLE 또는 RESERVED';
COMMENT ON COLUMN ledger_entries.amount IS '부호 있는 자산 증감량. 0은 저장하지 않음';
COMMENT ON COLUMN transaction_events.recorded_at IS '명령에서 고정한 UTC 기준 시각 및 파티션 키. 커밋 완료 시각은 아님';
COMMENT ON COLUMN transaction_events.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN transaction_events.command_id IS '확정 명령 ID';
COMMENT ON COLUMN transaction_events.transaction_sequence IS '명령 내 확정 업무 이력 순번. 로그 sequence와 별개';
COMMENT ON COLUMN transaction_events.event_type IS '업무 이벤트 이름';
COMMENT ON COLUMN transaction_events.root_uuid IS '최초 요청 UUID';
COMMENT ON COLUMN transaction_events.uuid IS '현재 실행 구간 UUID';
COMMENT ON COLUMN transaction_events.parent_uuid IS '상위 실행 구간 UUID. 부모가 HTTP 로그에만 존재할 수 있어 FK 없음';
COMMENT ON COLUMN transaction_events.details IS '허용된 업무 상세. 비밀값 제외';
COMMENT ON COLUMN outbox.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN outbox.event_recorded_at IS '원인 이벤트의 파티션 기준 시각';
COMMENT ON COLUMN outbox.event_id IS '원인 업무 이벤트 ID';
COMMENT ON COLUMN outbox.destination IS '설정에서 해석하는 발송 대상 코드. 임의 URL 입력 금지';
COMMENT ON COLUMN outbox.delivery_key IS '외부 재시도 간 유지하는 중복 방지 키';
COMMENT ON COLUMN outbox.root_uuid IS '최초 요청 UUID';
COMMENT ON COLUMN outbox.parent_uuid IS '상위 실행 구간 UUID. 부모가 HTTP 로그에만 존재할 수 있어 FK 없음';
COMMENT ON COLUMN outbox.status IS '현재 상태. 허용값은 SQL CHECK 참조';
COMMENT ON COLUMN outbox.attempt_count IS '확보한 발송 시도 수';
COMMENT ON COLUMN outbox.max_attempts IS '자동 시도 상한. 수동 재시도는 서비스에서 별도 검증';
COMMENT ON COLUMN outbox.next_attempt_at IS '다음 시도가 가능한 시각';
COMMENT ON COLUMN outbox.lease_owner IS '현재 발송 실행 소유 토큰';
COMMENT ON COLUMN outbox.lease_until IS '소유권 만료 시각';
COMMENT ON COLUMN outbox.created_at IS '최초 생성 시각 UTC';
COMMENT ON COLUMN outbox.completed_at IS '종료 시각';
COMMENT ON COLUMN outbox_payloads.outbox_id IS '발송 작업 ID';
COMMENT ON COLUMN outbox_payloads.body IS '발송 본문. 인증 비밀은 별도 설정에서 제공';
COMMENT ON COLUMN outbox_attempts.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN outbox_attempts.outbox_id IS '발송 작업 ID';
COMMENT ON COLUMN outbox_attempts.attempt_number IS '작업 내 시도 순번';
COMMENT ON COLUMN outbox_attempts.uuid IS '현재 실행 구간 UUID';
COMMENT ON COLUMN outbox_attempts.root_uuid IS '최초 요청 UUID';
COMMENT ON COLUMN outbox_attempts.parent_uuid IS '상위 실행 구간 UUID. 부모가 HTTP 로그에만 존재할 수 있어 FK 없음';
COMMENT ON COLUMN outbox_attempts.started_at IS '실행 시작 시각';
COMMENT ON COLUMN outbox_attempts.completed_at IS '종료 시각';
COMMENT ON COLUMN outbox_attempts.outcome IS '실행 결과 또는 RUNNING';
COMMENT ON COLUMN outbox_attempts.http_status IS '외부 HTTP 응답 코드. 응답 없으면 NULL';
COMMENT ON COLUMN outbox_attempts.error_code IS '안전한 오류 분류 코드';
COMMENT ON COLUMN admins.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN admins.principal_id IS '인증 실행 주체 ID';
COMMENT ON COLUMN admins.display_name IS '관리자 표시 이름';
COMMENT ON COLUMN admins.enabled IS '활성 여부';
COMMENT ON COLUMN admins.created_at IS '최초 생성 시각 UTC';
COMMENT ON COLUMN admin_roles.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN admin_roles.code IS '고유 코드';
COMMENT ON COLUMN admin_roles.name IS '이름 또는 처리기 식별자';
COMMENT ON COLUMN admin_permissions.code IS '고유 코드';
COMMENT ON COLUMN admin_permissions.description IS '기능 권한 설명';
COMMENT ON COLUMN admin_role_members.admin_id IS '관리자 ID. 인증 전 실패는 NULL 허용';
COMMENT ON COLUMN admin_role_members.role_id IS '역할 ID';
COMMENT ON COLUMN admin_role_permissions.role_id IS '역할 ID';
COMMENT ON COLUMN admin_role_permissions.permission_code IS '기능 권한 코드';
COMMENT ON COLUMN admin_audit_logs.occurred_at IS '감사 발생 시각 UTC 및 파티션 키';
COMMENT ON COLUMN admin_audit_logs.id IS '행 식별자. 파티션 테이블에서는 기준 시각과 복합 PK';
COMMENT ON COLUMN admin_audit_logs.admin_id IS '관리자 ID. 인증 전 실패는 NULL 허용';
COMMENT ON COLUMN admin_audit_logs.command_id IS '확정 명령 ID';
COMMENT ON COLUMN admin_audit_logs.action IS '관리자 작업 코드';
COMMENT ON COLUMN admin_audit_logs.target_type IS '작업 대상 종류';
COMMENT ON COLUMN admin_audit_logs.target_id IS '작업 대상 식별자';
COMMENT ON COLUMN admin_audit_logs.reason IS '조치 사유. 변경 작업의 필수 여부는 Java에서 검사';
COMMENT ON COLUMN admin_audit_logs.outcome IS '실행 결과 또는 RUNNING';
COMMENT ON COLUMN admin_audit_logs.before_values IS '허용된 변경 전 값';
COMMENT ON COLUMN admin_audit_logs.after_values IS '허용된 변경 후 값';
COMMENT ON COLUMN admin_audit_logs.error_code IS '안전한 오류 분류 코드';
COMMENT ON COLUMN admin_audit_logs.root_uuid IS '최초 요청 UUID';
COMMENT ON COLUMN admin_audit_logs.uuid IS '현재 실행 구간 UUID';
COMMENT ON COLUMN admin_audit_logs.parent_uuid IS '상위 실행 구간 UUID. 부모가 HTTP 로그에만 존재할 수 있어 FK 없음';
COMMENT ON COLUMN admin_audit_logs.client_ip IS '신뢰된 프록시 정책으로 확인한 접속 IP';
COMMENT ON COLUMN market_daily_stats.day_utc IS 'UTC 집계 기준 일자';
COMMENT ON COLUMN market_daily_stats.market_id IS '거래쌍 ID';
COMMENT ON COLUMN market_daily_stats.trade_count IS '체결 건수';
COMMENT ON COLUMN market_daily_stats.base_volume IS '기준 자산 거래량 합';
COMMENT ON COLUMN market_daily_stats.quote_volume IS '결제 자산 거래 대금 합';
COMMENT ON COLUMN market_daily_stats.fee_total IS '결제 자산 양측 수수료 합';
COMMENT ON COLUMN market_daily_stats.updated_at IS 'Java 저장 코드에서 갱신하는 최종 변경 시각';
COMMENT ON COLUMN projection_checkpoints.name IS '이름 또는 처리기 식별자';
COMMENT ON COLUMN projection_checkpoints.last_command_sequence IS '마지막으로 확정 처리한 명령 순번';
COMMENT ON COLUMN projection_checkpoints.updated_at IS 'Java 저장 코드에서 갱신하는 최종 변경 시각';
