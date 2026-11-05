ALTER TABLE exchange.financial_replay_snapshot
  DROP CONSTRAINT financial_replay_snapshot_body_check;
ALTER TABLE exchange.financial_replay_snapshot
  ADD CONSTRAINT financial_replay_snapshot_body_check CHECK(octet_length(body)<=64000000);

CREATE TABLE exchange.financial_replay_identity(
  id integer PRIMARY KEY CHECK(id=1),
  dataset_id uuid NOT NULL UNIQUE DEFAULT gen_random_uuid()
);
INSERT INTO exchange.financial_replay_identity(id) VALUES(1);

CREATE TABLE exchange.financial_replay_archives(
  id uuid PRIMARY KEY,
  dataset_id uuid NOT NULL,
  from_sequence bigint NOT NULL,
  through_sequence bigint NOT NULL CHECK(through_sequence>=from_sequence),
  file_checksum varchar(64) NOT NULL,
  admin_id uuid NOT NULL REFERENCES exchange.admins(id),
  request_id uuid NOT NULL,
  reason varchar(500) NOT NULL,
  recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE(admin_id,request_id)
);
CREATE TABLE exchange.financial_replay_maintenance(
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  admin_id uuid NOT NULL REFERENCES exchange.admins(id),
  request_id uuid NOT NULL,
  archive_id uuid NOT NULL REFERENCES exchange.financial_replay_archives(id),
  action varchar(24) NOT NULL CHECK(action IN ('ROTATE','PRUNE','RECOVER_CHECKPOINT')),
  expected_sequence bigint NOT NULL,
  affected integer NOT NULL,
  reason varchar(500) NOT NULL,
  before_body text,
  before_checksum text,
  root_uuid uuid NOT NULL,
  uuid uuid NOT NULL,
  recorded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE(admin_id,request_id,action)
);
