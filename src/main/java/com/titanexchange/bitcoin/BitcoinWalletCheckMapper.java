package com.titanexchange.bitcoin;

import java.math.BigDecimal;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

/** 한 SQL 문장의 스냅샷으로 청산 잔고·처리 위치·진행 중 업무를 읽습니다. */
@Mapper
public interface BitcoinWalletCheckMapper {
  @Select(
      """
      SELECT e.last_command_sequence AS sequence,s.block_hash AS scanBlock,
        COALESCE(b.available,0) AS clearing,
        EXISTS(SELECT 1 FROM exchange.accounts WHERE id=#{account}
          AND kind='EXTERNAL_CLEARING' AND status='ACTIVE') AS configured,
        EXISTS(SELECT 1 FROM exchange.deposits WHERE network_code='BITCOIN_REGTEST'
          AND status='DETECTED') OR
        EXISTS(SELECT 1 FROM exchange.withdrawals WHERE network_code='BITCOIN_REGTEST'
          AND status IN ('APPROVED','SENDING','UNKNOWN','BROADCAST')) AS pending,
        EXISTS(SELECT 1 FROM exchange.deposits WHERE network_code='BITCOIN_REGTEST'
          AND status IN ('HELD','REVIEW_REQUIRED')) OR COALESCE(b.reserved,0) <> 0 OR
        EXISTS(SELECT 1 FROM exchange.withdrawals w
          LEFT JOIN exchange.bitcoin_signed_withdrawals f ON f.withdrawal_id=w.id
          WHERE w.network_code='BITCOIN_REGTEST' AND w.status='CONFIRMED'
            AND (f.fee_command_id IS DISTINCT FROM w.last_command_id OR f.expense_account_id IS NULL)) AS review
      FROM exchange.engine_state e CROSS JOIN exchange.bitcoin_scan_position s
      LEFT JOIN exchange.balances b ON b.account_id=#{account} AND b.asset_code='RBTC'
      WHERE e.id=1 AND s.id=1
      """)
  @Options(timeout = 5)
  Frame read(@Param("account") UUID account);

  record Frame(
      long sequence,
      String scanBlock,
      BigDecimal clearing,
      boolean configured,
      boolean pending,
      boolean review) {}
}
