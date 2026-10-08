package com.titanexchange.trading;

import com.titanexchange.matching.LimitOrder;
import com.titanexchange.matching.MatchPlan;

/** 트랜잭션이 커밋된 뒤 거래 스레드가 메모리에 반영할 정보입니다. 거절/재조회는 계획이 없습니다. */
record CommittedOrder(OrderOutcome outcome, LimitOrder incoming, MatchPlan plan, long sequence) {}
