package com.titanexchange.settlement;

/** 외부 금융기관과의 경계. 제출 전에 항상 같은 정산 번호를 조회합니다. */
public interface SettlementGateway {
  SettlementReply lookup(SettlementRow row);

  SettlementReply submit(SettlementRow row);
}
