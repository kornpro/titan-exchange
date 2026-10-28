package com.titanexchange.bitcoin;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BitcoinDepositMapper {
  @Select("SELECT block_hash FROM exchange.bitcoin_scan_position WHERE id=1")
  String position();

  @Update(
      "UPDATE exchange.bitcoin_scan_position SET block_hash=#{hash},updated_at=CURRENT_TIMESTAMP"
          + " WHERE id=1")
  int advance(@Param("hash") String hash);

  @Select(
      """
      SELECT EXISTS(SELECT 1 FROM exchange.deposit_addresses
      WHERE asset_code='RBTC' AND network_code='BITCOIN_REGTEST' AND address=#{address})
      """)
  boolean registered(@Param("address") String address);

  record Pending(String transactionHash, long outputIndex) {}

  @Select(
      """
      SELECT transaction_hash AS transactionHash,event_index AS outputIndex FROM exchange.deposits
      WHERE network_code='BITCOIN_REGTEST' AND status='DETECTED'
      ORDER BY updated_at,id LIMIT 50
      """)
  List<Pending> pending();
}
