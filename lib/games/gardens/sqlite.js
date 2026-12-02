import { readFileSync } from 'node:fs';

const schema = readFileSync(new URL('./schema.sql', import.meta.url), 'utf8');

function initializeSchema(db) {
  db.exec('BEGIN IMMEDIATE');
  try {
    const profiles = db.prepare('PRAGMA table_info(garden_profiles)').all();
    for (const column of ['allow_friend_visit', 'allow_friend_help_harvest', 'garden_push_enabled']) {
      if (profiles.length && !profiles.some(existing => existing.name === column)) {
        db.exec(`ALTER TABLE garden_profiles ADD COLUMN ${column} INTEGER NOT NULL DEFAULT 1 CHECK (${column} IN (0, 1))`);
      }
    }
    const outbox = db.prepare('PRAGMA table_info(garden_outbox)').all();
    const legacyOutbox = outbox.length > 0 && !outbox.some(column => column.name === 'dedupe_key');
    if (legacyOutbox) {
      db.exec('ALTER TABLE garden_outbox RENAME TO garden_outbox_phase1; DROP INDEX IF EXISTS garden_outbox_pending');
    }
    const slotTable = db.prepare("SELECT sql FROM sqlite_master WHERE type='table' AND name='garden_slots'").get();
    const oldPotRange = /\bpot_level\s+BETWEEN\s+1\s+AND\s+3\b/i;
    if (slotTable && oldPotRange.test(slotTable.sql)) {
      db.exec('ALTER TABLE garden_slots RENAME TO garden_slots_legacy');
      db.exec(slotTable.sql.replace(oldPotRange, 'pot_level BETWEEN 1 AND 5'));
      db.exec(`
        INSERT INTO garden_slots SELECT * FROM garden_slots_legacy;
        DROP TABLE garden_slots_legacy;
        -- Old slots 3 and 4 now belong to Tier 1. Keep their jobs and credit the paid Tier 2 unlock.
        INSERT INTO garden_slots (actor_id, game_id, slot_id)
        SELECT old.actor_id, old.game_id, expanded.slot_id
        FROM garden_slots old CROSS JOIN (
          SELECT 5 AS slot_id UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8
        ) expanded
        WHERE old.game_id='sky-garden' AND old.slot_id=3
        ON CONFLICT (actor_id, game_id, slot_id) DO NOTHING;
      `);
    } else if (slotTable && !db.prepare('PRAGMA table_info(garden_slots)').all().some(column => column.name === 'pot_level')) {
      db.exec('ALTER TABLE garden_slots ADD COLUMN pot_level INTEGER NOT NULL DEFAULT 1 CHECK (pot_level BETWEEN 1 AND 5)');
    }
    const jobs = db.prepare('PRAGMA table_info(garden_jobs)').all();
    const legacyJobs = jobs.length > 0 && !jobs.some(column => column.name === 'job_kind');
    if (legacyJobs) {
      db.exec('ALTER TABLE garden_jobs RENAME TO garden_jobs_phase0; DROP INDEX IF EXISTS garden_jobs_active_slot');
    }
    db.exec(schema);
    if (legacyJobs) {
      db.exec(`
        INSERT INTO garden_jobs (actor_id, game_id, job_id, slot_id, crop_id, planted_at_ms, ready_at_ms, watered_at_ms, harvested_at_ms)
        SELECT actor_id, game_id, job_id, slot_id, crop_id, planted_at_ms, ready_at_ms, watered_at_ms, harvested_at_ms FROM garden_jobs_phase0;
        DROP TABLE garden_jobs_phase0;
      `);
    }
    if (legacyOutbox) {
      db.exec(`
        INSERT INTO garden_outbox (actor_id, game_id, version, dedupe_key, kind, event_json, created_at_ms, published_at_ms)
        SELECT actor_id, game_id, version, 'revision:' || version, 'garden-updated', event_json, created_at_ms, published_at_ms
        FROM garden_outbox_phase1;
        DROP TABLE garden_outbox_phase1;
      `);
    }
    if (jobs.length && !outbox.some(column => column.name === 'dedupe_key')) {
      db.exec(`
        INSERT INTO garden_outbox (actor_id, game_id, dedupe_key, kind, due_at_ms, event_json, created_at_ms)
        SELECT actor_id, game_id, 'crop:' || job_id || ':' || ready_at_ms, 'crop_ready', ready_at_ms,
          json_object('type', 'crop_ready', 'jobId', job_id), planted_at_ms
        FROM garden_jobs WHERE job_kind='crop' AND harvested_at_ms IS NULL;
      `);
    }
    db.exec('COMMIT');
  } catch (err) {
    db.exec('ROLLBACK');
    throw err;
  }
}

export function createSqliteGardenStore(db, { clock = Date.now } = {}) {
  initializeSchema(db);
  db.function('garden_now_ms', () => clock());
  return {
    run(operation) {
      // No await inside this write transaction, including on the shared social connection.
      db.exec('BEGIN IMMEDIATE');
      try {
        const steps = operation();
        let step = steps.next();
        while (!step.done) {
          const [sql, ...params] = step.value;
          const sqliteSql = sql.replaceAll('garden_identity.', '').replace(/ FOR (?:NO KEY )?UPDATE(?: OF \w+)?$/, '');
          step = steps.next(db.prepare(sqliteSql).all(...params));
        }
        db.exec('COMMIT');
        return step.value;
      } catch (err) {
        db.exec('ROLLBACK');
        throw err;
      }
    }
  };
}
