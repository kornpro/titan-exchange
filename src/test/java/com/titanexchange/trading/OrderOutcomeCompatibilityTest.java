package com.titanexchange.trading;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class OrderOutcomeCompatibilityTest {
  @Test
  void readsPreviouslySavedOrderResultWithoutMarketId() {
    String saved =
        """
        {"commandId":"00000000-0000-0000-0000-000000000001",
         "code":"ORDER_CANCELED","orderId":"00000000-0000-0000-0000-000000000002",
         "status":"CANCELED","filledQuantity":"0.5","canceledQuantity":"1.5","remainingQuantity":"0",
         "rootUuid":"00000000-0000-0000-0000-000000000003",
         "uuid":"00000000-0000-0000-0000-000000000004"}
        """;
    OrderOutcome result = JsonMapper.builder().build().readValue(saved, OrderOutcome.class);
    assertThat(result.marketId()).isNull();
    assertThat(result.code()).isEqualTo("ORDER_CANCELED");
    assertThat(result.orderId().toString()).isEqualTo("00000000-0000-0000-0000-000000000002");
    assertThat(result.filledQuantity()).isEqualTo("0.5");
    assertThat(result.canceledQuantity()).isEqualTo("1.5");
  }
}
