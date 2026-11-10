package com.titanexchange.withdrawalsecurity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface WithdrawalSecurityMapper {
  record Otp(
      String encryptedSecret,
      boolean confirmed,
      Instant expiresAt,
      Instant createdAt,
      long lastStep,
      int failures,
      Instant failureUntil) {
    @Override
    public String toString() {
      return "Otp[REDACTED]";
    }
  }

  record Address(
      String id,
      String asset,
      String network,
      String address,
      String memo,
      String label,
      Instant availableAt,
      Instant createdAt) {}

  record Event(long id, String event, String addressId, Instant createdAt) {
    public String description() {
      return switch (event) {
        case "OTP_SETUP_STARTED" -> "OTP 설정 시작";
        case "OTP_ENABLED" -> "OTP 등록 완료";
        case "OTP_VERIFIED" -> "OTP 확인 완료";
        case "OTP_REJECTED" -> "OTP 확인 실패 또는 재사용";
        case "OTP_TEMPORARILY_LOCKED" -> "OTP 반복 실패로 일시 잠금";
        case "ADDRESS_REGISTERED" -> "출금 주소 등록 · 대기 시작";
        case "ADDRESS_REVOKED" -> "출금 주소 삭제";
        case "ADDRESS_CHECK_PASSED" -> "출금 허용 주소 확인 통과";
        default -> event;
      };
    }
  }

  record Rule(String network) {}

  @Select(
      "SELECT EXISTS(SELECT 1 FROM exchange.principals p JOIN exchange.accounts a ON"
          + " a.principal_id=p.id WHERE p.id=#{actor} AND p.kind='CUSTOMER' AND p.enabled AND"
          + " a.status='ACTIVE')")
  boolean active(@Param("actor") UUID actor);

  @Select(
      "SELECT r.network_code FROM exchange.asset_transfer_rules r JOIN exchange.assets a ON"
          + " a.code=r.asset_code JOIN exchange.transfer_networks n ON n.code=r.network_code WHERE"
          + " r.asset_code=#{asset} AND r.network_code=CASE WHEN #{asset}='RBTC' THEN"
          + " 'BITCOIN_REGTEST' ELSE 'SIM' END AND a.enabled AND n.enabled ORDER BY r.version DESC"
          + " LIMIT 1")
  Rule rule(@Param("asset") String asset);

  @Insert(
      "INSERT INTO exchange.withdrawal_address_owners(actor_id) VALUES(#{actor}) ON CONFLICT DO"
          + " NOTHING")
  void ensureOwner(@Param("actor") UUID actor);

  @Select(
      "SELECT actor_id::text FROM exchange.withdrawal_address_owners WHERE actor_id=#{actor} FOR"
          + " UPDATE")
  String lockOwner(@Param("actor") UUID actor);

  @Select(
      "SELECT encrypted_secret,confirmed,expires_at,created_at,last_step,failures,failure_until"
          + " FROM exchange.customer_otp WHERE actor_id=#{actor} FOR UPDATE")
  Otp lockOtp(@Param("actor") UUID actor);

  @Select(
      "SELECT COALESCE((SELECT confirmed FROM exchange.customer_otp WHERE"
          + " actor_id=#{actor}),false)")
  boolean confirmed(@Param("actor") UUID actor);

  @Insert(
      "INSERT INTO exchange.customer_otp(actor_id,encrypted_secret,expires_at)"
          + " VALUES(#{actor},#{secret},#{expires}) ON CONFLICT(actor_id) DO UPDATE SET"
          + " encrypted_secret=EXCLUDED.encrypted_secret,expires_at=EXCLUDED.expires_at,created_at=clock_timestamp()")
  void enroll(
      @Param("actor") UUID actor,
      @Param("secret") String encrypted,
      @Param("expires") Instant expires);

  @Update(
      "UPDATE exchange.customer_otp SET"
          + " confirmed=true,last_step=#{step},failures=0,failure_until=NULL WHERE"
          + " actor_id=#{actor}")
  void accepted(@Param("actor") UUID actor, @Param("step") long step);

  @Update(
      "UPDATE exchange.customer_otp SET failures=#{failures},failure_until=#{until} WHERE"
          + " actor_id=#{actor}")
  void failed(
      @Param("actor") UUID actor, @Param("failures") int failures, @Param("until") Instant until);

  @Select(
      "SELECT count(*) FROM exchange.withdrawal_addresses WHERE actor_id=#{actor} AND revoked_at IS"
          + " NULL")
  int addressCount(@Param("actor") UUID actor);

  @Select(
      "SELECT id::text,asset,network,address,memo,label,available_at,created_at FROM"
          + " exchange.withdrawal_addresses WHERE actor_id=#{actor} AND revoked_at IS NULL ORDER BY"
          + " created_at,id LIMIT 20")
  List<Address> addresses(@Param("actor") UUID actor);

  @Insert(
      "INSERT INTO"
          + " exchange.withdrawal_addresses(id,actor_id,asset,network,address,memo,label,available_at)"
          + " VALUES(#{id},#{actor},#{asset},#{network},#{address},#{memo},#{label},#{available})")
  void add(
      @Param("id") UUID id,
      @Param("actor") UUID actor,
      @Param("asset") String asset,
      @Param("network") String network,
      @Param("address") String address,
      @Param("memo") String memo,
      @Param("label") String label,
      @Param("available") Instant available);

  @Select(
      "SELECT id::text,asset,network,address,memo,label,available_at,created_at FROM"
          + " exchange.withdrawal_addresses WHERE actor_id=#{actor} AND asset=#{asset} AND"
          + " network=#{network} AND address=#{address} AND memo=#{memo} AND revoked_at IS NULL FOR"
          + " SHARE")
  Address allowed(
      @Param("actor") UUID actor,
      @Param("asset") String asset,
      @Param("network") String network,
      @Param("address") String address,
      @Param("memo") String memo);

  @Update(
      "UPDATE exchange.withdrawal_addresses SET revoked_at=clock_timestamp() WHERE id=#{id} AND"
          + " actor_id=#{actor} AND revoked_at IS NULL")
  int revoke(@Param("actor") UUID actor, @Param("id") UUID id);

  @Insert(
      "INSERT INTO"
          + " exchange.withdrawal_security_events(actor_id,address_id,event,root_uuid,execution_uuid)"
          + " VALUES(#{actor},#{id,jdbcType=OTHER},#{event},#{root},#{uuid})")
  void event(
      @Param("actor") UUID actor,
      @Param("id") UUID id,
      @Param("event") String event,
      @Param("root") String root,
      @Param("uuid") String uuid);

  @Select(
      "SELECT id,event,address_id::text,created_at FROM exchange.withdrawal_security_events WHERE"
          + " actor_id=#{actor} AND id<#{before} ORDER BY id DESC LIMIT 101")
  List<Event> events(@Param("actor") UUID actor, @Param("before") long before);
}
