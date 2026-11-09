package com.titanexchange.trading;

import java.util.UUID;

/** 같은 큐에 접수하는 고객·관리자 명령입니다. */
public sealed interface TradingRequest
    permits RampTask,
        SettlementTask,
        PlaceOrder,
        CancelOrder,
        AdminCancelOrder,
        AdminMarketChange,
        ObserveDeposit,
        CreditDeposit,
        RequestWithdrawal,
        CancelWithdrawal,
        AdminWithdrawalDecision,
        ClaimWithdrawal,
        ReportWithdrawal,
        CollectSimulatedDeposit,
        CollectBitcoinDeposit {
  UUID actorId();

  String requestId();
}
