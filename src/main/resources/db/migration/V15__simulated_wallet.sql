-- 실제 거래소 원장과 FK를 연결하지 않습니다. 공급자가 접수한 뒤 앱이 재시작되어도 기록이 남습니다.
-- 교육용 모의 공급자이며 운영 지갑 저장소가 아닙니다.
CREATE SCHEMA simulated_wallet;
CREATE TABLE simulated_wallet.transfers (
    transfer_key uuid PRIMARY KEY,
    payload text NOT NULL,
    transaction_id varchar(256) NOT NULL UNIQUE,
    accepted_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
