-- 성공한 활성 주문 취소의 입력. 잔고 복구용 기록은 아닙니다.
CREATE TABLE exchange.matching_replay_cancellations (
    sequence bigint PRIMARY KEY,
    command_id uuid NOT NULL UNIQUE REFERENCES exchange.commands(id),
    format_version integer NOT NULL DEFAULT 1 CHECK(format_version=1),
    body text NOT NULL,
    checksum text NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
