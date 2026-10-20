-- 확인·조치 기록은 추가만 제공합니다. 원래 점검 결과와 자금은 변경하지 않습니다.
CREATE TABLE exchange.transfer_result_notes (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 admin_id uuid NOT NULL REFERENCES exchange.admins(id),
 request_id uuid NOT NULL,
 batch_id uuid NOT NULL,
 transfer_id uuid NOT NULL,
 kind varchar(20) NOT NULL CHECK (kind IN ('ACKNOWLEDGED','ACTION_NOTE')),
 memo varchar(2000) NOT NULL CHECK (length(btrim(memo))>0),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 root_uuid uuid NOT NULL,
 uuid uuid NOT NULL,
 UNIQUE(admin_id,request_id),
 FOREIGN KEY(batch_id,transfer_id) REFERENCES exchange.transfer_check_results(batch_id,transfer_id)
);
CREATE INDEX idx_transfer_result_notes_history ON exchange.transfer_result_notes(batch_id,transfer_id,id);
