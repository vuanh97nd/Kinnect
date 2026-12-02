import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import cloud from '../cloud-api/worker.js';
import gateway from '../cloud-gateway/worker.js';
import { createSqliteGardenStore } from '../lib/games/gardens/sqlite.js';
import { sharedApiPath } from '../lib/shared-api-paths.js';
import { createApp } from '../server.js';

const pg = createRequire(import.meta.resolve('../cloud-api/worker.js'))('pg');
const start = Date.parse('2026-12-02T00:00:00Z');
const origin = 'https://app.kinnect.io.vn';
const previewKey = 'test-service-binding';
const flags = { KINNECT_GAME_FARM_ENABLED: '1', KINNECT_GAME_SKY_GARDEN_ENABLED: '1' };
const path = (gameId, endpoint) => '/api/games/gardens/' + gameId + '/' + endpoint;

function mockPostgres(t, clock) {
  const db = new DatabaseSync(':memory:');
  db.exec(`
    CREATE TABLE users (id TEXT PRIMARY KEY, username TEXT, name TEXT, role TEXT, suspended INTEGER DEFAULT 0, profile TEXT DEFAULT '{}');
    CREATE TABLE sessions (token_hash TEXT PRIMARY KEY, user_id TEXT, expires INTEGER);
    CREATE TABLE friendships (low_id TEXT, high_id TEXT, status TEXT);
    CREATE TABLE blocks (actor TEXT, target TEXT);
    CREATE TABLE notifications (id TEXT PRIMARY KEY, user_id TEXT, actor TEXT, kind TEXT, ref TEXT, seen INTEGER, created INTEGER);
    CREATE TABLE feed_snapshot (id TEXT PRIMARY KEY, author_id TEXT, body TEXT, visibility TEXT, hidden INTEGER, created INTEGER, data TEXT);
  `);
  createSqliteGardenStore(db, { clock });
  db.function('md5', value => createHash('md5').update(value).digest('hex'));
  t.after(() => db.close());

  const trace = [];
  const open = new Set();
  const errors = [];
  let tail = Promise.resolve();
  let transaction;
  let release;

  t.mock.method(pg.Client.prototype, 'connect', async function () { open.add(this); });
  t.mock.method(pg.Client.prototype, 'end', async function () {
    assert.notEqual(transaction, this, 'transaction must be released before closing its client');
    open.delete(this);
  });
  t.mock.method(pg.Client.prototype, 'query', async function (sql, params = []) {
    assert.ok(open.has(this), 'query must use a connected client');
    const statement = sql.trim().replace(/\s+/g, ' ');
    if (statement.startsWith('BEGIN')) {
      assert.equal(statement, 'BEGIN ISOLATION LEVEL READ COMMITTED');
      const pending = tail;
      let unlock;
      tail = new Promise(resolve => { unlock = resolve; });
      await pending;
      db.exec('BEGIN IMMEDIATE');
      transaction = this;
      release = unlock;
    }
    trace.push(statement);
    if (statement.startsWith('BEGIN')) return { rows: [] };
    if (statement === 'COMMIT' || statement === 'ROLLBACK') {
      assert.equal(transaction, this, 'transaction must stay on its initiating client');
      db.exec(statement);
      transaction = undefined;
      release();
      return { rows: [] };
    }
    if (statement.includes('kinnect_gardens.') || statement.includes('kinnect_core.sessions')) {
      assert.equal(transaction, this, 'garden state and session reads must execute within a pinned transaction');
      assert.doesNotMatch(statement, /(?<![.\w])garden_(?:profiles|inventory|slots|jobs|commands|ledger|outbox|weekly_scores|order_claims)\b/);
    }
    if (/FOR (?:NO KEY )?UPDATE/.test(statement)) {
      assert.equal(transaction, this, 'row-lock queries must execute inside the transaction');
    }
    const bindings = [];
    const sqliteSql = statement
      .replaceAll(/\bkinnect_(?:gardens|core)\./g, '')
      .replace('floor(extract(epoch FROM clock_timestamp()) * 1000)::bigint', 'garden_now_ms()')
      .replace(/ FOR (?:NO KEY )?UPDATE(?: OF \w+)?$/, '')
      .replace('COLLATE "C"', 'COLLATE BINARY')
      .replace(/=ANY\((\$\d+)::text\[\]\)/g, ' IN (SELECT value FROM json_each($1))')
      .replaceAll('::jsonb', '')
      .replace(/\$(\d+)/g, (_, index) => {
        const value = params[Number(index) - 1];
        bindings.push(Array.isArray(value) ? JSON.stringify(value) : value);
        return '?';
      });
    try {
      const rows = db.prepare(sqliteSql).all(...bindings);
      for (const row of rows) {
        for (const key of ['version', 'now_ms', 'quantity', 'planted_at_ms', 'ready_at_ms', 'watered_at_ms', 'score', 'points']) {
          if (Number.isInteger(row[key])) row[key] = String(row[key]);
        }
        for (const key of ['response_json', 'profile']) {
          if (typeof row[key] === 'string') row[key] = JSON.parse(row[key]);
        }
      }
      return { rows };
    } catch (err) {
      errors.push({ statement, error: err.message });
      throw err;
    }
  });
  return { db, trace, open, errors };
}

