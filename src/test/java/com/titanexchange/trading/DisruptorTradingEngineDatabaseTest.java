package com.titanexchange.trading;

import org.springframework.boot.test.context.SpringBootTest;

/** 동일한 거래·종료·복구 검증을 Disruptor 전달 방식에도 적용합니다. */
@SpringBootTest(
    properties = {"titan.trading.queue-type=disruptor", "titan.trading.queue-capacity=16"})
class DisruptorTradingEngineDatabaseTest extends TradingEngineDatabaseTest {
  @Override
  String queueType() {
    return "disruptor";
  }
}
