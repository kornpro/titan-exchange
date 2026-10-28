-- 마지막으로 처리한 블록입니다. 입금 처리 후에만 전진하며 재처리는 입금 유일 키로 보호합니다.
CREATE TABLE exchange.bitcoin_scan_position (
    id integer PRIMARY KEY CHECK (id=1),
    block_hash varchar(64) NOT NULL DEFAULT '' CHECK (block_hash='' OR block_hash ~ '^[0-9a-f]{64}$'),
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO exchange.bitcoin_scan_position(id) VALUES(1);

CREATE INDEX idx_bitcoin_deposits_pending ON exchange.deposits(updated_at,id)
    WHERE network_code='BITCOIN_REGTEST' AND status='DETECTED';
