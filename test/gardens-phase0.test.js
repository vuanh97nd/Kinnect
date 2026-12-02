import { once } from 'node:events';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { WebSocket } from 'ws';
import { createApp } from '../server.js';
import { createGardenService, gardenAvailability } from '../lib/games/gardens/engine.js';
import { createPostgresGardenStore } from '../lib/games/gardens/postgres.js';

const modes = [
  { gameId: 'farm', flag: 'KINNECT_GAME_FARM_ENABLED', cropId: 'radish', growMs: 60_000, gold: 5 },
  { gameId: 'sky-garden', flag: 'KINNECT_GAME_SKY_GARDEN_ENABLED', cropId: 'cloudberry', growMs: 90_000, gold: 7 }
];
const startMs = Date.parse('2026-12-02T00:00:00Z');

async function startApp(options) {
  const app = createApp(options);
  app.server.listen(0, '127.0.0.1');
  await once(app.server, 'listening');
  const origin = 'http://127.0.0.1:' + app.server.address().port;
  return {
    origin,
    db: app.social.db,
    async request(path, cookie, data) {
      const headers = { Origin: origin, ...(cookie ? { Cookie: cookie } : {}) };
      const response = await fetch(origin + path, data === undefined ? { headers } : {
        method: 'POST', headers: { ...headers, 'Content-Type': 'application/json' }, body: JSON.stringify(data)
      });
      return { status: response.status, body: await response.json(), headers: response.headers };
    },
    async close() {
      const done = new Promise(resolve => app.server.close(resolve));
      for (const client of app.wss.clients) client.terminate();
      await new Promise(resolve => app.wss.close(resolve));
      await done;
      app.social.close();
    }
  };
}

async function register(app, username) {
  const result = await app.request('/api/register', null, {
    username, name: username, password: 'password123', agree18: true, acceptPrivacyNotice: true
  });
  assert.equal(result.status, 200);
  return { cookie: result.headers.get('set-cookie').split(';')[0], id: result.body.user.id, name: username, username };
}

function nextGardenEvent(ws) {
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => { cleanup(); reject(new Error('Missing garden-updated event')); }, 2000);
    function cleanup() { clearTimeout(timeout); ws.off('message', receive); }
    function receive(data) {
      const event = JSON.parse(data);
      if (event.type !== 'garden-updated') return;
      cleanup();
      resolve(event);
    }
    ws.on('message', receive);
  });
}

