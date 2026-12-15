-- Idempotent server-only base schema and installation migration. Never replicated to registers.
CREATE SCHEMA IF NOT EXISTS studio_intake;
REVOKE ALL ON SCHEMA studio_intake FROM PUBLIC;

CREATE TABLE IF NOT EXISTS studio_intake.submissions (
  id uuid PRIMARY KEY,
  store_id integer NOT NULL CHECK (store_id > 0),
  submitted_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL CHECK (expires_at > submitted_at),
  sender jsonb NOT NULL CHECK (jsonb_typeof(sender) = 'object'),
  notes text NOT NULL CHECK (length(notes) <= 2000),
  status text NOT NULL DEFAULT 'INBOX'
    CHECK (status IN ('INBOX','IN_PROGRESS','COMPLETED','ARCHIVING','ARCHIVED','DELETING')),
  archived_at timestamptz,
  revision bigint NOT NULL DEFAULT 1
);
CREATE INDEX IF NOT EXISTS intake_by_store ON studio_intake.submissions(store_id, submitted_at DESC, id);
CREATE INDEX IF NOT EXISTS intake_expiry ON studio_intake.submissions(expires_at)
  WHERE status NOT IN ('ARCHIVING','ARCHIVED');

CREATE TABLE IF NOT EXISTS studio_intake.files (
  submission_id uuid NOT NULL REFERENCES studio_intake.submissions(id) ON DELETE CASCADE,
  position integer NOT NULL CHECK (position BETWEEN 0 AND 99),
  filename text NOT NULL CHECK (length(filename) BETWEEN 1 AND 180),
  byte_count bigint NOT NULL CHECK (byte_count BETWEEN 1 AND 2000000000),
  sha256 text CHECK (sha256 ~ '^[0-9a-f]{64}$'),
  blocked boolean NOT NULL,
  CHECK (blocked OR sha256 IS NOT NULL),
  PRIMARY KEY(submission_id,position)
);

-- No contact details, filenames, file content or notes in long-lived audit entries.
CREATE TABLE IF NOT EXISTS studio_intake.events (
  event_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  submission_id uuid,
  store_id integer NOT NULL,
  actor integer,
  action text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
REVOKE ALL ON ALL TABLES IN SCHEMA studio_intake FROM PUBLIC;