function mockChat(t) {
  const db = new DatabaseSync(':memory:');
  for (const file of ['0001_chat.sql', '0003_visibility.sql']) {
    db.exec(readFileSync(new URL('../cloud-chat/migrations/' + file, import.meta.url), 'utf8'));
  }
  t.after(() => db.close());
  const binding = {
    prepare(sql) {
      const query = db.prepare(sql);
      return { bind: (...params) => ({
        first: async () => query.get(...params) ?? null,
        all: async () => ({ results: query.all(...params) }),
        run: async () => ({ meta: query.run(...params) })
      }) };
    },
    async batch(statements) {
      db.exec('BEGIN');
      try {
        const result = [];
        for (const statement of statements) result.push(await statement.run());
        db.exec('COMMIT');
        return result;
      } catch (err) {
        db.exec('ROLLBACK');
        throw err;
      }
    }
  };
  return { db, binding };
}

async function fixture(t) {
  let now = start;
  const clock = () => now;
  const pgMock = mockPostgres(t, clock);
  const chat = mockChat(t);
  const cloudEnv = { ...flags, PREVIEW_KEY: previewKey, HYPERDRIVE: { connectionString: 'postgres://mock.test/kinnect' }, CHAT_DB: chat.binding };
  const forward = [];
  const gatewayEnv = {
    PUBLIC_BASIC_API: 'true',
    SERVERLESS_ONLY: 'true',
    PREVIEW_KEY: previewKey,
    CLOUD_API: { fetch(request) { forward.push(request); return cloud.fetch(request, cloudEnv); } }
  };

  const app = createApp({ gardenEnv: flags, gardenClock: clock });
  app.server.listen(0, '127.0.0.1');
  await once(app.server, 'listening');
  t.after(async () => {
    const closed = new Promise(resolve => app.server.close(resolve));
    await new Promise(resolve => app.wss.close(resolve));
    await closed;
    app.social.close();
  });
  const nodeOrigin = 'http://127.0.0.1:' + app.server.address().port;
  const options = (base, user, payload) => ({
    method: payload === undefined ? 'GET' : 'POST',
    headers: { Origin: base, ...(user ? { Cookie: user.cookie } : {}), ...(payload === undefined ? {} : { 'Content-Type': 'application/json' }) },
    body: payload === undefined ? undefined : JSON.stringify(payload)
  });
  async function unpack(response) {
    return {
      status: response.status, body: await response.json(), headers: response.headers,
      cookie: response.headers.get('Set-Cookie')?.split(';')[0]
    };
  }
  const node = async (route, user, payload) => unpack(await fetch(nodeOrigin + route, options(nodeOrigin, user, payload)));
  const edge = async (route, user, payload) => unpack(await gateway.fetch(new Request(origin + route, options(origin, user, payload)), gatewayEnv));
  async function register(username) {
    const { status, body, cookie } = await node('/api/register', null, {
      username, name: username, password: 'password123', agree18: true, acceptPrivacyNotice: true
    });
    assert.equal(status, 200);
    const { id } = body.user;
    pgMock.db.prepare("INSERT INTO users (id, username, name, role) VALUES (?, ?, ?, 'user')").run(id, username, username);
    const hash = createHash('sha256').update(cookie.slice('kinnect_session='.length)).digest('hex');
    pgMock.db.prepare('INSERT INTO sessions VALUES (?, ?, ?)').run(hash, id, Date.now() + 600_000);
    return { id, cookie };
  }
  async function befriend(owner, helper) {
    const users = '/api/users/';
    assert.equal((await node(users + owner.id + '/friend-request', helper, {})).status, 200);
    assert.equal((await node(users + helper.id + '/friend-request/respond', owner, { action: 'accept' })).status, 200);
    pgMock.db.prepare("INSERT INTO friendships VALUES (?, ?, 'accepted')").run(...[owner.id, helper.id].sort());
  }
  return { ...pgMock, nodeDb: app.social.db, chat, cloudEnv, gatewayEnv, forward, node, edge, register, befriend, advance: ms => { now += ms; } };
}

