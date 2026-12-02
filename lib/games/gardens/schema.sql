-- Actor foreign keys follow Kinnect account deletion.
CREATE TABLE IF NOT EXISTS garden_profiles (
  actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
  created_at_ms INTEGER NOT NULL,
  allow_friend_visit INTEGER NOT NULL DEFAULT 1 CHECK (allow_friend_visit IN (0, 1)),
  allow_friend_help_harvest INTEGER NOT NULL DEFAULT 1 CHECK (allow_friend_help_harvest IN (0, 1)),
  garden_push_enabled INTEGER NOT NULL DEFAULT 1 CHECK (garden_push_enabled IN (0, 1)),
  PRIMARY KEY (actor_id, game_id)
) STRICT;

CREATE TABLE IF NOT EXISTS garden_inventory (
  actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  item_id TEXT NOT NULL,
  quantity INTEGER NOT NULL CHECK (quantity >= 0),
  PRIMARY KEY (actor_id, game_id, item_id)
) STRICT;

CREATE TABLE IF NOT EXISTS garden_slots (
  actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  slot_id INTEGER NOT NULL CHECK (slot_id > 0),
  job_id TEXT,
  pot_level INTEGER NOT NULL DEFAULT 1 CHECK (pot_level BETWEEN 1 AND 5),
  PRIMARY KEY (actor_id, game_id, slot_id)
) STRICT;

CREATE TABLE IF NOT EXISTS garden_jobs (
  actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  job_id TEXT NOT NULL,
  slot_id INTEGER NOT NULL CHECK (slot_id > 0),
  job_kind TEXT NOT NULL DEFAULT 'crop' CHECK (job_kind IN ('crop', 'animal', 'craft')),
  crop_id TEXT NOT NULL,
  planted_at_ms INTEGER NOT NULL,
  ready_at_ms INTEGER NOT NULL CHECK (ready_at_ms >= planted_at_ms),
  bug_state INTEGER NOT NULL DEFAULT 0 CHECK (bug_state BETWEEN 0 AND 2),
  watered_at_ms INTEGER CHECK (watered_at_ms >= planted_at_ms),
  harvested_at_ms INTEGER CHECK (
    harvested_at_ms IS NULL OR (
      harvested_at_ms >= ready_at_ms AND
      (job_kind <> 'crop' OR (watered_at_ms IS NOT NULL AND harvested_at_ms >= watered_at_ms))
    )
  ),
  PRIMARY KEY (actor_id, game_id, job_id)
) STRICT;

CREATE TABLE IF NOT EXISTS garden_order_claims (
  actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id = 'farm'),
  order_id TEXT NOT NULL,
  claimed_at_ms INTEGER NOT NULL,
  PRIMARY KEY (actor_id, game_id, order_id)
) STRICT;

CREATE TABLE IF NOT EXISTS garden_commands (
  actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  request_id TEXT NOT NULL,
  payload_hash TEXT NOT NULL,
  status INTEGER NOT NULL,
  response_json TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL,
  UNIQUE (actor_id, game_id, request_id)
) STRICT;

CREATE TABLE IF NOT EXISTS garden_ledger (
  actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  request_id TEXT NOT NULL,
  item_id TEXT NOT NULL,
  delta INTEGER NOT NULL CHECK (delta <> 0),
  created_at_ms INTEGER NOT NULL,
  PRIMARY KEY (actor_id, game_id, request_id, item_id)
) STRICT;

CREATE TABLE IF NOT EXISTS garden_outbox (
  actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  version INTEGER,
  dedupe_key TEXT NOT NULL,
  kind TEXT NOT NULL CHECK (kind IN ('garden-updated', 'crop_ready', 'friend_helped')),
  due_at_ms INTEGER,
  event_json TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL,
  published_at_ms INTEGER,
  claim_until_ms INTEGER,
  PRIMARY KEY (actor_id, game_id, dedupe_key)
) STRICT;

CREATE TABLE IF NOT EXISTS garden_weekly_scores (
  actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
  week_start_ms INTEGER NOT NULL,
  score INTEGER NOT NULL CHECK (score >= 0),
  PRIMARY KEY (actor_id, game_id, week_start_ms)
) STRICT;

CREATE UNIQUE INDEX IF NOT EXISTS garden_jobs_active_slot
  ON garden_jobs (actor_id, game_id, slot_id) WHERE harvested_at_ms IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS garden_outbox_revision
  ON garden_outbox (actor_id, game_id, version) WHERE version IS NOT NULL;
CREATE INDEX IF NOT EXISTS garden_outbox_pending
  ON garden_outbox (due_at_ms, actor_id, game_id) WHERE published_at_ms IS NULL AND due_at_ms IS NOT NULL;
CREATE INDEX IF NOT EXISTS garden_ledger_help_day
  ON garden_ledger (actor_id, created_at_ms) WHERE item_id='help_points';
CREATE INDEX IF NOT EXISTS garden_weekly_scores_rank
  ON garden_weekly_scores (game_id, week_start_ms, score DESC, actor_id);