for (const { gameId, flag, cropId, growMs, gold } of modes) {
  test(gameId + ': authenticated planting, watering, restart, exact maturity and one harvest award', async t => {
    const directory = mkdtempSync(join(tmpdir(), 'kinnect-garden-phase0-'));
    let now = startMs;
    const options = { dbPath: join(directory, 'test.sqlite'), gardenEnv: { [flag]: '1' }, gardenClock: () => now };
    let app = await startApp(options);
    t.after(async () => {
      try { await app.close(); } finally { rmSync(directory, { recursive: true, force: true }); }
    });
    const base = '/api/games/gardens/' + gameId;
    const plant = { requestId: 'plant-1', action: 'plant', slotId: 1, cropId };
    const harvest = { requestId: 'harvest-1', action: 'harvest', slotId: 1, jobId: plant.requestId };
    assert.equal((await app.request(base + '/me')).status, 401);
    assert.equal((await app.request(base + '/actions', null, plant)).status, 401);
    assert.equal((await app.request(base + '/leaderboard')).status, 401);
    const owner = await register(app, 'gardener');
    const action = async payload => {
      const { status, body } = await app.request(base + '/actions', owner.cookie, payload);
      return { status, body };
    };
    const me = () => app.request(base + '/me', owner.cookie);
    const initial = (await me()).body;
    assert.equal(initial.gameId, gameId);
    assert.equal(initial.version, 0);
    assert.equal(initial.revision, 0);
    assert.equal(initial.serverNowMs, now);
    const ids = gameId === 'farm' ? [1, 2, 3, 4, 5, 6] : [1, 2, 3, 4];
    assert.deepEqual(initial.slots.map(({ slotId, job }) => ({ slotId, job })), ids.map(slotId => ({ slotId, job: null })));
    assert.deepEqual(initial.inventory, [{ itemId: 'seed:' + cropId, quantity: 1 }]);

    const ws = new WebSocket(app.origin.replace('http:', 'ws:'), { headers: { Cookie: owner.cookie, Origin: app.origin } });
    await once(ws, 'open');
    const event = nextGardenEvent(ws);
    const planted = await action(plant);
    assert.equal(planted.status, 200);
    assert.equal(planted.body.slots[0].job.readyAtMs, startMs + growMs);
    assert.deepEqual(await event, { type: 'garden-updated', gameId, ownerId: owner.id, revision: 1 });
    assert.deepEqual(await action({ cropId, slotId: 1, action: 'plant', requestId: 'plant-1' }), planted);
    assert.equal((await action({ ...plant, slotId: 2 })).body.code, 'GARDEN_REQUEST_CONFLICT');
    assert.equal((await action({ ...plant, slotId: 2, requestId: 'empty' })).body.code, 'GARDEN_INSUFFICIENT_SEED');
    assert.equal((await me()).body.inventory[0].quantity, 0);
    assert.throws(() => app.db.prepare('UPDATE garden_inventory SET quantity=-1').run(), /CHECK constraint failed/);

    now += 10;
    const watered = await action({ requestId: 'water-1', action: 'water', slotId: 1, jobId: plant.requestId });
    assert.equal(watered.status, 200);
    assert.equal(watered.body.slots[0].job.wateredAtMs, now);
    assert.equal((await action({ ...harvest, requestId: 'spoofed', serverNowMs: startMs + growMs * 10 })).status, 400);
    now = startMs + growMs - 1;
    const early = await action({ ...harvest, requestId: 'early' });
    assert.equal(early.status, 409);
    assert.equal(early.body.code, 'GARDEN_NOT_READY');
    assert.equal(early.body.serverNowMs, now);
    assert.equal(early.body.readyAtMs, now + 1);

    await app.close();
    app = await startApp(options);
    assert.deepEqual((await me()).body, { ...watered.body, serverNowMs: now });
    assert.deepEqual(await action(plant), planted);
    now++;
    assert.deepEqual(await action({ ...harvest, requestId: 'early' }), early);
    app.db.exec("CREATE TEMP TRIGGER garden_fail_event BEFORE INSERT ON garden_outbox BEGIN SELECT RAISE(ABORT, 'outbox failed'); END");
    assert.equal((await action(harvest)).status, 500);
    app.db.exec('DROP TRIGGER garden_fail_event');
    assert.equal((await me()).body.version, 2);
    assert.equal(app.db.prepare("SELECT COUNT(*) AS count FROM garden_ledger WHERE item_id='gold'").get().count, 0);
    assert.equal(app.db.prepare("SELECT COUNT(*) AS count FROM garden_commands WHERE request_id='harvest-1'").get().count, 0);
    const results = await Promise.all([action(harvest), action({ ...harvest, requestId: 'harvest-2' })]);
    assert.deepEqual(results.map(result => result.status).sort(), [200, 409]);
    const winner = results.findIndex(result => result.status === 200);
    const winningPayload = winner === 0 ? harvest : { ...harvest, requestId: 'harvest-2' };
    assert.deepEqual(await action(winningPayload), results[winner]);
    assert.equal(results[1 - winner].body.code, 'GARDEN_JOB_CHANGED');
    const final = (await me()).body;
    assert.equal(final.version, 3);
    assert.equal(final.slots[0].job, null);
    assert.deepEqual(final.inventory, [
      { itemId: 'crop:' + cropId, quantity: 1 }, { itemId: 'gold', quantity: gold }, { itemId: 'seed:' + cropId, quantity: 1 }
    ]);
    assert.equal(app.db.prepare("SELECT COUNT(*) AS count FROM garden_ledger WHERE item_id='gold'").get().count, 1);
    assert.equal(app.db.prepare("SELECT COUNT(*) AS count FROM garden_outbox WHERE kind='garden-updated'").get().count, 3);
    const reminder = app.db.prepare("SELECT due_at_ms FROM garden_outbox WHERE kind='crop_ready'").get();
    assert.equal(reminder.due_at_ms, startMs + growMs);
    assert.equal(app.db.prepare('SELECT harvested_at_ms AS now FROM garden_jobs').get().now, startMs + growMs);
    const leaderboard = (await app.request(base + '/leaderboard?scope=friends', owner.cookie)).body;
    assert.deepEqual(leaderboard.entries, [{ rank: 1, userId: owner.id, name: owner.name, username: owner.username, score: 1 }]);
    assert.equal(leaderboard.weekStartMs, Date.parse('2026-11-30T00:00:00Z'));

    assert.equal((await action({ ...plant, requestId: 'plant-2' })).status, 200);
    assert.equal((await action({ ...harvest, requestId: 'stale-harvest' })).body.code, 'GARDEN_JOB_CHANGED');
  });
}

