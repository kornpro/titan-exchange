package com.titanexchange.trading;

import java.util.UUID;

/** 같은 큐에 접수하는 두 가지 고객 명령입니다. */
public sealed interface TradingRequest permits PlaceOrder, CancelOrder {
  UUID actorId();

  String requestId();
}
