package com.titanexchange.trading;

import com.titanexchange.matching.LimitOrder;
import com.titanexchange.matching.MatchPlan;

/** 커밋 후 적용할 신규 주문 계획 또는 취소 대상입니다. 재조회·거절은 둘 다 없습니다. */
record CommittedOrder(
    OrderOutcome outcome,
    LimitOrder incoming,
    MatchPlan plan,
    long sequence,
    LimitOrder canceledOrder) {
  CommittedOrder(OrderOutcome outcome, LimitOrder incoming, MatchPlan plan, long sequence) {
    this(outcome, incoming, plan, sequence, null);
  }
}
