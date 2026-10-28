package com.titanexchange.withdrawal;

/** RBTC는 regtest 전용 자산입니다. 지원하지 않는 경로는 모의 지갑으로 보내지 않습니다. */
public class NetworkWallet implements WalletGateway {
  private final WalletGateway simulator;
  private final WalletGateway bitcoin;

  public NetworkWallet(WalletGateway simulator, WalletGateway bitcoin) {
    this.simulator = simulator;
    this.bitcoin = bitcoin;
  }

  private WalletGateway gateway(WithdrawalTransferMapper.Row row) {
    WalletGateway target = "RBTC".equals(row.asset()) ? bitcoin : simulator;
    if (target == null) throw new IllegalStateException("WITHDRAWAL_NETWORK_DISABLED");
    return target;
  }

  @Override
  public Result send(WithdrawalTransferMapper.Row row) {
    return gateway(row).send(row);
  }

  @Override
  public Result lookup(WithdrawalTransferMapper.Row row) {
    return gateway(row).lookup(row);
  }
}
