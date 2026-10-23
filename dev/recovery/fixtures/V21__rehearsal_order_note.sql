-- 격리 리허설 전용. 운영 migration 디렉터리에 복사하지 않습니다.
ALTER TABLE exchange.orders ADD COLUMN rehearsal_note TEXT;
