-- 교체한 이전 기준점을 보관합니다. Journal은 이번 단계에서 삭제하지 않습니다.
CREATE TABLE exchange.order_replay_snapshot_history (
    sequence bigint PRIMARY KEY,
    format_version integer NOT NULL DEFAULT 1 CHECK(format_version=1),
    body text NOT NULL,
    checksum text NOT NULL,
    next_sequence bigint NOT NULL CHECK(next_sequence>sequence),
    next_checksum text NOT NULL,
    admin_id uuid NOT NULL REFERENCES exchange.admins(id),
    request_id uuid NOT NULL,
    reason varchar(500) NOT NULL CHECK(length(btrim(reason))>0),
    root_uuid uuid NOT NULL,
    uuid uuid NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(admin_id,request_id)
);
INSERT INTO exchange.admin_permissions(code,description)
VALUES('REPLAY_SNAPSHOT_WRITE','주문장 재생 검증 후 Snapshot 기준점 교체');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
SELECT id,'REPLAY_SNAPSHOT_WRITE' FROM exchange.admin_roles WHERE code IN ('OPERATOR','SUPERADMIN');
