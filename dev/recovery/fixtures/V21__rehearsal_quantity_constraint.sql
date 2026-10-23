-- 격리 부정 시험 전용. 기존 0.4/1 주문은 허용하지만 이후 0.2 주문은 거절합니다.
ALTER TABLE exchange.orders ADD CONSTRAINT rehearsal_min_quantity
    CHECK (original_quantity >= 0.4);
