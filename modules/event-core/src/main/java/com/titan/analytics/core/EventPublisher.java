package com.titan.analytics.core;

/** 정상 반환은 전송 확인입니다. 실패 시 같은 eventId로 재시도할 책임은 호출자에게 있습니다. */
@FunctionalInterface
public interface EventPublisher {
  void publish(AnalyticsEvent event);
}
