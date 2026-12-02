// The caller supplies a connected pg.Client (or pool checkout) dedicated to
// this store for the request. No Node imports are needed in the Worker.
function postgresSql(sql) {
  let parameter = 0;
  // Identity fields in the shared queries come from the core schema.
  return sql
    .replaceAll('garden_identity.', 'kinnect_core.')
    .replace(/\bgarden_(profiles|inventory|slots|jobs|commands|ledger|outbox|weekly_scores|order_claims)\b/g, 'kinnect_gardens.$&')
    .replaceAll('garden_now_ms()', 'floor(extract(epoch FROM clock_timestamp()) * 1000)::bigint')
    .replace('ORDER BY s.score DESC, u.id LIMIT', 'ORDER BY s.score DESC, u.id COLLATE "C" LIMIT')
    .replaceAll('?', () => '$' + (++parameter));
}

export async function postgresGardenTransaction(client, operation) {
  await client.query('BEGIN ISOLATION LEVEL READ COMMITTED');
  try {
    const result = await operation();
    await client.query('COMMIT');
    return result;
  } catch (err) {
    try { await client.query('ROLLBACK'); } catch { /* caller owns connection cleanup */ }
    throw err;
  }
}

export function createPostgresGardenStore(client) {
  // Serialize calls when a caller reuses this store on one connection.
  let tail = Promise.resolve();
  return {
    run(operation) {
      const result = tail.then(() => postgresGardenTransaction(client, async () => {
        const steps = operation();
        let step = steps.next();
        while (!step.done) {
          const [sql, ...params] = step.value;
          const { rows } = await client.query(postgresSql(sql), params);
          step = steps.next(rows);
        }
        return step.value;
      }));
      tail = result.catch(() => {});
      return result;
    }
  };
}
