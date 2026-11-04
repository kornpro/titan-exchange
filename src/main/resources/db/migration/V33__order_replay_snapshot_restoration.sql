-- 복구는 같은 순번으로도 가능하므로 일반 교체 이력과 분리합니다.
CREATE TABLE exchange.order_replay_snapshot_restorations (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    admin_id uuid NOT NULL REFERENCES exchange.admins(id),
    request_id uuid NOT NULL,
    source_sequence bigint NOT NULL CHECK(source_sequence>=0),
    previous_sequence bigint NOT NULL,
    previous_body text NOT NULL,
    previous_checksum text NOT NULL,
    restored_sequence bigint NOT NULL CHECK(restored_sequence>=0),
    restored_checksum text NOT NULL,
    reason varchar(500) NOT NULL CHECK(length(btrim(reason))>0),
    root_uuid uuid NOT NULL,
    uuid uuid NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(admin_id,request_id)
);