test('flags default off and are independent; actor, inventory and commands are scoped per mode', async t => {
  const env = {};
  const app = await startApp({ gardenEnv: env, gardenClock: () => startMs });
  t.after(() => app.close());
  const owner = await register(app, 'feature_owner');
  const other = await register(app, 'feature_other');
  for (const { gameId } of modes) {
    assert.equal(gardenAvailability(gameId, {}).body.code, 'GARDEN_DISABLED');
    assert.equal((await app.request('/api/games/gardens/' + gameId + '/me', owner.cookie)).body.code, 'GARDEN_DISABLED');
  }
  assert.equal(app.db.prepare("SELECT COUNT(*) AS count FROM sqlite_master WHERE name LIKE 'garden_%'").get().count, 0);
  assert.equal((await app.request('/api/games/gardens/toString/me', owner.cookie)).body.code, 'GARDEN_UNKNOWN');
  env.KINNECT_GAME_FARM_ENABLED = '1';
  env.KINNECT_GAME_SKY_GARDEN_ENABLED = 'true';
  assert.equal((await app.request('/api/games/gardens/farm/me', owner.cookie)).status, 200);
  assert.equal((await app.request('/api/games/gardens/sky-garden/me', owner.cookie)).body.code, 'GARDEN_DISABLED');

  env.KINNECT_GAME_SKY_GARDEN_ENABLED = '1';
  for (const { gameId, cropId } of modes) {
    const result = await app.request('/api/games/gardens/' + gameId + '/actions', owner.cookie, {
      action: 'plant', slotId: 1, cropId, requestId: 'shared-request'
    });
    assert.equal(result.status, 200);
  }
  const otherPlant = await app.request('/api/games/gardens/farm/actions', other.cookie, {
    action: 'plant', slotId: 2, cropId: 'radish', requestId: 'shared-request'
  });
  assert.equal(otherPlant.status, 200);
  assert.equal(otherPlant.body.slots[0].job, null);
  assert.equal(app.db.prepare('SELECT count(*) AS n FROM garden_commands').get().n, 3);
  assert.equal((await app.request('/api/games/gardens/farm/leaderboard?scope=global', owner.cookie)).status, 400);

  const deleted = await fetch(app.origin + '/api/me/account-deletion', {
    method: 'DELETE',
    headers: { Cookie: other.cookie, Origin: app.origin, 'Content-Type': 'application/json' },
    body: JSON.stringify({ confirmUsername: 'feature_other', confirmDelete: true, password: 'password123' })
  });
  assert.equal(deleted.status, 200);
  assert.equal(app.db.prepare('SELECT count(*) AS n FROM garden_commands WHERE actor_id=?').get(other.id).n, 0);
});