test('gateway and cloud worker route every endpoint, authenticate sessions and gate games independently', async t => {
  const f = await fixture(t);
  const actor = await f.register('cloud_actor');
  const endpoints = [
    ['me'], ['actions', {}], ['leaderboard'], ['friends/nobody'], ['friends/nobody/visit', {}], ['invite', {}], ['share', {}]
  ];
  for (const [endpoint, payload] of endpoints) {
    const route = path('farm', endpoint);
    assert.ok(sharedApiPath(route, payload ? 'POST' : 'GET'));
    const response = await f.edge(route, null, payload);
    assert.equal(response.status, 401, endpoint);
    assert.equal(response.body.code, 'GARDEN_AUTH_REQUIRED');
    assert.equal(response.headers.get('X-Kinnect-Backend'), 'cloud');
    assert.equal(response.headers.get('Cache-Control'), 'no-store');
    assert.equal(new URL(f.forward.at(-1).url).pathname, route);
    assert.equal(f.forward.at(-1).headers.get('X-Kinnect-Preview'), previewKey);
  }
  const farm = path('farm', 'me'), sky = path('sky-garden', 'me');
  assert.equal((await cloud.fetch(new Request(origin + farm), f.cloudEnv)).status, 404);
  delete f.cloudEnv.KINNECT_GAME_FARM_ENABLED;
  delete f.cloudEnv.KINNECT_GAME_SKY_GARDEN_ENABLED;
  for (const route of [farm, sky]) assert.equal((await f.edge(route, actor)).body.code, 'GARDEN_DISABLED');
  f.cloudEnv.KINNECT_GAME_FARM_ENABLED = '1';
  assert.equal((await f.edge(farm, actor)).status, 200);
  assert.equal((await f.edge(sky, actor)).body.code, 'GARDEN_DISABLED');
  f.cloudEnv.KINNECT_GAME_FARM_ENABLED = 'true';
  f.cloudEnv.KINNECT_GAME_SKY_GARDEN_ENABLED = '1';
  assert.equal((await f.edge(farm, actor)).body.code, 'GARDEN_DISABLED');
  assert.equal((await f.edge(sky, actor)).status, 200);
  assert.equal((await f.edge(path('unknown', 'me'), actor)).body.code, 'GARDEN_UNKNOWN');
  assert.equal((await f.edge(path('sky-garden', 'unknown'), actor)).body.code, 'GARDEN_ROUTE_NOT_FOUND');
  assert.equal((await f.edge(sky, actor, {})).headers.get('Allow'), 'GET');
  assert.equal((await f.edge(path('sky-garden', 'leaderboard?scope=all'), actor)).body.code, 'GARDEN_INVALID_SCOPE');
  assert.equal((await f.edge(path('sky-garden', 'friends/nobody/visit'), actor, { unexpected: 1 })).body.code, 'GARDEN_INVALID_VISIT');
  assert.equal((await f.edge(path('sky-garden', 'actions'), actor, { extra: 'a'.repeat(4096) })).status, 413);
  const crossOrigin = new Request(origin + path('sky-garden', 'actions'), {
    method: 'POST', body: '{}', headers: { Origin: 'https://other.test', Cookie: actor.cookie, 'Content-Type': 'application/json' }
  });
  const prior = f.forward.length;
  assert.equal((await gateway.fetch(crossOrigin, f.gatewayEnv)).status, 403);
  assert.equal(f.forward.length, prior);
  f.db.exec('DELETE FROM sessions');
  assert.equal((await f.edge(sky, actor)).status, 401);
  assert.deepEqual(f.errors, []);
  assert.equal(f.open.size, 0);
});

