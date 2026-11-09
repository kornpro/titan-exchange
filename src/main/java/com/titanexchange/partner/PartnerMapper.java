package com.titanexchange.partner;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

@Mapper
public interface PartnerMapper {
  record Credential(
      String partnerId,
      String actorId,
      String hash,
      boolean canRead,
      boolean canWrite,
      boolean canSettle,
      boolean canRamp,
      int limit) {}

  record Partner(
      String id,
      String code,
      String principalId,
      boolean enabled,
      int limit,
      String callbackUrl,
      String callbackKeyId) {}

  record Callback(
      String commandId,
      String partnerId,
      String body,
      String rootUuid,
      String parentUuid,
      int attempts,
      String url,
      String keyId) {}

  @Select(
      """
      SELECT p.id::text AS partnerId,p.principal_id::text AS actorId,k.token_hash AS hash,
             k.can_read AS canRead,k.can_write AS canWrite,k.can_settle AS canSettle,k.can_ramp AS canRamp,p.requests_per_minute AS limit
      FROM exchange.partner_keys k JOIN exchange.partners p ON p.id=k.partner_id
      JOIN exchange.principals actor ON actor.id=p.principal_id
      WHERE k.id=#{id} AND k.revoked_at IS NULL AND k.valid_until>CURRENT_TIMESTAMP
        AND p.enabled AND actor.enabled
      """)
  Credential credential(@Param("id") UUID id);

  @Select(
      value =
          """
          INSERT INTO exchange.partner_rate_limits(partner_id,window_start,request_count)
          VALUES(#{id},date_trunc('minute',CURRENT_TIMESTAMP),1)
          ON CONFLICT(partner_id) DO UPDATE
          SET window_start=EXCLUDED.window_start,
              request_count=CASE WHEN partner_rate_limits.window_start=EXCLUDED.window_start
                                 THEN partner_rate_limits.request_count+1 ELSE 1 END
          WHERE partner_rate_limits.window_start<>EXCLUDED.window_start OR partner_rate_limits.request_count<#{limit}
          RETURNING request_count
          """,
      affectData = true)
  Integer consume(@Param("id") UUID id, @Param("limit") int limit);

  @Select(
      """
      SELECT id::text,code,principal_id::text AS principalId,enabled,requests_per_minute AS limit,
             callback_url AS callbackUrl,callback_key_id AS callbackKeyId
      FROM exchange.partners WHERE (#{after,jdbcType=OTHER}::uuid IS NULL OR id>#{after})
      ORDER BY id LIMIT #{size}
      """)
  List<Partner> list(@Param("after") UUID after, @Param("size") int size);

  @Select("SELECT principal_id::text FROM exchange.partners WHERE id=#{id} FOR UPDATE")
  String lockPartner(@Param("id") UUID id);

  @Insert(
      """
      INSERT INTO exchange.principals(id,kind,issuer,subject)
      VALUES(#{actor},'CUSTOMER','urn:titan:partner',#{code})
      """)
  void principal(@Param("actor") UUID actor, @Param("code") String code);

  @Insert(
      """
      INSERT INTO exchange.accounts(id,principal_id,kind,status)
      VALUES(#{account},#{actor},'CUSTOMER','ACTIVE')
      """)
  void account(@Param("account") UUID account, @Param("actor") UUID actor);

  @Insert(
      """
      INSERT INTO exchange.partners(id,code,principal_id,requests_per_minute,callback_url,callback_key_id)
      VALUES(#{id},#{code},#{actor},#{limit},#{url},#{key})
      """)
  void insertPartner(
      @Param("id") UUID id,
      @Param("code") String code,
      @Param("actor") UUID actor,
      @Param("limit") int limit,
      @Param("url") String url,
      @Param("key") String key);

  @Insert(
      """
      INSERT INTO exchange.partner_keys(id,partner_id,token_hash,can_read,can_write,valid_until)
      VALUES(#{id},#{partner},#{hash},#{read},#{write},#{until})
      """)
  void insertKey(
      @Param("id") UUID id,
      @Param("partner") UUID partner,
      @Param("hash") String hash,
      @Param("read") boolean read,
      @Param("write") boolean write,
      @Param("until") Instant until);

  @Update("UPDATE exchange.partner_keys SET can_ramp=#{enabled} WHERE id=#{id}")
  void rampScope(@Param("id") UUID id, @Param("enabled") boolean enabled);

  @Select(
      "SELECT EXISTS(SELECT 1 FROM exchange.admin_role_members m JOIN"
          + " exchange.admin_role_permissions p ON p.role_id=m.role_id WHERE m.admin_id=#{id} AND"
          + " p.permission_code='RAMP_MANAGE')")
  boolean canIssueRamp(@Param("id") UUID id);

  @Update("UPDATE exchange.partner_keys SET can_settle=#{enabled} WHERE id=#{id}")
  void settlementScope(@Param("id") UUID id, @Param("enabled") boolean enabled);

  @Select(
      """
      SELECT EXISTS(SELECT 1 FROM exchange.admin_role_members m JOIN exchange.admin_role_permissions p
        ON p.role_id=m.role_id WHERE m.admin_id=#{id} AND p.permission_code='SETTLEMENT_MANAGE')
      """)
  boolean canIssueSettlement(@Param("id") UUID id);

  @Update(
      "UPDATE exchange.partner_keys SET revoked_at=CURRENT_TIMESTAMP WHERE id=#{key} AND"
          + " partner_id=#{partner}")
  int revoke(@Param("partner") UUID partner, @Param("key") UUID key);

  @Update("UPDATE exchange.partners SET enabled=#{enabled} WHERE id=#{id}")
  void enabled(@Param("id") UUID id, @Param("enabled") boolean enabled);

