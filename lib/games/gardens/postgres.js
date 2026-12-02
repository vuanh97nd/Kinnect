// The caller supplies a connected pg.Client (or pool checkout) dedicated to
// this store for the request. No Node imports are needed in the Worker.
function postgresSql(sql) {
  let parameter = 0;
  return sql
    .replaceAll('garden_identity.', 'kinnect_core.')
    .replace(/\bgarden_(profiles|inventory|slots|jobs|commands|ledger|outbox|weekly_scores|order_claims)\b/g, 'kinnect_gardens.$&')
    .replaceAll('garden_now_ms()', 'floor(extract(epoch FROM clock_timestamp()) * 1000)::bigint')
    .replaceAll('?', () => '$' + (++parameter));
}

export function createPostgresGardenStore(client) {
  // Serialize calls when a caller reuses this store on one connection.
  let tail = Promise.resolve();
  return {
    run(operation) {
      const result = tail.then(async () => {
        await client.query('BEGIN ISOLATION LEVEL READ COMMITTED');
        try {
          const steps = operation();
          let step = steps.next();
          while (!step.done) {
            const [sql, ...params] = step.value;
            const { rows } = await client.query(postgresSql(sql), params);
            step = steps.next(rows);
          }
          await client.query('COMMIT');
          return step.value;
        } catch (err) {
          try { await client.query('ROLLBACK'); } catch { /* caller owns connection cleanup */ }
          throw err;
        }
      });
      tail = result.catch(() => {});
      return result;
    }
  };
}