test('gateway fetches only the public garden assets from the configured origin without session headers', async t => {
  const calls = [];
  t.mock.method(globalThis, 'fetch', async request => {
    calls.push(request);
    if (new URL(request.url).searchParams.has('redirect')) return Response.redirect('https://other.test/');
    return new Response(request.method === 'HEAD' ? null : 'asset', { headers: { 'Set-Cookie': 'injected=1', ETag: '"garden"' } });
  });
  const env = { PUBLIC_BASIC_API: 'true', LEGACY_ORIGIN: origin };
  for (const [asset, method] of [
    ['/v2-gardens.js', 'GET'], ['/v2-gardens.css', 'HEAD'], ['/v2-games.js', 'GET'],
    ...['/gardens-assets/farm-world.webp', '/gardens-assets/bug-sprite.png']
      .flatMap(asset => ['GET', 'HEAD'].map(method => [asset, method])),
  ]) {
    const response = await gateway.fetch(new Request(origin + asset + '?v=3', {
      method, headers: { Cookie: 'private=1', Authorization: 'Bearer private', 'X-Kinnect-Preview': 'spoof', 'If-None-Match': '"previous"' }
    }), env);
    assert.equal(response.status, 200);
    assert.equal(response.headers.get('ETag'), '"garden"');
    assert.equal(response.headers.get('Set-Cookie'), null);
    assert.equal(await response.text(), method === 'HEAD' ? '' : 'asset');
    assert.equal(calls.at(-1).url, origin + asset + '?v=3');
    assert.equal(calls.at(-1).method, method);
    assert.deepEqual([...calls.at(-1).headers], [['if-none-match', '"previous"']]);
  }
  assert.equal((await gateway.fetch(new Request(origin + '/v2-gardens.js?redirect'), env)).status, 503);
  assert.equal((await gateway.fetch(new Request(origin + '/v2-gardens.js', { method: 'POST' }), env)).status, 405);
  assert.equal((await gateway.fetch(new Request(origin + '/v2-gardens.js/extra'), env)).status, 401);
  assert.equal(calls.length, 8);
});

