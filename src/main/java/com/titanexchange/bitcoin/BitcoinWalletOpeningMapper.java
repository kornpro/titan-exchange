package com.titanexchange.bitcoin;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface BitcoinWalletOpeningMapper {
  void lock();

  boolean canWrite(@Param("adminId") String adminId);

  boolean validAccount(@Param("account") String account);

  BitcoinWalletOpening current(@Param("wallet") String wallet, @Param("account") String account);

  BitcoinWalletOpening request(
      @Param("adminId") String adminId, @Param("requestId") String requestId);

  void insert(BitcoinWalletOpening opening);

  List<BitcoinWalletOpening> history(
      @Param("wallet") String wallet,
      @Param("account") String account,
      @Param("before") Long before);
}