test('friends can visit and rank; unrelated and blocked users get no garden data', async t => {
  let now = startMs;
  const app = await startApp({ gardenEnv: { KINNECT_GAME_FARM_ENABLED: '1' }, gardenClock: () => now });
  t.after(() => app.close());
  const owner = await register(app, 'garden_host');
  const viewer = await register(app, 'garden_guest');
  const base = '/api/games/gardens/farm';
  const friendPath = base + '/friends/' + owner.id;
  const request = (path, payload) => app.request(path, viewer.cookie, payload);
  for (const body of [
    { requestId: 'p', action: 'plant', slotId: 1, cropId: 'radish' },
    { requestId: 'w', action: 'water', slotId: 1, jobId: 'p' }
  ]) assert.equal((await app.request(base + '/actions', owner.cookie, body)).status, 200);
  now += 60_000;
  assert.equal((await app.request(base + '/actions', owner.cookie, { requestId: 'h', action: 'harvest', slotId: 1, jobId: 'p' })).status, 200);

  for (const allowed of [false, true, false]) {
    if (allowed) {
      assert.equal((await request('/api/users/' + owner.id + '/friend-request', {})).status, 200);
      assert.equal((await app.request('/api/users/' + viewer.id + '/friend-request/respond', owner.cookie, { action: 'accept' })).status, 200);
    } else if (app.db.prepare('SELECT count(*) AS n FROM friendships').get().n) {
      assert.equal((await app.request('/api/users/' + viewer.id + '/block', owner.cookie, {})).status, 200);
    }
    const read = await request(friendPath);
    const visit = await request(friendPath + '/visit', {});
    assert.equal(read.status, allowed ? 200 : 404);
    assert.equal(visit.status, read.status);
    if (allowed) {
      assert.equal(read.body.userId, owner.id);
      assert.deepEqual(visit.body, { ...read.body, visited: true });
      assert.equal(Object.hasOwn(read.body, 'inventory'), false);
    }
    const rankedOwner = { rank: 1, userId: owner.id, name: owner.name, username: owner.username, score: 1 };
    assert.deepEqual((await request(base + '/leaderboard')).body.entries, allowed ? [rankedOwner] : []);
    if (allowed) {
      // Keep the friendship row so both directions exercise the leaderboard's block filter.
      for (const [actor, target] of [[owner.id, viewer.id], [viewer.id, owner.id]]) {
        app.db.prepare('INSERT INTO blocks (actor, target) VALUES (?, ?)').run(actor, target);
        assert.deepEqual((await request(base + '/leaderboard')).body.entries, []);
        app.db.prepare('DELETE FROM blocks WHERE actor=? AND target=?').run(actor, target);
      }
    }
  }
});