test('Node SQLite and the Cloud Postgres adapter agree on actions, idempotency, privacy and ranking', async t => {
  const f = await fixture(t);
  const actor = await f.register('parity_owner');
  const helper = await f.register('parity_friend');
  await f.befriend(actor, helper);
  async function compare(gameId, endpoint, payload, status = 200, user = actor) {
    const route = path(gameId, endpoint);
    const node = await f.node(route, user, payload);
    const edge = await f.edge(route, user, payload);
    assert.deepEqual(f.errors, []);
    assert.equal(node.status, status, JSON.stringify(node.body));
    assert.equal(edge.status, status, JSON.stringify(edge.body));
    assert.deepEqual(edge.body, node.body, endpoint + ' ' + JSON.stringify(payload));
    return edge.body;
  }
  const farm = 'farm', sky = 'sky-garden';
  const act = (gameId, requestId, action, fields, status, user) =>
    compare(gameId, 'actions', { requestId, action, ...fields }, status, user);
  const job = { slotId: 1 };
  assert.equal((await compare(farm, 'me')).slots.length, 6);
  assert.equal((await compare(sky, 'me')).slots.length, 4);
  await act(farm, 'farm-plant', 'plant', { ...job, cropId: 'radish' });
  await act(farm, 'farm-water', 'water', { ...job, jobId: 'farm-plant' });
  const early = await act(farm, 'farm-early', 'harvest', { ...job, jobId: 'farm-plant' }, 409);
  f.advance(60_000);
  assert.deepEqual(await act(farm, 'farm-early', 'harvest', { ...job, jobId: 'farm-plant' }, 409), early);
  await act(farm, 'farm-harvest', 'harvest', { ...job, jobId: 'farm-plant' });
  const bought = await act(farm, 'farm-buy', 'buy_seed', { cropId: 'carrot' });
  f.advance(1000);
  assert.deepEqual(await act(farm, 'farm-buy', 'buy_seed', { cropId: 'carrot' }), bought);
  assert.equal((await act(farm, 'farm-buy', 'buy_seed', { cropId: 'radish' }, 409)).code, 'GARDEN_REQUEST_CONFLICT');
  await act(farm, 'farm-order', 'fulfill_order', { orderId: 'market_radish' });

  await act(sky, 'sky-plant', 'plant', { ...job, cropId: 'cloudberry' });
  const ownerVisit = 'friends/' + actor.id;
  await compare(sky, ownerVisit, undefined, 200, helper);
  assert.equal((await compare(sky, ownerVisit + '/visit', {}, 200, helper)).visited, true);
  const link = '/games/sky-garden?visit=' + actor.id;
  assert.deepEqual((await f.edge(link, helper)).body, (await f.node(link, helper)).body);
  assert.equal((await f.edge(link + '&visit=' + actor.id, helper)).body.code, 'GARDEN_ROUTE_NOT_FOUND');
  const helped = await act(sky, 'help-water', 'water_friend', { ...job, jobId: 'sky-plant', targetUserId: actor.id }, 200, helper);
  assert.deepEqual(helped.assistance, { points: 1, todayPoints: 1, dailyLimit: 5 });
  assert.equal((await compare(farm, 'me', undefined, 200, helper)).assistance.todayPoints, 1);
  await act(sky, 'sky-bug', 'catch_bug', { ...job, jobId: 'sky-plant' });
  f.advance(90_000);
  const harvested = await act(sky, 'sky-harvest', 'harvest', { ...job, jobId: 'sky-plant' });
  assert.equal(harvested.inventory.find(item => item.itemId === 'crop:cloudberry').quantity, 2);
  const upgraded = await act(sky, 'sky-upgrade', 'upgrade_pot', job);
  assert.equal(upgraded.slots[0].pot.level, 2);
  for (const db of [f.db, f.nodeDb]) {
    db.prepare("UPDATE garden_inventory SET quantity=300 WHERE actor_id=? AND game_id=? AND item_id='gold'").run(actor.id, sky);
  }
  assert.equal((await act(sky, 'sky-tier-skip', 'unlock_tier', { tier: 4 }, 409)).code, 'GARDEN_TIER_LOCKED');
  for (const tier of [2, 3, 4]) {
    const expanded = await act(sky, 'sky-tier-' + tier, 'unlock_tier', tier === 2 ? {} : { tier });
    assert.equal(expanded.slots.length, tier * 4);
    assert.equal(expanded.tiers[tier - 1].unlocked, true);
  }
  for (const [level, quality] of [[3, 'silver_cloud'], [4, 'jade'], [5, 'golden_paradise']]) {
    const leveled = await act(sky, 'sky-pot-' + level, 'upgrade_pot', job);
    assert.equal(leveled.slots[0].pot.level, level);
    assert.equal(leveled.slots[0].pot.quality, quality);
  }
  assert.equal((await compare(sky, 'leaderboard?scope=friends')).entries.length, 2);
  await act(sky, 'sky-hide', 'update_privacy', { allowFriendVisit: false });
  assert.equal((await compare(sky, ownerVisit, undefined, 404, helper)).code, 'GARDEN_FRIEND_NOT_FOUND');
  assert.equal((await f.edge(link, helper)).status, 404);
  assert.equal((await compare(sky, 'leaderboard', undefined, 200, helper)).entries.length, 1);

  for (const table of ['profiles', 'inventory', 'slots', 'jobs', 'commands', 'ledger', 'outbox', 'weekly_scores', 'order_claims']) {
    const readRows = db => db.prepare('SELECT * FROM garden_' + table + ' ORDER BY 1,2,3').all();
    assert.deepEqual(readRows(f.db), readRows(f.nodeDb), table);
  }
  assert.ok(f.trace.some(sql => /kinnect_gardens\.garden_profiles .*FOR UPDATE/.test(sql)));
  assert.ok(f.trace.some(sql => /kinnect_core\.users .*FOR NO KEY UPDATE/.test(sql)));
  assert.equal(f.open.size, 0);
});

