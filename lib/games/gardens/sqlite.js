import { readFileSync } from 'node:fs';

const schema = readFileSync(new URL('./schema.sql', import.meta.url), 'utf8');

function initializeSchema(db) {
  db.exec('BEGIN IMMEDIATE');
  try {
    const slots = db.prepare('PRAGMA table_info(garden_slots)').all();
    if (slots.length && !slots.some(column => column.name === 'pot_level')) {
      db.exec('ALTER TABLE garden_slots ADD COLUMN pot_level INTEGER NOT NULL DEFAULT 1 CHECK (pot_level BETWEEN 1 AND 3)');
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
          const sqliteSql = sql.replaceAll('garden_identity.', '').replace(/ FOR UPDATE(?: OF p)?$/, '');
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
