package com.titanexchange.settlement;

import com.titanexchange.trading.TradingRows;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface SettlementMapper {
  String COLUMNS =
      """
      s.id::text,s.partner_id::text AS partnerId,s.account_id::text AS accountId,s.clearing_account_id::text AS clearingAccountId,s.fee_account_id::text AS feeAccountId,s.asset_code AS asset,
      s.amount,s.fee,s.beneficiary,s.zone_id AS zoneId,s.business_date AS businessDate,
      s.submit_before AS submitBefore,s.due_at AS dueAt,s.status,s.paid,s.charged_fee AS chargedFee,
      s.reserved_amount AS reservedAmount,s.provider_id AS providerId,s.completed_at AS completedAt,s.attempts,s.owner::text,
      s.lease_until AS leaseUntil,s.next_at AS nextAt,s.check_status AS checkStatus,
      s.root_uuid::text AS rootUuid,s.parent_uuid::text AS parentUuid,
      (p.enabled AND COALESCE(f.enabled,false)) AS canSend
      """;
  String JOINS =
      """
      FROM exchange.partner_settlements s JOIN exchange.partners p ON p.id=s.partner_id
      LEFT JOIN exchange.settlement_profiles f ON f.partner_id=p.id AND f.asset_code=s.asset_code
      """;

  record Profile(
      String partnerId,
      String accountId,
      String asset,
      String beneficiary,
      BigDecimal fee,
      BigDecimal minimum,
      BigDecimal maximum,
      String zoneId,
      LocalTime cutoff,
      int scale) {}

  @Select(
      """
      SELECT p.id::text AS partnerId,a.id::text AS accountId,f.asset_code AS asset,f.beneficiary,
        f.fee,f.minimum,f.maximum,f.zone_id AS zoneId,f.cutoff,c.decimal_places AS scale
      FROM exchange.settlement_profiles f JOIN exchange.partners p ON p.id=f.partner_id
      JOIN exchange.accounts a ON a.principal_id=p.principal_id
      JOIN exchange.assets c ON c.code=f.asset_code
      WHERE p.principal_id=#{actor} AND f.asset_code=#{asset} AND p.enabled AND f.enabled AND c.enabled
      """)
  Profile profile(@Param("actor") UUID actor, @Param("asset") String asset);

  @Select(
      "SELECT count(*) FROM (SELECT id FROM exchange.partner_settlements WHERE"
          + " partner_id=#{partner} AND reserved_amount>0 LIMIT #{limit}) pending")
  int pendingCount(@Param("partner") UUID partner, @Param("limit") int limit);

  @Select(
      "SELECT COALESCE(owner=#{owner} AND lease_until>clock_timestamp(),false) FROM"
          + " exchange.partner_settlements WHERE id=#{id}")
  boolean owned(@Param("id") UUID id, @Param("owner") UUID owner);

  @Select(
      "SELECT COALESCE(lease_until>clock_timestamp(),false) FROM exchange.partner_settlements WHERE"
          + " id=#{id}")
  boolean activeLease(@Param("id") UUID id);

  @Select("SELECT EXISTS(SELECT 1 FROM exchange.settlement_attempts WHERE settlement_id=#{id})")
  boolean everAttempted(@Param("id") UUID id);

  @Select("SELECT " + COLUMNS + JOINS + " WHERE s.id=#{id}")
  SettlementRow find(@Param("id") UUID id);

  @Select("SELECT " + COLUMNS + JOINS + " WHERE s.id=#{id} FOR UPDATE OF s")
  SettlementRow lock(@Param("id") UUID id);

  @Select(
      "SELECT "
          + COLUMNS
          + JOINS
          + """
          WHERE (s.owner IS NULL OR s.lease_until<clock_timestamp()) AND s.next_at<=clock_timestamp()
          AND (s.status IN ('APPROVED','UNKNOWN','PARTIAL')
            OR (s.status IN ('CONFIRMED','REJECTED') AND s.check_status='PENDING'))
          ORDER BY s.next_at,s.id LIMIT 1
          """)
  SettlementRow next();

  @Insert(
      """
      INSERT INTO exchange.partner_settlements(id,partner_id,account_id,clearing_account_id,fee_account_id,asset_code,request_command_id,
        last_command_id,amount,fee,beneficiary,zone_id,business_date,submit_before,due_at,status,
        reserved_amount,root_uuid,parent_uuid)
      VALUES(#{id},#{p.partnerId}::uuid,#{p.accountId}::uuid,#{clearing},#{feeAccount},#{p.asset},#{c.id},#{c.id},#{amount},#{p.fee},
        #{p.beneficiary},#{p.zoneId},#{day},#{cutoff},#{due},'REQUESTED',#{total},#{c.rootUuid},#{c.executionUuid})
      """)
  void insert(
      @Param("id") UUID id,
      @Param("p") Profile profile,
      @Param("c") TradingRows.Command command,
      @Param("clearing") UUID clearing,
      @Param("feeAccount") UUID feeAccount,
      @Param("amount") BigDecimal amount,
      @Param("total") BigDecimal total,
      @Param("day") LocalDate day,
      @Param("cutoff") Instant cutoff,
      @Param("due") Instant due);

  @Update(
      """
      UPDATE exchange.partner_settlements SET status=#{status},paid=#{paid},charged_fee=#{fee},
        reserved_amount=#{reserved},provider_id=#{provider,jdbcType=VARCHAR},completed_at=#{completed,jdbcType=TIMESTAMP},
        check_status=#{check},owner=NULL,lease_until=NULL,next_at=clock_timestamp()+make_interval(secs=>#{delay}),
        updated_at=clock_timestamp(),last_command_id=#{command} WHERE id=#{id}
      """)
  void update(
      @Param("id") UUID id,
      @Param("status") String status,
      @Param("paid") BigDecimal paid,
      @Param("fee") BigDecimal fee,
      @Param("reserved") BigDecimal reserved,
      @Param("provider") String provider,
      @Param("completed") Instant completed,
      @Param("check") String check,
      @Param("delay") int delay,
      @Param("command") UUID command);

  @Update(
      """
      UPDATE exchange.partner_settlements SET owner=#{owner},lease_until=clock_timestamp()+interval '30 seconds',
        attempts=attempts+1,last_command_id=#{command},updated_at=clock_timestamp() WHERE id=#{id}
      """)
  void claim(@Param("id") UUID id, @Param("owner") UUID owner, @Param("command") UUID command);

  @Update("UPDATE exchange.partner_settlements SET attempts=0 WHERE id=#{id}")
  void resetAttempts(@Param("id") UUID id);

  @Update(
      "UPDATE exchange.partner_settlements SET check_status='PENDING',next_at=clock_timestamp()"
          + " WHERE id=#{id}")
  void requestCheck(@Param("id") UUID id);

  @Insert(
      "INSERT INTO exchange.settlement_attempts(id,settlement_id,command_id)"
          + " VALUES(#{owner},#{id},#{command})")
  void attempt(@Param("id") UUID id, @Param("owner") UUID owner, @Param("command") UUID command);

  @Update(
      "UPDATE exchange.settlement_attempts SET outcome=#{outcome},finished_at=clock_timestamp()"
          + " WHERE id=#{owner} AND outcome='STARTED'")
  void finishAttempt(@Param("owner") UUID owner, @Param("outcome") String outcome);

  @Insert(
      "INSERT INTO exchange.settlement_checks(settlement_id,command_id,verdict,observation)"
          + " VALUES(#{id},#{command},#{verdict},#{body})")
  void check(
      @Param("id") UUID id,
      @Param("command") UUID command,
      @Param("verdict") String verdict,
      @Param("body") String body);

  @Select(
      """
      SELECT EXISTS(SELECT 1 FROM exchange.admins a JOIN exchange.principals p ON p.id=a.principal_id
      JOIN exchange.admin_role_members m ON m.admin_id=a.id
      JOIN exchange.admin_role_permissions r ON r.role_id=m.role_id
      WHERE a.id=#{admin} AND p.id=#{actor} AND a.enabled AND p.enabled AND r.permission_code='SETTLEMENT_MANAGE')
      """)
  boolean authorized(@Param("admin") UUID admin, @Param("actor") UUID actor);

  @Select("SELECT principal_id::text FROM exchange.admins WHERE id=#{id}")
  String adminActor(@Param("id") UUID id);

  @Select("SELECT principal_id::text FROM exchange.partners WHERE id=#{id}")
  String actor(@Param("id") UUID id);

  @Insert(
      """
      INSERT INTO exchange.settlement_audit(partner_id,settlement_id,admin_id,action,reason,details)
      VALUES(#{partner},#{id,jdbcType=OTHER},#{admin},#{action},#{reason},#{details})
      """)
  void audit(
      @Param("partner") UUID partner,
      @Param("id") UUID id,
      @Param("admin") UUID admin,
      @Param("action") String action,
      @Param("reason") String reason,
      @Param("details") String details);

  @Select(
      """
      SELECT (to_jsonb(s)||jsonb_build_object('overdue',s.due_at<clock_timestamp() AND s.status NOT IN ('CONFIRMED','REJECTED','CANCELED'),
        't0',CASE WHEN s.status='CONFIRMED' THEN CASE WHEN s.completed_at<s.due_at AND s.completed_at>=s.business_date::timestamp AT TIME ZONE s.zone_id THEN 'MET' ELSE 'MISSED' END ELSE 'NOT_COMPLETED' END))::text
      FROM exchange.partner_settlements s WHERE (#{partner,jdbcType=OTHER}::uuid IS NULL OR s.partner_id=#{partner})
        AND s.business_date>=#{from} AND s.business_date<#{to}
        AND (#{after,jdbcType=OTHER}::uuid IS NULL OR (s.business_date,s.id)>
          (SELECT business_date,id FROM exchange.partner_settlements WHERE id=#{after}))
      ORDER BY s.business_date,s.id LIMIT #{size}
      """)
  List<String> list(
      @Param("partner") UUID partner,
      @Param("from") LocalDate from,
      @Param("to") LocalDate to,
      @Param("after") UUID after,
      @Param("size") int size);

  @Select(
      """
      SELECT COALESCE(SUM(e.amount),0) FROM exchange.ledger_entries e
      JOIN exchange.ledger_transactions t ON t.recorded_at=e.recorded_at AND t.id=e.ledger_transaction_id
      JOIN exchange.settlement_checks c ON c.command_id=t.command_id
      WHERE c.settlement_id=#{id} AND t.type='SETTLEMENT_PAY' AND e.account_id=#{account}
      """)
  BigDecimal paidLedger(@Param("id") UUID id, @Param("account") UUID account);

  @Select(
      "SELECT r.response_body::text FROM exchange.command_results r JOIN exchange.commands c ON"
          + " c.id=r.command_id WHERE c.actor_id=#{actor} AND c.request_id=#{request} AND"
          + " c.command_type IN ('REQUEST_SETTLEMENT','DECIDE_SETTLEMENT')")
  String result(@Param("actor") UUID actor, @Param("request") String request);

  @Select(
      "SELECT to_jsonb(s)::text FROM exchange.partner_settlements s WHERE id=#{id} AND"
          + " (#{partner,jdbcType=OTHER}::uuid IS NULL OR partner_id=#{partner})")
  String detail(@Param("id") UUID id, @Param("partner") UUID partner);

  @Select(
      "SELECT to_jsonb(c)::text FROM exchange.settlement_checks c WHERE settlement_id=#{id} AND"
          + " c.id>#{after} ORDER BY c.id LIMIT 51")
  List<String> checks(@Param("id") UUID id, @Param("after") long after);

  @Insert(
      """
      INSERT INTO exchange.settlement_profiles(partner_id,asset_code,beneficiary,fee,minimum,maximum,zone_id,cutoff,enabled)
      VALUES(#{partner},#{asset},#{beneficiary},#{fee},#{min},#{max},#{zone},#{cutoff},#{enabled})
      ON CONFLICT(partner_id,asset_code) DO UPDATE SET beneficiary=EXCLUDED.beneficiary,fee=EXCLUDED.fee,
        minimum=EXCLUDED.minimum,maximum=EXCLUDED.maximum,zone_id=EXCLUDED.zone_id,cutoff=EXCLUDED.cutoff,enabled=EXCLUDED.enabled
      """)
  void configure(
      @Param("partner") UUID partner,
      @Param("asset") String asset,
      @Param("beneficiary") String beneficiary,
      @Param("fee") BigDecimal fee,
      @Param("min") BigDecimal min,
      @Param("max") BigDecimal max,
      @Param("zone") String zone,
      @Param("cutoff") LocalTime cutoff,
      @Param("enabled") boolean enabled);
}
