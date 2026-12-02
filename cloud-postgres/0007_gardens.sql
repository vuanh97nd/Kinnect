-- Backend-only storage. Keep kinnect_gardens out of public Data API
-- exposed schemas (including PostgREST/Supabase). The Kinnect API owns auth
-- and authorization; no access is granted to anon or authenticated clients.
BEGIN;
CREATE SCHEMA IF NOT EXISTS kinnect_gardens;
COMMENT ON SCHEMA kinnect_gardens IS 'Private Kinnect garden gameplay. Never expose via public Data API.';
REVOKE ALL ON SCHEMA kinnect_gardens FROM PUBLIC;

CREATE TABLE IF NOT EXISTS kinnect_gardens.garden_profiles (
  actor_id TEXT NOT NULL REFERENCES kinnect_core.users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
  created_at_ms BIGINT NOT NULL,
  PRIMARY KEY (actor_id, game_id)
);

CREATE TABLE IF NOT EXISTS kinnect_gardens.garden_inventory (
  actor_id TEXT NOT NULL REFERENCES kinnect_core.users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  item_id TEXT NOT NULL,
  quantity BIGINT NOT NULL CHECK (quantity >= 0),
  PRIMARY KEY (actor_id, game_id, item_id)
);

CREATE TABLE IF NOT EXISTS kinnect_gardens.garden_slots (
  actor_id TEXT NOT NULL REFERENCES kinnect_core.users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  slot_id INTEGER NOT NULL CHECK (slot_id > 0),
  job_id TEXT,
  PRIMARY KEY (actor_id, game_id, slot_id)
);

CREATE TABLE IF NOT EXISTS kinnect_gardens.garden_jobs (
  actor_id TEXT NOT NULL REFERENCES kinnect_core.users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  job_id TEXT NOT NULL,
  slot_id INTEGER NOT NULL CHECK (slot_id > 0),
  crop_id TEXT NOT NULL,
  planted_at_ms BIGINT NOT NULL,
  ready_at_ms BIGINT NOT NULL CHECK (ready_at_ms >= planted_at_ms),
  watered_at_ms BIGINT CHECK (watered_at_ms >= planted_at_ms),
  harvested_at_ms BIGINT CHECK (
    harvested_at_ms IS NULL OR (harvested_at_ms >= ready_at_ms AND watered_at_ms IS NOT NULL AND harvested_at_ms >= watered_at_ms)
  ),
  PRIMARY KEY (actor_id, game_id, job_id)
);

CREATE TABLE IF NOT EXISTS kinnect_gardens.garden_commands (
  actor_id TEXT NOT NULL REFERENCES kinnect_core.users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  request_id TEXT NOT NULL,
  payload_hash TEXT NOT NULL,
  status INTEGER NOT NULL,
  response_json JSONB NOT NULL,
  created_at_ms BIGINT NOT NULL,
  UNIQUE (actor_id, game_id, request_id)
);

CREATE TABLE IF NOT EXISTS kinnect_gardens.garden_ledger (
  actor_id TEXT NOT NULL REFERENCES kinnect_core.users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  request_id TEXT NOT NULL,
  item_id TEXT NOT NULL,
  delta BIGINT NOT NULL CHECK (delta <> 0),
  created_at_ms BIGINT NOT NULL,
  PRIMARY KEY (actor_id, game_id, request_id, item_id)
);

CREATE TABLE IF NOT EXISTS kinnect_gardens.garden_outbox (
  actor_id TEXT NOT NULL REFERENCES kinnect_core.users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  version BIGINT NOT NULL,
  event_json JSONB NOT NULL,
  created_at_ms BIGINT NOT NULL,
  published_at_ms BIGINT,
  PRIMARY KEY (actor_id, game_id, version)
);

CREATE TABLE IF NOT EXISTS kinnect_gardens.garden_weekly_scores (
  actor_id TEXT NOT NULL REFERENCES kinnect_core.users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  week_start_ms BIGINT NOT NULL,
  score BIGINT NOT NULL CHECK (score >= 0),
  PRIMARY KEY (actor_id, game_id, week_start_ms)
);

