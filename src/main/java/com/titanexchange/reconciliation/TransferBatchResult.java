package com.titanexchange.reconciliation;

import com.titanexchange.common.JsonSupport;
import java.time.Instant;
import tools.jackson.databind.json.JsonMapper;

public record TransferBatchResult(
    String batchId,
    String transferId,
    Instant targetCreatedAt,
    String outcome,
    Instant checkedAt,
    String report,
    String errorCode,
    String uuid) {
  private static final JsonMapper JSON = JsonSupport.mapper();

  public TransferCheck result() {
    return report == null ? null : JSON.readValue(report, TransferCheck.class);
  }
}
