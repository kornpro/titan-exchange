-- 주문장을 변경하지 않는 주문 거절/닫힌 주문 재취소의 진단 기록입니다.
CREATE TABLE exchange.matching_replay_no_changes (
    sequence bigint PRIMARY KEY,
    command_id uuid NOT NULL UNIQUE REFERENCES exchange.commands(id),
    format_version integer NOT NULL DEFAULT 1 CHECK(format_version=1),
    body text NOT NULL,
    checksum text NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