test('Postgres adapter pins transactions, locks profiles, uses DB UTC time and rolls back errors', async () => {
  const queries = [];
  const client = {
    async query(sql, params = []) {
      const statement = sql.trim().replace(/\s+/g, ' ');
      queries.push({ sql: statement, params });
      let rows = [];
      if (statement.includes('SELECT version FROM')) rows = [{ version: '0' }];
      if (statement.endsWith('AS now_ms')) rows = [{ now_ms: String(startMs) }];
      if (statement.includes('SELECT job_id, pot_level FROM')) rows = [{ job_id: null }];
      if (statement.startsWith('UPDATE kinnect_gardens.garden_inventory')) rows = [{ quantity: '0' }];
      if (statement.startsWith('UPDATE kinnect_gardens.garden_profiles')) rows = [{ version: '1' }];
      if (statement.includes('SELECT s.slot_id')) rows = [{ slot_id: 1, job_id: 'postgres-plant', crop_id: 'radish',
        planted_at_ms: String(startMs), ready_at_ms: String(startMs + 60_000), watered_at_ms: null }];
      if (statement.startsWith('SELECT item_id')) rows = [{ item_id: 'seed:radish', quantity: '0' }];
      if (statement.startsWith('SELECT u.id, u.name, u.username, s.score')) {
        rows = [{ id: 'alice', name: 'Alice Nguyễn', username: 'alice', score: '2' }];
      }
      if (statement === 'SELECT broken') throw Error('db error');
      return { rows };
    }
  };
  const store = createPostgresGardenStore(client);
  const engine = createGardenService(store);
  const result = await engine.action('alice', 'farm', { action: 'plant', slotId: 1, requestId: 'postgres-plant', cropId: 'radish' });
  assert.equal(result.status, 200);
  assert.equal(result.body.serverNowMs, startMs);
  assert.equal(result.body.slots[0].job.readyAtMs, startMs + 60_000);
  assert.equal(result.body.inventory[0].quantity, 0);
  const lockIndex = queries.findIndex(x => x.sql.includes('FOR UPDATE'));
  assert.deepEqual(queries[lockIndex], { sql: 'SELECT version FROM kinnect_gardens.garden_profiles WHERE actor_id=$1 AND game_id=$2 FOR UPDATE', params: ['alice', 'farm'] });
  const timeIndex = queries.findIndex(x => x.sql.endsWith('AS now_ms'));
  assert.ok(timeIndex > lockIndex);
  assert.match(queries[timeIndex].sql, /clock_timestamp\(\)/);
  const insert = queries.find(x => x.sql.startsWith('INSERT INTO kinnect_gardens.garden_commands'));
  assert.deepEqual(insert.params.slice(0, 3), ['alice', 'farm', 'postgres-plant']);
  assert.match(insert.params[3], /^[0-9a-f]{64}$/);
  assert.deepEqual(JSON.parse(insert.params[5]), result.body);
  assert.equal(queries[0].sql, 'BEGIN ISOLATION LEVEL READ COMMITTED');
  assert.equal(queries.at(-1).sql, 'COMMIT');
  await assert.rejects(store.run(function* () { yield ['SELECT broken']; }), /db error/);
  assert.equal(queries.at(-1).sql, 'ROLLBACK');

  const offset = queries.length;
  const [leaderboard] = await Promise.all([engine.leaderboard('alice', 'farm'), engine.leaderboard('bob', 'sky-garden')]);
  assert.deepEqual(leaderboard.entries, [{ rank: 1, userId: 'alice', name: 'Alice Nguyễn', username: 'alice', score: 2 }]);
  assert.deepEqual(queries.slice(offset).filter(x => /^(BEGIN|COMMIT)/.test(x.sql)).map(x => x.sql.split(' ')[0]),
    ['BEGIN', 'COMMIT', 'BEGIN', 'COMMIT']);
  const ranking = queries.slice(offset).find(x => x.sql.includes('kinnect_core.friendships'));
  assert.match(ranking.sql, /JOIN kinnect_core\.users u ON u\.id=s\.actor_id/);
  assert.match(ranking.sql, /ORDER BY s\.score DESC, u\.id COLLATE "C" LIMIT 50/);
});

test('Postgres migration declares all nine private tables and critical uniqueness constraints', () => {
  const migration = readFileSync(new URL('../cloud-postgres/0007_gardens.sql', import.meta.url), 'utf8');
  assert.deepEqual(Array.from(migration.matchAll(/CREATE TABLE IF NOT EXISTS kinnect_gardens\.(\w+)/g), match => match[1]), [
    'garden_profiles', 'garden_inventory', 'garden_slots', 'garden_jobs', 'garden_commands', 'garden_ledger',
    'garden_outbox', 'garden_weekly_scores', 'garden_order_claims'
  ]);
  assert.match(migration, /CHECK \(quantity >= 0\)/);
  assert.match(migration, /DROP CONSTRAINT IF EXISTS garden_slots_pot_level_check,\s+ADD CONSTRAINT garden_slots_pot_level_check CHECK \(pot_level BETWEEN 1 AND 5\)/);
  assert.match(migration, /UNIQUE \(actor_id, game_id, request_id\)/);
  assert.match(migration, /REVOKE ALL ON SCHEMA kinnect_gardens FROM PUBLIC/);
  assert.match(migration, /ENABLE ROW LEVEL SECURITY/);
});
