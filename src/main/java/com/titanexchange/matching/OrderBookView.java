package com.titanexchange.matching;

import java.util.UUID;

/** 계산기가 읽는 네 가지 정보. 테스트 스냅샷과 실제 가격 인덱스가 함께 구현합니다. */
public interface OrderBookView {
  MarketRules rules();

  Iterable<LimitOrder> oppositeOrders(Side incomingSide);

  boolean containsOrder(UUID orderId);

  long latestPrioritySequence();
}
