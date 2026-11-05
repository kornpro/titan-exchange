-- 선택형 진단 기록. 거래의 최종 기준이나 전체 복구 Journal이 아닙니다.
CREATE TABLE exchange.matching_replay_cases (
    sequence bigint PRIMARY KEY,
    command_id uuid NOT NULL UNIQUE REFERENCES exchange.commands(id),
    format_version integer NOT NULL DEFAULT 1 CHECK(format_version=1),
    body text NOT NULL,
    checksum text NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
