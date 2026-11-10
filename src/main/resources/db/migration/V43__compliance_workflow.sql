-- 교육용 고객/사업자 확인과 거래 접수 통제. 법정 인증/신고 결과가 아닙니다.
CREATE TABLE exchange.compliance_subjects (
 actor_id uuid PRIMARY KEY REFERENCES exchange.principals(id),
 status varchar(16) NOT NULL DEFAULT 'UNVERIFIED' CHECK(status IN ('UNVERIFIED','VERIFIED','BLOCKED')),
 revision bigint NOT NULL DEFAULT 0,valid_until timestamptz,
 updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE exchange.compliance_cases (
 id uuid PRIMARY KEY,actor_id uuid NOT NULL REFERENCES exchange.compliance_subjects(actor_id),
 kind varchar(16) NOT NULL CHECK(kind IN ('IDENTITY','WITHDRAWAL','SETTLEMENT','RAMP')),
 request_id varchar(128) NOT NULL,fingerprint char(64) NOT NULL,
 policy_version varchar(40) NOT NULL,subject_revision bigint NOT NULL,
 asset varchar(20),amount numeric(38,18),
 status varchar(16) NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','READY','APPROVED','REJECTED')),
 revision bigint NOT NULL DEFAULT 0,
 maker uuid REFERENCES exchange.admins(id),reviewer uuid REFERENCES exchange.admins(id),
 evidence text,valid_until timestamptz,created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(actor_id,kind,request_id,subject_revision),
 CHECK(maker IS NULL OR reviewer IS NULL OR maker<>reviewer)
);
CREATE INDEX compliance_cases_page ON exchange.compliance_cases(created_at,id);
CREATE INDEX compliance_cases_subject ON exchange.compliance_cases(actor_id,created_at,id);
CREATE INDEX compliance_cases_pending ON exchange.compliance_cases(actor_id) WHERE status IN ('PENDING','READY');
CREATE TABLE exchange.compliance_audit (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 actor_id uuid NOT NULL REFERENCES exchange.principals(id),case_id uuid REFERENCES exchange.compliance_cases(id),
 admin_id uuid REFERENCES exchange.admins(id),event varchar(40) NOT NULL,reason varchar(300) NOT NULL,
 policy_version varchar(40) NOT NULL,evidence_snapshot text,root_uuid varchar(36),execution_uuid varchar(36),
 recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX compliance_audit_case ON exchange.compliance_audit(case_id,id);
CREATE FUNCTION exchange.protect_compliance_audit() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'compliance audit is append only'; END $$;
CREATE TRIGGER protect_compliance_audit BEFORE UPDATE OR DELETE ON exchange.compliance_audit
 FOR EACH ROW EXECUTE FUNCTION exchange.protect_compliance_audit();
INSERT INTO exchange.admin_permissions(code,description) VALUES
 ('COMPLIANCE_READ','모의 준법 사건/증빙 참조 조회'),('COMPLIANCE_PREPARE','모의 확인 증빙 준비'),
 ('COMPLIANCE_DECIDE','다른 담당자의 확인 결과 승인/거절'),('COMPLIANCE_BLOCK','신규 금융 접수 긴급 차단');
INSERT INTO exchange.admin_roles(id,code,name) VALUES
 (gen_random_uuid(),'COMPLIANCE_ANALYST','모의 확인 자료 준비 담당'),(gen_random_uuid(),'COMPLIANCE_REVIEWER','모의 확인 검토 담당');
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
 SELECT id,p FROM exchange.admin_roles CROSS JOIN unnest(ARRAY['COMPLIANCE_READ','COMPLIANCE_PREPARE','COMPLIANCE_DECIDE','COMPLIANCE_BLOCK']) p WHERE code='SUPERADMIN';
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
 SELECT id,p FROM exchange.admin_roles CROSS JOIN unnest(ARRAY['COMPLIANCE_READ','COMPLIANCE_PREPARE']) p WHERE code='COMPLIANCE_ANALYST';
INSERT INTO exchange.admin_role_permissions(role_id,permission_code)
 SELECT id,p FROM exchange.admin_roles CROSS JOIN unnest(ARRAY['COMPLIANCE_READ','COMPLIANCE_DECIDE','COMPLIANCE_BLOCK']) p WHERE code='COMPLIANCE_REVIEWER';
