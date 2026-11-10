package com.titanexchange.compliance;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.*;

/** UUID는 문자열로 읽어 MyBatis의 암묵적 UUID 생성자 변환을 피합니다. */
@Mapper
public interface ComplianceMapper {
  record Subject(String actorId, String status, long revision, Instant validUntil) {}

  record CaseRow(
      String id,
      String actorId,
      String kind,
      String requestId,
      String fingerprint,
      String policyVersion,
      long subjectRevision,
      String asset,
      BigDecimal amount,
      String status,
      long revision,
      String maker,
      String reviewer,
      String evidence,
      Instant validUntil,
      Instant createdAt) {}

  String COLUMNS =
      "id::text,actor_id::text,kind,request_id,fingerprint,policy_version,subject_revision,asset,amount,status,revision,maker::text,reviewer::text,evidence,valid_until,created_at";

  @Insert(
      "INSERT INTO exchange.compliance_subjects(actor_id) VALUES(#{actor}) ON CONFLICT DO NOTHING")
  void ensure(@Param("actor") UUID actor);

  @Select(
      "SELECT actor_id::text,status,revision,valid_until FROM exchange.compliance_subjects WHERE"
          + " actor_id=#{actor} FOR UPDATE")
  Subject lockSubject(@Param("actor") UUID actor);

  @Select(
      "SELECT actor_id::text,status,revision,valid_until FROM exchange.compliance_subjects WHERE"
          + " actor_id=#{actor} FOR SHARE")
  Subject readSubject(@Param("actor") UUID actor);

  @Select(
      "SELECT "
          + COLUMNS
          + " FROM exchange.compliance_cases WHERE actor_id=#{actor} AND kind=#{kind} AND"
          + " request_id=#{request} AND subject_revision=#{revision}")
  CaseRow find(
      @Param("actor") UUID actor,
      @Param("kind") String kind,
      @Param("request") String request,
      @Param("revision") long revision);

  @Select("SELECT " + COLUMNS + " FROM exchange.compliance_cases WHERE id=#{id} FOR UPDATE")
  CaseRow lockCase(@Param("id") UUID id);

  @Select("SELECT " + COLUMNS + " FROM exchange.compliance_cases WHERE id=#{id} FOR SHARE")
  CaseRow readCase(@Param("id") UUID id);

  @Select("SELECT actor_id::text FROM exchange.compliance_cases WHERE id=#{id}")
  String actor(@Param("id") UUID id);

  @Select(
      "SELECT EXISTS(SELECT 1 FROM exchange.principals WHERE id=#{actor} AND kind='CUSTOMER' AND"
          + " enabled)")
  boolean customer(@Param("actor") UUID actor);

  @Select("SELECT EXISTS(SELECT 1 FROM exchange.partners WHERE principal_id=#{actor})")
  boolean business(@Param("actor") UUID actor);

  @Select(
      "SELECT count(*) FROM (SELECT 1 FROM exchange.compliance_cases WHERE actor_id=#{actor} AND"
          + " status IN ('PENDING','READY') LIMIT 1000) x")
  int pending(@Param("actor") UUID actor);

  @Select(
      "SELECT EXISTS(SELECT 1 FROM exchange.compliance_cases WHERE actor_id=#{actor} AND"
          + " kind=#{kind} AND request_id=#{request} AND fingerprint<>#{fingerprint})")
  boolean changed(
      @Param("actor") UUID actor,
      @Param("kind") String kind,
      @Param("request") String request,
      @Param("fingerprint") String fingerprint);

  @Insert(
      """
      INSERT INTO exchange.compliance_cases(id,actor_id,kind,request_id,fingerprint,policy_version,subject_revision,asset,amount)
      VALUES(#{id},#{actor},#{kind},#{request},#{fingerprint},#{policy},#{revision},#{asset},#{amount})
      """)
  void insert(
      @Param("id") UUID id,
      @Param("actor") UUID actor,
      @Param("kind") String kind,
      @Param("request") String request,
      @Param("fingerprint") String fingerprint,
      @Param("policy") String policy,
      @Param("revision") long revision,
      @Param("asset") String asset,
      @Param("amount") BigDecimal amount);

  @Update(
      "UPDATE exchange.compliance_cases SET"
          + " maker=#{admin},evidence=#{evidence},status=#{status},revision=revision+1,updated_at=clock_timestamp()"
          + " WHERE id=#{id}")
  void evidence(
      @Param("id") UUID id,
      @Param("admin") UUID admin,
      @Param("evidence") String evidence,
      @Param("status") String status);

  @Update(
      "UPDATE exchange.compliance_cases SET"
          + " reviewer=#{admin},status=#{status},valid_until=#{until},revision=revision+1,updated_at=clock_timestamp()"
          + " WHERE id=#{id}")
  void decision(
      @Param("id") UUID id,
      @Param("admin") UUID admin,
      @Param("status") String status,
      @Param("until") Instant until);

  @Update(
      "UPDATE exchange.compliance_subjects SET"
          + " status=#{status},revision=revision+1,valid_until=#{until},updated_at=clock_timestamp()"
          + " WHERE actor_id=#{actor}")
  void subject(
      @Param("actor") UUID actor, @Param("status") String status, @Param("until") Instant until);

  @Select(
      """
      SELECT EXISTS(SELECT 1 FROM exchange.admins a JOIN exchange.principals p ON p.id=a.principal_id
      JOIN exchange.admin_role_members m ON m.admin_id=a.id JOIN exchange.admin_role_permissions r ON r.role_id=m.role_id
      WHERE a.id=#{admin} AND a.enabled AND p.enabled AND r.permission_code=#{permission})
      """)
  boolean allowed(@Param("admin") UUID admin, @Param("permission") String permission);

  @Insert(
      """
      INSERT INTO exchange.compliance_audit(actor_id,case_id,admin_id,event,reason,policy_version,evidence_snapshot,root_uuid,execution_uuid)
      VALUES(#{actor},#{caseId,jdbcType=OTHER},#{admin,jdbcType=OTHER},#{event},#{reason},#{policy},CASE WHEN #{event} IN ('EVIDENCE_PREPARED','APPROVED','REJECTED')
        THEN (SELECT evidence FROM exchange.compliance_cases WHERE id=#{caseId,jdbcType=OTHER}) END,#{root},#{uuid})
      """)
  void audit(
      @Param("actor") UUID actor,
      @Param("caseId") UUID caseId,
      @Param("admin") UUID admin,
      @Param("event") String event,
      @Param("reason") String reason,
      @Param("policy") String policy,
      @Param("root") String root,
      @Param("uuid") String uuid);

  @Select(
      """
      SELECT jsonb_build_object('id',id,'actorId',actor_id,'kind',kind,'status',status,'revision',revision,
        'policyVersion',policy_version,'createdAt',created_at)::text FROM exchange.compliance_cases
      WHERE created_at>=#{from} AND created_at<#{to}
       AND (CAST(#{after,jdbcType=OTHER} AS uuid) IS NULL OR (created_at,id)>(SELECT created_at,id FROM exchange.compliance_cases WHERE id=#{after,jdbcType=OTHER}))
      ORDER BY created_at,id LIMIT 101
      """)
  List<String> list(
      @Param("from") Instant from, @Param("to") Instant to, @Param("after") UUID after);

  @Select(
      "SELECT to_jsonb(a)::text FROM exchange.compliance_audit a WHERE case_id=#{id} AND"
          + " id>#{after} ORDER BY id LIMIT 101")
  List<String> history(@Param("id") UUID id, @Param("after") long after);
}
