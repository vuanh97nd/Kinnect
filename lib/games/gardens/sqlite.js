import { readFileSync } from 'node:fs';

const schema = readFileSync(new URL('./schema.sql', import.meta.url), 'utf8');

export function createSqliteGardenStore(db, { clock = Date.now } = {}) {
  db.exec(schema);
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
