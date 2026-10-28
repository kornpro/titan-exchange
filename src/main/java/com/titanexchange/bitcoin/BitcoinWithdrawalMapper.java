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

  // 원장 처리에서는 전파 가능한 서명 전문을 읽지 않습니다.
  @Select(
      "SELECT mining_fee AS amount,transaction_id AS transactionId,transfer_key AS"
          + " transferKey,fee_command_id AS commandId FROM exchange.bitcoin_signed_withdrawals"
          + " WHERE withdrawal_id=#{id}")
  MiningFee miningFee(@Param("id") UUID id);

  @Select(
      "SELECT EXISTS(SELECT 1 FROM exchange.accounts WHERE id=#{id} AND kind='NETWORK_FEE_EXPENSE'"
          + " AND status='ACTIVE')")
  boolean expenseAccount(@Param("id") UUID id);

  @Update(
      "UPDATE exchange.bitcoin_signed_withdrawals SET"
          + " fee_command_id=#{command},expense_account_id=#{account} WHERE withdrawal_id=#{id} AND"
          + " fee_command_id IS NULL")
  int recordFee(
      @Param("id") UUID id, @Param("command") UUID command, @Param("account") UUID account);

  record MiningFee(BigDecimal amount, String transactionId, UUID transferKey, UUID commandId) {}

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