-- Upgrade existing Phase 0 installations, as well as fresh schemas.
ALTER TABLE kinnect_gardens.garden_slots
  ADD COLUMN IF NOT EXISTS pot_level INTEGER NOT NULL DEFAULT 1;

-- Preserve the old paid unlock once, before replacing the legacy constraint.
DO $$
BEGIN
  IF EXISTS (
    SELECT 1 FROM pg_constraint
    WHERE conrelid='kinnect_gardens.garden_slots'::regclass
      AND conname='garden_slots_pot_level_check'
      AND pg_get_constraintdef(oid) LIKE '%pot_level <= 3%'
  ) THEN
    INSERT INTO kinnect_gardens.garden_slots (actor_id, game_id, slot_id)
    SELECT old.actor_id, old.game_id, expanded.slot_id
    FROM kinnect_gardens.garden_slots old CROSS JOIN (VALUES (5), (6), (7), (8)) expanded(slot_id)
    WHERE old.game_id='sky-garden' AND old.slot_id=3
    ON CONFLICT (actor_id, game_id, slot_id) DO NOTHING;
  END IF;
END $$;

ALTER TABLE kinnect_gardens.garden_slots
  DROP CONSTRAINT IF EXISTS garden_slots_pot_level_check,
  ADD CONSTRAINT garden_slots_pot_level_check CHECK (pot_level BETWEEN 1 AND 5);
ALTER TABLE kinnect_gardens.garden_jobs
  ADD COLUMN IF NOT EXISTS job_kind TEXT NOT NULL DEFAULT 'crop' CHECK (job_kind IN ('crop', 'animal', 'craft')),
  ADD COLUMN IF NOT EXISTS bug_state INTEGER NOT NULL DEFAULT 0 CHECK (bug_state BETWEEN 0 AND 2),
  DROP CONSTRAINT IF EXISTS garden_jobs_harvested_at_ms_check;
ALTER TABLE kinnect_gardens.garden_jobs
  ADD CONSTRAINT garden_jobs_harvested_at_ms_check CHECK (
    harvested_at_ms IS NULL OR (
      harvested_at_ms >= ready_at_ms AND
      (job_kind <> 'crop' OR (watered_at_ms IS NOT NULL AND harvested_at_ms >= watered_at_ms))
    )
  );

CREATE TABLE IF NOT EXISTS kinnect_gardens.garden_order_claims (
  actor_id TEXT NOT NULL REFERENCES kinnect_core.users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id = 'farm'),
  order_id TEXT NOT NULL,
  claimed_at_ms BIGINT NOT NULL,
  PRIMARY KEY (actor_id, game_id, order_id)
);


-- Phase 2 settings preserve access for existing gardens.
ALTER TABLE kinnect_gardens.garden_profiles
  ADD COLUMN IF NOT EXISTS allow_friend_visit INTEGER NOT NULL DEFAULT 1 CHECK (allow_friend_visit IN (0, 1)),
  ADD COLUMN IF NOT EXISTS allow_friend_help_harvest INTEGER NOT NULL DEFAULT 1 CHECK (allow_friend_help_harvest IN (0, 1)),
  ADD COLUMN IF NOT EXISTS garden_push_enabled INTEGER NOT NULL DEFAULT 1 CHECK (garden_push_enabled IN (0, 1));

