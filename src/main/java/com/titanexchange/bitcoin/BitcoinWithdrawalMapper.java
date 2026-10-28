package com.titanexchange.bitcoin;

import java.math.BigDecimal;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BitcoinWithdrawalMapper {
  @Select("SELECT pg_try_advisory_xact_lock(193765,24)")
  boolean acquire();

  @Select(
      "SELECT withdrawal_id AS withdrawalId, transfer_key AS transferKey, payload, transaction_id"
          + " AS transactionId, raw_transaction AS rawTransaction, mining_fee AS miningFee FROM"
          + " exchange.bitcoin_signed_withdrawals WHERE withdrawal_id=#{id}")
  Signed find(@Param("id") UUID id);

  // 확정 전에는 다음 서명본을 만들지 않습니다. 노드 재시작으로 UTXO 잠금이 사라져도 안전합니다.
  @Select(
      "SELECT EXISTS(SELECT 1 FROM exchange.bitcoin_signed_withdrawals s JOIN exchange.withdrawals"
          + " w ON w.id=s.withdrawal_id WHERE w.status <> 'CONFIRMED')")
  boolean hasUnsettled();

  @Select(
      "SELECT r.withdrawal_confirmations FROM exchange.withdrawals w JOIN"
          + " exchange.asset_transfer_rules r ON r.asset_code=w.asset_code AND"
          + " r.network_code=w.network_code AND r.version=w.rule_version WHERE w.id=#{id} AND"
          + " w.network_code='BITCOIN_REGTEST' AND w.asset_code='RBTC'")
  Integer requiredConfirmations(@Param("id") UUID id);

  @Insert(
      "INSERT INTO"
          + " exchange.bitcoin_signed_withdrawals(withdrawal_id,transfer_key,payload,transaction_id,raw_transaction,mining_fee)"
          + " VALUES(#{signed.withdrawalId},#{signed.transferKey},#{signed.payload},#{signed.transactionId},#{signed.rawTransaction},#{signed.miningFee})")
  void insert(@Param("signed") Signed signed);

  record Signed(
      UUID withdrawalId,
      UUID transferKey,
      String payload,
      String transactionId,
      String rawTransaction,
      BigDecimal miningFee) {
    @Override
    public String toString() {
      return "Signed[withdrawalId=" + withdrawalId + ", transactionId=" + transactionId + "]";
    }
  }
}
