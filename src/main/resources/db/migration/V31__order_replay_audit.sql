-- 주문장 진단용 기록입니다. 거래의 최종 기준은 기존 주문·잔고·원장입니다.
CREATE TABLE exchange.order_replay_snapshot (
    id integer PRIMARY KEY CHECK(id=1),
    sequence bigint NOT NULL CHECK(sequence>=0),
    format_version integer NOT NULL DEFAULT 1 CHECK(format_version=1),
    body text NOT NULL,
    checksum text NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE exchange.order_replay_journal (
    sequence bigint PRIMARY KEY,
    command_id uuid NOT NULL UNIQUE REFERENCES exchange.commands(id),
    format_version integer NOT NULL DEFAULT 1 CHECK(format_version=1),
    body text NOT NULL,
    checksum text NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX orders_last_command_replay ON exchange.orders(last_command_id);

-- Snapshot과 변경 기록이 같은 필드를 사용하도록 한 곳에 정의합니다.
CREATE VIEW exchange.order_replay_rows AS
SELECT id, last_command_id, status, priority_sequence,
    jsonb_build_object('orderId',id,'accountId',account_id,'marketId',market_id,
        'ruleVersion',market_rule_version,'side',side,'price',limit_price,
        'originalQuantity',original_quantity,'remainingQuantity',remaining_quantity,
        'prioritySequence',priority_sequence,'status',status) AS body
FROM exchange.orders;
