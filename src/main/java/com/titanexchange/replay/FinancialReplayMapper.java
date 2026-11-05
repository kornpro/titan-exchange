package com.titanexchange.replay;

import java.math.BigDecimal;
import java.util.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface FinancialReplayMapper {
  record Snapshot(long sequence, String body, String checksum) {}

  @Select("SELECT sequence,body,checksum FROM exchange.financial_replay_snapshot WHERE id=1")
  Snapshot snapshot();

  @Select("SELECT last_command_sequence FROM exchange.engine_state WHERE id=1")
  long sequence();

  @Select("SELECT last_command_sequence FROM exchange.engine_state WHERE id=1 FOR UPDATE")
  long lockSequence();

  @Select("SELECT pg_try_advisory_xact_lock(71002,1)")
  boolean acquireMaintenance();

  @Select(
      """
      SELECT jsonb_build_object(
      'balances',(SELECT COALESCE(jsonb_agg(to_jsonb(b)),'[]'::jsonb) FROM
        (SELECT account_id,account_kind,asset_code,available,reserved FROM exchange.balances ORDER BY account_id,asset_code LIMIT 1001) b),
      'orders',(SELECT COALESCE(jsonb_agg(to_jsonb(o)),'[]'::jsonb) FROM
        (SELECT * FROM exchange.orders ORDER BY id LIMIT 1001) o),
      'withdrawals',(SELECT COALESCE(jsonb_agg(to_jsonb(w)),'[]'::jsonb) FROM
        (SELECT * FROM exchange.withdrawals ORDER BY id LIMIT 1001) w),
      'responses',(SELECT COALESCE(jsonb_agg(jsonb_build_object('command',to_jsonb(c),'response',r.response_body)),'[]'::jsonb)
        FROM (SELECT * FROM exchange.commands ORDER BY command_sequence LIMIT 1001) c
        LEFT JOIN exchange.command_results r ON r.command_id=c.id)
      )::text
      """)
  String current();

  @Insert(
      "INSERT INTO exchange.financial_replay_snapshot(id,sequence,body,checksum,admin_id,reason)"
          + " VALUES(1,#{sequence},#{body},#{checksum},#{admin},#{reason})")
  void initialize(
      @Param("sequence") long sequence,
      @Param("body") String body,
      @Param("checksum") String checksum,
      @Param("admin") UUID admin,
      @Param("reason") String reason);

  @Select(
      "SELECT sequence,body,checksum FROM exchange.financial_replay_journal WHERE"
          + " sequence=#{sequence}")
  Snapshot journal(long sequence);

  @Select("SELECT body FROM exchange.financial_replay_commands WHERE sequence=#{sequence}")
  String command(long sequence);

  @Select("SELECT kind FROM exchange.accounts WHERE id=#{id}")
  String accountKind(@Param("id") UUID id);

  @Insert(
      "INSERT INTO exchange.balances(account_id,account_kind,asset_code,available,reserved)"
          + " VALUES(#{account},#{kind},#{asset},#{available},#{reserved}) ON"
          + " CONFLICT(account_id,asset_code) DO UPDATE SET"
          + " available=EXCLUDED.available,reserved=EXCLUDED.reserved,updated_at=CURRENT_TIMESTAMP")
  void restoreBalance(
      @Param("account") UUID account,
      @Param("kind") String kind,
      @Param("asset") String asset,
      @Param("available") BigDecimal available,
      @Param("reserved") BigDecimal reserved);

  @Insert(
      "INSERT INTO exchange.command_results(command_id,response_body)"
          + " VALUES(#{command},CAST(#{body} AS jsonb)) ON CONFLICT(command_id) DO UPDATE SET"
          + " response_body=EXCLUDED.response_body")
  void restoreResponse(@Param("command") UUID command, @Param("body") String body);

  record Restoration(
      long id, long sequence, String reason, int repairedBalances, int repairedResponses) {}

  @Select(
      "SELECT id,sequence,reason,repaired_balances,repaired_responses FROM"
          + " exchange.financial_replay_restorations WHERE admin_id=#{admin} AND"
          + " request_id=#{request}")
  Restoration previous(@Param("admin") UUID admin, @Param("request") UUID request);

  @Insert(
      "INSERT INTO"
          + " exchange.financial_replay_restorations(admin_id,request_id,sequence,reason,before_body,repaired_balances,repaired_responses,root_uuid,uuid)"
          + " VALUES(#{admin},#{request},#{sequence},#{reason},#{before},#{balances},#{responses},#{root},#{uuid})")
  void audit(
      @Param("admin") UUID admin,
      @Param("request") UUID request,
      @Param("sequence") long sequence,
      @Param("reason") String reason,
      @Param("before") String before,
      @Param("balances") int balances,
      @Param("responses") int responses,
      @Param("root") UUID root,
      @Param("uuid") UUID uuid);

  @Select(
      "SELECT id,sequence,reason,repaired_balances,repaired_responses FROM"
          + " exchange.financial_replay_restorations ORDER BY id DESC LIMIT 20")
  List<Restoration> history();
}
