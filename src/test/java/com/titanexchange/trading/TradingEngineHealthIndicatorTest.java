package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

class TradingEngineHealthIndicatorTest {
  @Test
  void onlyRunningEngineIsReadyWithoutLeakingDetails() {
    var engine = mock(TradingEngine.class);
    var indicator = new TradingEngineHealthIndicator(engine);
    for (var state : TradingEngine.State.values()) {
      when(engine.state()).thenReturn(state);
      var health = indicator.health();
      assertThat(health.getStatus())
          .isEqualTo(state == TradingEngine.State.RUNNING ? Status.UP : Status.OUT_OF_SERVICE);
      assertThat(health.getDetails()).isEmpty();
    }
    verify(engine, times(TradingEngine.State.values().length)).state();
    // health 검사는 큐·거래 데이터·DB를 직접 읽거나 엔진을 시작하지 않습니다.
    verifyNoMoreInteractions(engine);
  }
}
