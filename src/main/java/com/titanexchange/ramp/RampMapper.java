package com.titanexchange.ramp;

import com.titanexchange.trading.TradingRows;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface RampMapper {
  record Profile(
      UUID partnerId,
      UUID accountId,
      UUID liquidityAccountId,
      String baseAsset,
      String quoteAsset,
      int baseScale,
      int quoteScale,
      BigDecimal price,
      BigDecimal fee,
      BigDecimal minimumQuote,
      BigDecimal maximumQuote,
      int quoteSeconds,
      int fundingSeconds,
      String source,
      String beneficiary) {}

  @Select(
      """
      SELECT p.id AS partner_id,a.id AS account_id,f.liquidity_account_id,m.base_asset,m.quote_asset,
      b.decimal_places AS base_scale,q.decimal_places AS quote_scale,f.price,f.fee,f.minimum_quote,f.maximum_quote,
      f.quote_seconds,f.funding_seconds,f.source,f.beneficiary
      FROM exchange.ramp_profiles f JOIN exchange.partners p ON p.id=f.partner_id
      JOIN exchange.accounts a ON a.principal_id=p.principal_id JOIN exchange.markets m ON m.id=f.market_id
      JOIN exchange.assets b ON b.code=m.base_asset JOIN exchange.assets q ON q.code=m.quote_asset
      WHERE p.principal_id=#{actor} AND f.market_id=#{market} AND p.enabled AND f.enabled AND f.approved
      AND a.status='ACTIVE' AND m.status='OPEN' AND b.enabled AND q.enabled
      """)
  @ResultMap("Profile")
  Profile profile(@Param("actor") UUID actor, @Param("market") UUID market);

  @Select("SELECT * FROM exchange.ramps WHERE id=#{id}")
  @ResultMap("RampRow")
  RampRow find(@Param("id") UUID id);

  @Select("SELECT * FROM exchange.ramps WHERE id=#{id} FOR UPDATE")
  @ResultMap("RampRow")
  RampRow lock(@Param("id") UUID id);

  @Select(
      "SELECT EXISTS(SELECT 1 FROM exchange.accounts WHERE id=#{id} AND kind='CUSTOMER' AND"
          + " status='ACTIVE')")
  boolean liquidity(@Param("id") UUID id);

  @Select("SELECT principal_id::text FROM exchange.partners WHERE id=#{id}")
  String actor(@Param("id") UUID id);

  @Select(
      "SELECT count(*) FROM (SELECT id FROM exchange.ramps WHERE partner_id=#{partner} AND (status"
          + " IN ('FUNDING','READY_TRADE','PAYOUT','REFUND','REVIEW') OR (status='QUOTED' AND"
          + " expires_at>clock_timestamp())) LIMIT #{limit}) x")
  int pending(@Param("partner") UUID partner, @Param("limit") int limit);

  @Select(
      """
      SELECT EXISTS(SELECT 1 FROM exchange.ramp_profiles f JOIN exchange.partners p ON p.id=f.partner_id
      JOIN exchange.markets m ON m.id=f.market_id JOIN exchange.assets a ON a.code=m.base_asset JOIN exchange.assets b ON b.code=m.quote_asset
      JOIN exchange.accounts c ON c.principal_id=p.principal_id
      WHERE f.partner_id=#{partner} AND f.market_id=#{market} AND p.enabled AND f.enabled AND f.approved
      AND m.status='OPEN' AND a.enabled AND b.enabled AND c.status='ACTIVE')
      """)
  boolean allowed(@Param("partner") UUID partner, @Param("market") UUID market);

  @Insert(
      """
      INSERT INTO exchange.ramps(id,partner_id,account_id,market_id,liquidity_account_id,clearing_account_id,fee_account_id,
      direction,input_asset,output_asset,fee_asset,input_amount,output_amount,liquidity_amount,price,fee,source,beneficiary,
      expires_at,funding_seconds,status,last_command_id,root_uuid,parent_uuid)
      VALUES(#{id},#{p.partnerId},#{p.accountId},#{market},#{p.liquidityAccountId},#{clearing},#{feeAccount},#{direction},
      #{inputAsset},#{outputAsset},#{p.quoteAsset},#{input},#{output},#{liquidity},#{p.price},#{p.fee},#{p.source},#{p.beneficiary},
      #{expires},#{p.fundingSeconds},'QUOTED',#{c.id},#{c.rootUuid},#{c.executionUuid})
      """)
  void insert(
      @Param("id") UUID id,
      @Param("p") Profile profile,
      @Param("market") UUID market,
      @Param("clearing") UUID clearing,
      @Param("feeAccount") UUID feeAccount,
      @Param("direction") String direction,
      @Param("inputAsset") String inputAsset,
      @Param("outputAsset") String outputAsset,
      @Param("input") BigDecimal input,
      @Param("output") BigDecimal output,
      @Param("liquidity") BigDecimal liquidity,
      @Param("expires") Instant expires,
      @Param("c") TradingRows.Command command);

  @Update(
      """
      UPDATE exchange.ramps SET status=#{s.status},phase=#{s.phase},funded=#{s.funded},paid=#{s.paid},refunded=#{s.refunded},
      input_reserved=#{s.inputReserved},output_reserved=#{s.outputReserved},liquidity_reserved=#{s.liquidityReserved},
      funding_provider=#{s.fundingProvider,jdbcType=VARCHAR},transfer_provider=#{s.transferProvider,jdbcType=VARCHAR},
      funding_due_at=#{s.fundingDueAt,jdbcType=TIMESTAMP},funded_at=#{s.fundedAt,jdbcType=TIMESTAMP},completed_at=#{s.completedAt,jdbcType=TIMESTAMP},
      traded=#{s.traded},attempts=#{s.attempts},check_status=#{s.checkStatus},owner=NULL,lease_until=NULL,
      next_at=clock_timestamp()+make_interval(secs=>#{delay}),last_command_id=#{command},updated_at=clock_timestamp() WHERE id=#{id}
      """)
  void update(
      @Param("id") UUID id,
      @Param("s") RampState state,
      @Param("delay") int delay,
      @Param("command") UUID command);

  @Select(
      """
      SELECT * FROM exchange.ramps WHERE (owner IS NULL OR lease_until<clock_timestamp()) AND next_at<=clock_timestamp()
      AND (status IN ('FUNDING','READY_TRADE','PAYOUT','REFUND') OR (status IN ('COMPLETED','REFUNDED','PAYOUT_REJECTED') AND check_status='PENDING'))
      ORDER BY next_at,id LIMIT 1
      """)
  @ResultMap("RampRow")
  RampRow next();

  @Select("SELECT COALESCE(lease_until>clock_timestamp(),false) FROM exchange.ramps WHERE id=#{id}")
  boolean activeLease(@Param("id") UUID id);

  @Select(
      "SELECT COALESCE(owner=#{owner} AND lease_until>clock_timestamp(),false) FROM exchange.ramps"
          + " WHERE id=#{id}")
  boolean owned(@Param("id") UUID id, @Param("owner") UUID owner);

  @Select("SELECT EXISTS(SELECT 1 FROM exchange.ramp_attempts WHERE ramp_id=#{id})")
  boolean attempted(@Param("id") UUID id);

  @Update(
      "UPDATE exchange.ramps SET owner=#{owner},lease_until=clock_timestamp()+interval '30"
          + " seconds',attempts=attempts+1,last_command_id=#{command},updated_at=clock_timestamp()"
          + " WHERE id=#{id}")
  void claim(@Param("id") UUID id, @Param("owner") UUID owner, @Param("command") UUID command);

  @Insert(
      "INSERT INTO exchange.ramp_attempts(id,ramp_id,phase,command_id)"
          + " VALUES(#{owner},#{id},#{phase},#{command})")
  void attempt(
      @Param("id") UUID id,
      @Param("phase") String phase,
      @Param("owner") UUID owner,
      @Param("command") UUID command);

  @Update(
      "UPDATE exchange.ramp_attempts SET outcome=#{outcome},finished_at=clock_timestamp() WHERE"
          + " id=#{owner} AND outcome='STARTED'")
  void finish(@Param("owner") UUID owner, @Param("outcome") String outcome);

  @Insert(
      "INSERT INTO exchange.ramp_checks(ramp_id,command_id,phase,verdict,observation)"
          + " VALUES(#{id},#{command},#{phase},#{verdict},#{body})")
  void check(
      @Param("id") UUID id,
      @Param("command") UUID command,
      @Param("phase") String phase,
      @Param("verdict") String verdict,
      @Param("body") String body);

  @Select(
      """
      SELECT EXISTS(SELECT 1 FROM exchange.admins a JOIN exchange.principals p ON p.id=a.principal_id
      JOIN exchange.admin_role_members m ON m.admin_id=a.id JOIN exchange.admin_role_permissions r ON r.role_id=m.role_id
      WHERE a.id=#{admin} AND p.id=#{actor} AND a.enabled AND p.enabled AND r.permission_code='RAMP_MANAGE')
      """)
  boolean authorized(@Param("admin") UUID admin, @Param("actor") UUID actor);

  @Select("SELECT principal_id::text FROM exchange.admins WHERE id=#{id}")
  String adminActor(@Param("id") UUID id);

  @Insert(
      "INSERT INTO exchange.ramp_audit(admin_id,partner_id,ramp_id,action,reason,details)"
          + " VALUES(#{admin},#{partner},#{id,jdbcType=OTHER},#{action},#{reason},#{details})")
  void audit(
      @Param("admin") UUID admin,
      @Param("partner") UUID partner,
      @Param("id") UUID id,
      @Param("action") String action,
      @Param("reason") String reason,
      @Param("details") String details);

  @Insert(
      """
      INSERT INTO exchange.ramp_profiles(partner_id,market_id,liquidity_account_id,price,fee,minimum_quote,maximum_quote,quote_seconds,funding_seconds,source,beneficiary,approved,enabled)
      VALUES(#{p.partner},#{p.market},#{p.liquidity},#{p.price}::numeric,#{p.fee}::numeric,#{p.minimum}::numeric,#{p.maximum}::numeric,#{p.quoteSeconds},#{p.fundingSeconds},#{p.source},#{p.beneficiary},#{p.approved},#{p.enabled})
      ON CONFLICT(partner_id,market_id) DO UPDATE SET liquidity_account_id=EXCLUDED.liquidity_account_id,price=EXCLUDED.price,fee=EXCLUDED.fee,
      minimum_quote=EXCLUDED.minimum_quote,maximum_quote=EXCLUDED.maximum_quote,quote_seconds=EXCLUDED.quote_seconds,funding_seconds=EXCLUDED.funding_seconds,
      source=EXCLUDED.source,beneficiary=EXCLUDED.beneficiary,approved=EXCLUDED.approved,enabled=EXCLUDED.enabled
      """)
  void policy(@Param("p") RampService.Policy policy);

  @Select(
      """
      SELECT (to_jsonb(r)||jsonb_build_object('expiredQuote',r.status='QUOTED' AND r.expires_at<=clock_timestamp()))::text
      FROM exchange.ramps r WHERE (#{partner,jdbcType=OTHER}::uuid IS NULL OR r.partner_id=#{partner})
      AND r.created_at>=#{from} AND r.created_at<#{to}
      AND (#{after,jdbcType=OTHER}::uuid IS NULL OR (r.created_at,r.id)>(SELECT created_at,id FROM exchange.ramps WHERE id=#{after}))
      ORDER BY r.created_at,r.id LIMIT #{size}
      """)
  List<String> list(
      @Param("partner") UUID partner,
      @Param("from") Instant from,
      @Param("to") Instant to,
      @Param("after") UUID after,
      @Param("size") int size);

  @Select(
      "SELECT to_jsonb(r)::text FROM exchange.ramps r WHERE id=#{id} AND"
          + " (#{partner,jdbcType=OTHER}::uuid IS NULL OR partner_id=#{partner})")
  String detail(@Param("id") UUID id, @Param("partner") UUID partner);

  @Select(
      "SELECT to_jsonb(c)::text FROM exchange.ramp_checks c WHERE ramp_id=#{id} AND c.id>#{after}"
          + " ORDER BY id LIMIT 51")
  List<String> checks(@Param("id") UUID id, @Param("after") long after);

  @Select(
      """
      SELECT COALESCE(SUM(e.amount),0) FROM exchange.ledger_entries e JOIN exchange.ledger_transactions t
      ON t.recorded_at=e.recorded_at AND t.id=e.ledger_transaction_id
      JOIN exchange.ramp_checks c ON c.command_id=t.command_id
      WHERE c.ramp_id=#{id} AND t.type=#{type} AND e.account_id=#{account} AND e.asset_code=#{asset}
      """)
  BigDecimal ledgerTotal(
      @Param("id") UUID id,
      @Param("type") String type,
      @Param("account") UUID account,
      @Param("asset") String asset);
}
