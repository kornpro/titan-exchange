package com.titanexchange.api;

import java.time.Instant;

/** 본인 주문 ID와 본인 수수료만 반환합니다. 상대 고객 정보는 포함하지 않습니다. */
public record TradeDetail(
    String tradeId,
    String orderId,
    String market,
    String side,
    String price,
    String quantity,
    String quoteAmount,
    String fee,
    Instant recordedAt) {}
