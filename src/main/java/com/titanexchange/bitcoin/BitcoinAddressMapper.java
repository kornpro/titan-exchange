package com.titanexchange.bitcoin;

import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BitcoinAddressMapper {
  @Select(
      """
      SELECT a.id::text FROM exchange.accounts a JOIN exchange.principals p ON p.id=a.principal_id
      WHERE p.id=#{actor} AND p.enabled AND p.kind='CUSTOMER'
        AND a.kind='CUSTOMER' AND a.status='ACTIVE' FOR UPDATE OF a,p
      """)
  String lockAccount(@Param("actor") UUID actor);

  @Select(
      """
      SELECT EXISTS(SELECT 1 FROM exchange.transfer_networks n, exchange.assets s
      WHERE n.code='BITCOIN_REGTEST' AND n.enabled AND s.code='RBTC' AND s.enabled)
      """)
  boolean enabled();

  record Address(String asset, String network, String address, boolean enabled) {}

  @Select(
      """
      SELECT asset_code AS asset,network_code AS network,address,enabled
      FROM exchange.deposit_addresses
      WHERE account_id=#{account} AND asset_code='RBTC' AND network_code='BITCOIN_REGTEST'
      """)
  Address find(@Param("account") UUID account);

  @Insert(
      """
      INSERT INTO exchange.deposit_addresses(id,account_id,asset_code,network_code,address,memo)
      VALUES(gen_random_uuid(),#{account},'RBTC','BITCOIN_REGTEST',#{address},'')
      """)
  void insert(@Param("account") UUID account, @Param("address") String address);
}