test('cloud garden invites persist in direct and group Chat and shares require an earned milestone', async t => {
  const f = await fixture(t);
  const actor = await f.register('cloud_host');
  const friend = await f.register('cloud_guest');
  const invite = path('farm', 'invite'), share = path('farm', 'share');
  const direct = { targetUserId: friend.id };
  const milestone = { milestoneId: 'first_harvest' };
  assert.equal((await f.edge(invite, actor, direct)).body.code, 'GARDEN_FRIEND_NOT_FOUND');
  assert.equal((await f.edge(share, actor, milestone)).body.code, 'GARDEN_MILESTONE_NOT_ACHIEVED');
  const tierMilestone = { milestoneId: 'sky_tier_2' };
  assert.equal((await f.edge(share, actor, tierMilestone)).body.code, 'GARDEN_INVALID_MILESTONE');
  for (const [request, db] of [[f.edge, f.db], [f.node, f.nodeDb]]) {
    assert.equal((await request(path('sky-garden', 'me'), actor)).body.slots.length, 4);
    const skyShare = path('sky-garden', 'share');
    assert.equal((await request(skyShare, actor, tierMilestone)).body.code, 'GARDEN_MILESTONE_NOT_ACHIEVED');
    db.prepare("INSERT INTO garden_inventory VALUES (?, 'sky-garden', 'gold', 14)").run(actor.id);
    const unlocked = await request(path('sky-garden', 'actions'), actor, { action: 'unlock_tier', requestId: 'milestone-tier' });
    assert.equal(unlocked.status, 200);
    assert.equal((await request(skyShare, actor, tierMilestone)).status, 201);
  }

  await f.befriend(actor, friend);
  f.db.prepare("UPDATE users SET profile=? WHERE id=?").run('{"dm_mode":"nobody"}', friend.id);
  assert.equal((await f.edge(invite, actor, direct)).body.code, 'GARDEN_INVITE_DM_DISABLED');
  f.db.prepare("UPDATE users SET profile='{}' WHERE id=?").run(friend.id);
  const first = await f.edge(invite, actor, direct);
  assert.deepEqual(f.errors, []);
  assert.equal(first.status, 201, JSON.stringify(first.body));
  const deepLink = '/games/farm?visit=' + actor.id;
  assert.equal(first.body.deepLink, deepLink);
  assert.equal((await f.edge(deepLink, friend)).status, 200);
  const message = f.chat.db.prepare('SELECT sender_id, body FROM chat_messages WHERE id=?').get(first.body.messageId);
  assert.equal(message.sender_id, actor.id);
  assert.ok(message.body.endsWith(origin + deepLink));
  assert.equal(f.db.prepare("SELECT ref FROM notifications WHERE kind='message' AND user_id=?").get(friend.id).ref, first.body.messageId);

  const groupId = 'garden_group';
  const group = { groupId };
  f.chat.db.prepare("INSERT INTO chat_conversations(id, kind, created_by, created_at) VALUES (?, 'group', ?, ?)").run(groupId, actor.id, start);
  const addMember = f.chat.db.prepare('INSERT INTO chat_members(conversation_id, user_id, joined_at) VALUES (?, ?, ?)');
  assert.equal((await f.edge(invite, actor, group)).body.code, 'GARDEN_GROUP_NOT_FOUND');
  addMember.run(groupId, actor.id, start);
  assert.equal((await f.edge(invite, actor, group)).body.code, 'GARDEN_INVITE_NO_RECIPIENTS');
  addMember.run(groupId, friend.id, start);
  const inGroup = await f.edge(invite, actor, group);
  assert.equal(inGroup.status, 201, JSON.stringify(inGroup.body));
  assert.equal(f.chat.db.prepare('SELECT conversation_id FROM chat_messages WHERE id=?').get(inGroup.body.messageId).conversation_id, groupId);
  f.chat.db.prepare('UPDATE chat_members SET left_at=? WHERE user_id=?').run(start, friend.id);
  assert.equal((await f.edge(invite, actor, group)).body.code, 'GARDEN_INVITE_NO_RECIPIENTS');

  const act = (requestId, action, fields) => f.edge(path('farm', 'actions'), actor, { requestId, action, ...fields });
  assert.equal((await act('plant-share', 'plant', { cropId: 'radish', slotId: 1 })).status, 200);
  assert.equal((await act('water-share', 'water', { jobId: 'plant-share', slotId: 1 })).status, 200);
  f.advance(60_000);
  assert.equal((await act('harvest-share', 'harvest', { jobId: 'plant-share', slotId: 1 })).status, 200);
  const published = await f.edge(share, actor, milestone);
  assert.equal(published.status, 201, JSON.stringify(published.body));
  const post = f.db.prepare('SELECT * FROM feed_snapshot WHERE id=?').get(published.body.id);
  assert.equal(post.author_id, actor.id);
  assert.equal(post.visibility, 'public');
  assert.equal(JSON.parse(post.data).category, 'community');
  assert.equal((await f.edge(share, friend, milestone)).status, 403);
  assert.deepEqual(f.errors, []);
});