  @Update("UPDATE exchange.principals SET enabled=#{enabled} WHERE id=#{id}")
  void actorEnabled(@Param("id") UUID id, @Param("enabled") boolean enabled);

  @Update("UPDATE exchange.partners SET callback_key_id=#{key} WHERE id=#{id}")
  void callbackKey(@Param("id") UUID id, @Param("key") String key);

  @Insert(
      "INSERT INTO exchange.partner_audit(partner_id,admin_id,action,reason)"
          + " VALUES(#{id},#{admin},#{action},#{reason})")
  void audit(
      @Param("id") UUID id,
      @Param("admin") UUID admin,
      @Param("action") String action,
      @Param("reason") String reason);

  @Select(
      """
      SELECT c.command_id::text AS commandId,c.partner_id::text AS partnerId,c.body,c.root_uuid::text AS rootUuid,
             c.parent_uuid::text AS parentUuid,c.attempts,p.callback_url AS url,p.callback_key_id AS keyId
      FROM exchange.partner_callbacks c JOIN exchange.partners p ON p.id=c.partner_id
      WHERE p.enabled AND c.attempts<8 AND
        ((c.status IN ('READY','RETRY') AND c.next_attempt_at<=CURRENT_TIMESTAMP)
         OR (c.status='PROCESSING' AND c.lease_until<CURRENT_TIMESTAMP))
      ORDER BY c.next_attempt_at,c.command_id LIMIT 1 FOR UPDATE OF c SKIP LOCKED
      """)
  Callback ready();

  @Update(
      """
      UPDATE exchange.partner_callbacks SET status='PROCESSING',owner=#{owner},attempts=attempts+1,
      lease_until=CURRENT_TIMESTAMP+INTERVAL '30 seconds',updated_at=CURRENT_TIMESTAMP WHERE command_id=#{id}
      """)
  void claim(@Param("id") UUID id, @Param("owner") UUID owner);

  @Update(
      """
      UPDATE exchange.partner_callbacks SET status=#{status},owner=NULL,lease_until=NULL,
      last_http_status=#{http,jdbcType=INTEGER},next_attempt_at=CURRENT_TIMESTAMP+make_interval(secs=>#{delay}),
      updated_at=CURRENT_TIMESTAMP
      WHERE command_id=#{id} AND owner=#{owner} AND status='PROCESSING' AND lease_until>CURRENT_TIMESTAMP
      """)
  int finish(
      @Param("id") UUID id,
      @Param("owner") UUID owner,
      @Param("status") String status,
      @Param("http") Integer http,
      @Param("delay") int delay);

  @Update(
      """
      WITH expired AS (
        UPDATE exchange.partner_callbacks SET status='FAILED',owner=NULL,lease_until=NULL,updated_at=CURRENT_TIMESTAMP
        WHERE command_id=(SELECT command_id FROM exchange.partner_callbacks WHERE status='PROCESSING'
          AND attempts>=8 AND lease_until<CURRENT_TIMESTAMP LIMIT 1 FOR UPDATE SKIP LOCKED)
        RETURNING command_id
      )
      UPDATE exchange.partner_callback_attempts SET outcome='UNKNOWN',finished_at=CURRENT_TIMESTAMP
      WHERE command_id IN (SELECT command_id FROM expired) AND finished_at IS NULL
      """)
  int expireExhausted();

  @Update(
      """
      UPDATE exchange.partner_callbacks SET status='RETRY',attempts=0,next_attempt_at=CURRENT_TIMESTAMP
      WHERE partner_id=#{partner} AND command_id=#{command} AND status='FAILED'
      """)
  int retry(@Param("partner") UUID partner, @Param("command") UUID command);

  @Select(
      """
      SELECT jsonb_build_object('eventId',command_id,'status',status,'attempts',attempts,
       'httpStatus',last_http_status,'updatedAt',updated_at)::text FROM exchange.partner_callbacks
      WHERE partner_id=#{partner} AND command_id=#{command}
      """)
  String delivery(@Param("partner") UUID partner, @Param("command") UUID command);

  @Select(
      """
      SELECT EXISTS(SELECT 1 FROM exchange.admins a JOIN exchange.principals p ON p.id=a.principal_id
      JOIN exchange.admin_role_members rm ON rm.admin_id=a.id
      JOIN exchange.admin_role_permissions rp ON rp.role_id=rm.role_id
      WHERE a.id=#{id} AND a.enabled AND p.enabled AND rp.permission_code='PARTNER_MANAGE')
      """)
  boolean canManage(@Param("id") UUID id);

  @Update(
      """
      UPDATE exchange.partner_callback_attempts a SET outcome='UNKNOWN',finished_at=CURRENT_TIMESTAMP
      FROM exchange.partner_callbacks c WHERE a.command_id=c.command_id AND a.finished_at IS NULL
      AND c.lease_until<CURRENT_TIMESTAMP AND c.command_id=#{id}
      """)
  void abandon(@Param("id") UUID id);

  @Insert(
      """
      INSERT INTO exchange.partner_callback_attempts(command_id,attempt,execution_uuid)
      VALUES(#{id},#{attempt},#{uuid})
      """)
  void attempt(@Param("id") UUID id, @Param("attempt") int attempt, @Param("uuid") UUID uuid);

  @Update(
      """
      UPDATE exchange.partner_callback_attempts SET outcome=#{outcome},http_status=#{http,jdbcType=INTEGER},
      finished_at=CURRENT_TIMESTAMP WHERE execution_uuid=#{uuid} AND finished_at IS NULL
      """)
  void finishAttempt(
      @Param("uuid") UUID uuid, @Param("outcome") String outcome, @Param("http") Integer http);
}