DO $$
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema='kinnect_gardens' AND table_name='garden_outbox' AND column_name='dedupe_key'
  ) THEN
    ALTER TABLE kinnect_gardens.garden_outbox
      ADD COLUMN dedupe_key TEXT,
      ADD COLUMN kind TEXT NOT NULL DEFAULT 'garden-updated' CHECK (kind IN ('garden-updated', 'crop_ready', 'friend_helped')),
      ADD COLUMN due_at_ms BIGINT,
      ADD COLUMN claim_until_ms BIGINT;
    UPDATE kinnect_gardens.garden_outbox SET dedupe_key='revision:' || version;
    ALTER TABLE kinnect_gardens.garden_outbox DROP CONSTRAINT garden_outbox_pkey;
    ALTER TABLE kinnect_gardens.garden_outbox
      ALTER COLUMN version DROP NOT NULL,
      ALTER COLUMN kind DROP DEFAULT,
      ADD PRIMARY KEY (actor_id, game_id, dedupe_key);
    DROP INDEX IF EXISTS kinnect_gardens.garden_outbox_pending;
    INSERT INTO kinnect_gardens.garden_outbox (actor_id, game_id, dedupe_key, kind, due_at_ms, event_json, created_at_ms)
    SELECT actor_id, game_id, 'crop:' || job_id || ':' || ready_at_ms, 'crop_ready', ready_at_ms,
      jsonb_build_object('type', 'crop_ready', 'jobId', job_id), planted_at_ms
    FROM kinnect_gardens.garden_jobs WHERE job_kind='crop' AND harvested_at_ms IS NULL;
  END IF;
END $$;

CREATE INDEX IF NOT EXISTS garden_ledger_help_day
  ON kinnect_gardens.garden_ledger (actor_id, created_at_ms) WHERE item_id='help_points';

CREATE UNIQUE INDEX IF NOT EXISTS garden_jobs_active_slot
  ON kinnect_gardens.garden_jobs (actor_id, game_id, slot_id) WHERE harvested_at_ms IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS garden_outbox_revision
  ON kinnect_gardens.garden_outbox (actor_id, game_id, version) WHERE version IS NOT NULL;
CREATE INDEX IF NOT EXISTS garden_outbox_pending
  ON kinnect_gardens.garden_outbox (due_at_ms, actor_id, game_id) WHERE published_at_ms IS NULL AND due_at_ms IS NOT NULL;
CREATE INDEX IF NOT EXISTS garden_weekly_scores_rank
  ON kinnect_gardens.garden_weekly_scores (game_id, week_start_ms, score DESC, actor_id);

REVOKE ALL ON ALL TABLES IN SCHEMA kinnect_gardens FROM PUBLIC;

DO $$
DECLARE
  garden_table text;
  public_role text;
BEGIN
  FOREACH public_role IN ARRAY ARRAY['anon', 'authenticated', 'service_role'] LOOP
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = public_role) THEN
      EXECUTE format('REVOKE ALL ON SCHEMA kinnect_gardens FROM %I', public_role);
      EXECUTE format('REVOKE ALL ON ALL TABLES IN SCHEMA kinnect_gardens FROM %I', public_role);
    END IF;
  END LOOP;

  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'kinnect_api') THEN
    GRANT USAGE ON SCHEMA kinnect_gardens TO kinnect_api;
  END IF;
  FOREACH garden_table IN ARRAY ARRAY[
    'garden_profiles', 'garden_inventory', 'garden_slots', 'garden_jobs',
    'garden_commands', 'garden_ledger', 'garden_outbox', 'garden_weekly_scores', 'garden_order_claims'
  ] LOOP
    EXECUTE format('ALTER TABLE kinnect_gardens.%I ENABLE ROW LEVEL SECURITY', garden_table);
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'kinnect_api') THEN
      EXECUTE format('GRANT SELECT, INSERT, UPDATE ON kinnect_gardens.%I TO kinnect_api', garden_table);
      IF NOT EXISTS (
        SELECT 1 FROM pg_policies WHERE schemaname = 'kinnect_gardens'
          AND tablename = garden_table AND policyname = 'backend_runtime'
      ) THEN
        EXECUTE format('CREATE POLICY backend_runtime ON kinnect_gardens.%I FOR ALL TO kinnect_api USING (true) WITH CHECK (true)', garden_table);
      END IF;
    END IF;
  END LOOP;
END $$;

COMMIT;
