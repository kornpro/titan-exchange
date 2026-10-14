package com.titanexchange.reconciliation;

import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class BalanceOverviewTest {
  @Test
  void thresholdIsInclusiveAndDoesNotTreatCompletedOrMissingRunsAsStalled() {
    var time = Instant.parse("2026-10-14T00:00:00Z");
    var row = new BalanceOverview.Row("id", time.minusSeconds(86400), null, time, 1, 0, 0);
    assertThat(new BalanceOverview(time.plusSeconds(299), row, null, 300, true).stalled())
        .isFalse();
    assertThat(new BalanceOverview(time.plusSeconds(300), row, null, 300, true).stalled()).isTrue();
    assertThat(new BalanceOverview(time.plusSeconds(300), null, row, 300, true).stalled())
        .isFalse();
    assertThat(new BalanceOverview(time, null, null, 300, false).stalled()).isFalse();
  }
}