test('cloud transaction rolls back a failed harvest and concurrent retries award it once', async t => {
  const f = await fixture(t);
  const actor = await f.register('cloud_retry');
  const actions = path('farm', 'actions');
  const act = (requestId, action, fields) => f.edge(actions, actor, { requestId, action, slotId: 1, ...fields });
  assert.equal((await act('retry-plant', 'plant', { cropId: 'radish' })).status, 200);
  assert.equal((await act('retry-water', 'water', { jobId: 'retry-plant' })).status, 200);
  f.advance(60_000);

  f.db.exec(`CREATE TEMP TRIGGER reject_revision BEFORE INSERT ON garden_outbox
    WHEN NEW.kind='garden-updated' BEGIN SELECT RAISE(ABORT, 'test rollback'); END`);
  assert.equal((await act('retry-harvest', 'harvest', { jobId: 'retry-plant' })).status, 503);
  assert.equal(f.trace.at(-1), 'ROLLBACK');
  assert.equal(f.db.prepare("SELECT harvested_at_ms FROM garden_jobs WHERE job_id='retry-plant'").get().harvested_at_ms, null);
  assert.equal(f.db.prepare("SELECT COUNT(*) AS n FROM garden_ledger WHERE request_id='retry-harvest'").get().n, 0);
  f.db.exec('DROP TRIGGER reject_revision');

  const harvest = () => act('retry-harvest', 'harvest', { jobId: 'retry-plant' });
  const [first, retry] = await Promise.all([harvest(), harvest()]);
  assert.equal(first.status, 200);
  assert.equal(retry.status, 200);
  assert.deepEqual(first.body, retry.body);
  assert.equal(first.body.inventory.find(item => item.itemId === 'gold').quantity, 5);
  assert.equal(f.db.prepare('SELECT score FROM garden_weekly_scores').get().score, 1);
  assert.equal(f.errors.length, 1);
  assert.match(f.errors[0].error, /test rollback/);
  assert.equal(f.open.size, 0);
});
