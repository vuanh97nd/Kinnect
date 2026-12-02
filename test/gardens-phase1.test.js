import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { statSync } from 'node:fs';
import { test } from 'node:test';
import { WebSocket } from 'ws';
import { createApp } from '../server.js';

const startMs = Date.parse('2026-12-02T00:00:00Z');
const flags = { KINNECT_GAME_FARM_ENABLED: '1', KINNECT_GAME_SKY_GARDEN_ENABLED: '1' };

async function startApp(t, env = flags) {
  let now = startMs;
  const { server, wss, social } = createApp({ gardenEnv: env, gardenClock: () => now });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const origin = 'http://127.0.0.1:' + server.address().port;
  t.after(async () => {
    const closed = new Promise(resolve => server.close(resolve));
    for (const client of wss.clients) client.terminate();
    await new Promise(resolve => wss.close(resolve));
    await closed;
    social.close();
  });

  async function request(path, cookie, payload) {
    const headers = { Origin: origin, ...(cookie && { Cookie: cookie }) };
    const response = await fetch(origin + path, payload === undefined ? { headers } : {
      method: 'POST', headers: { ...headers, 'Content-Type': 'application/json' }, body: JSON.stringify(payload)
    });
    return { status: response.status, body: await response.json(), headers: response.headers };
  }

  return {
    origin, db: social.db, request, setTime: time => { now = time; },
    async register(username, name = username) {
      const result = await request('/api/register', null, {
        username, name, password: 'password123', agree18: true, acceptPrivacyNotice: true
      });
      assert.equal(result.status, 200);
      return { id: result.body.user.id, cookie: result.headers.get('set-cookie').split(';')[0] };
    }
  };
}

function garden(app, owner, gameId) {
  const base = '/api/games/gardens/' + gameId;
  const post = payload => app.request(base + '/actions', owner.cookie, payload);
  return {
    post,
    me: async () => (await app.request(base + '/me', owner.cookie)).body,
    leaderboard: () => app.request(base + '/leaderboard?scope=friends', owner.cookie),
    async act(action, requestId, fields = {}, expected = 200) {
      const result = await post({ action, requestId, ...fields });
      assert.equal(result.status, expected, JSON.stringify(result.body));
      return result.body;
    }
  };
}

const quantity = (state, itemId) => state.inventory.find(item => item.itemId === itemId)?.quantity ?? 0;
const slot = (state, slotId) => state.slots.find(item => item.slotId === slotId);

async function grow(app, game, prefix, cropId, slotId = 1) {
  const planted = await game.act('plant', prefix, { cropId, slotId });
  const job = slot(planted, slotId).job;
  await game.act('water', prefix + '-water', { slotId, jobId: job.jobId });
  app.setTime(job.readyAtMs);
  return game.act('harvest', prefix + '-harvest', { slotId, jobId: job.jobId });
}

test('farm buys and grows three crops, runs timed stations, and pays each NPC order once', async t => {
  const app = await startApp(t);
  const owner = await app.register('farm_mvp');
  const farm = garden(app, owner, 'farm');
  const initial = await farm.me();
  assert.deepEqual(initial.seedShop.map(({ cropId, priceGold }) => [cropId, priceGold]), [
    ['radish', 2], ['carrot', 3], ['corn', 4]
  ]);
  assert.deepEqual(Object.values(initial.stations).map(({ slotId, job }) => [slotId, job]), [[101, null], [102, null]]);
  assert.equal((await farm.act('buy_seed', 'unfunded', { cropId: 'carrot' }, 409)).code, 'GARDEN_INSUFFICIENT_GOLD');
  assert.equal((await farm.act('buy_seed', 'negative', { cropId: 'carrot', quantity: -1 }, 400)).code, 'GARDEN_INVALID_ACTION');
  assert.equal((await farm.act('start_craft', 'missing-all', {}, 409)).code, 'GARDEN_INSUFFICIENT_ITEMS');

  const radish = await grow(app, farm, 'radish-1', 'radish');
  assert.equal(quantity(radish, 'crop:radish'), 1);
  const missingCarrot = await farm.act('start_craft', 'missing-carrot', {}, 409);
  assert.equal(missingCarrot.code, 'GARDEN_INSUFFICIENT_ITEMS');
  assert.equal(quantity(await farm.me(), 'crop:radish'), 1);
  assert.equal(app.db.prepare("SELECT count(*) AS n FROM garden_ledger WHERE request_id='missing-carrot'").get().n, 0);

  const buy = await farm.act('buy_seed', 'buy-carrot', { cropId: 'carrot' });
  assert.equal(quantity(buy, 'gold'), 2);
  assert.equal(quantity(buy, 'seed:carrot'), 1);
  assert.deepEqual(await farm.act('buy_seed', 'buy-carrot', { cropId: 'carrot' }), buy);
  assert.equal((await farm.act('buy_seed', 'buy-carrot', { cropId: 'carrot', quantity: 2 }, 409)).code, 'GARDEN_REQUEST_CONFLICT');

  const carrot = await grow(app, farm, 'carrot-1', 'carrot', 2);
  assert.equal(quantity(carrot, 'crop:carrot'), 1);
  const cornBuy = await farm.act('buy_seed', 'buy-corn', { cropId: 'corn', quantity: 2 });
  assert.equal(quantity(cornBuy, 'seed:corn'), 2);
  assert.equal(quantity(cornBuy, 'gold'), 2);
  const corn = await grow(app, farm, 'corn-1', 'corn', 2);
  assert.equal(quantity(corn, 'crop:corn'), 1);
  assert.equal(quantity(corn, 'gold'), 13);

  const fed = await farm.act('feed_animal', 'feed', { slotId: 101 });
  assert.equal(quantity(fed, 'crop:corn'), 0);
  const animal = fed.stations.animal.job;
  assert.equal(animal.kind, 'animal');
  assert.equal(animal.readyAtMs, fed.serverNowMs + 3_600_000);
  assert.equal((await farm.act('feed_animal', 'busy-animal', {}, 409)).code, 'GARDEN_SLOT_OCCUPIED');

  const started = await farm.act('start_craft', 'craft');
  assert.equal(quantity(started, 'crop:radish'), 0);
  assert.equal(quantity(started, 'crop:carrot'), 0);
  const craft = started.stations.craft.job;
  assert.equal(craft.kind, 'craft');
  assert.equal(craft.readyAtMs, started.serverNowMs + 1_800_000);
  assert.equal((await farm.act('harvest', 'station-as-crop', { slotId: 102, jobId: craft.jobId }, 400)).code, 'GARDEN_INVALID_ACTION');

  for (const [kind, job, itemId] of [
    ['craft', craft, 'product:vegetable_soup'], ['animal', animal, 'animal:egg']
  ]) {
    const action = 'collect_' + kind;
    app.setTime(job.readyAtMs - 1);
    const early = await farm.act(action, kind + '-early', { jobId: job.jobId }, 409);
    assert.equal(early.code, 'GARDEN_NOT_READY');
    assert.equal(early.readyAtMs, job.readyAtMs);
    app.setTime(job.readyAtMs);
    assert.deepEqual(await farm.act(action, kind + '-early', { jobId: job.jobId }, 409), early);
    const collected = await farm.act(action, kind + '-collect', { jobId: job.jobId });
    assert.equal(quantity(collected, itemId), 1);
    assert.equal(collected.stations[kind].job, null);
    assert.deepEqual(await farm.act(action, kind + '-collect', { jobId: job.jobId }), collected);
    assert.equal((await farm.act(action, kind + '-again', { jobId: job.jobId }, 409)).code, 'GARDEN_JOB_CHANGED');
  }

  const stock = await grow(app, farm, 'radish-2', 'radish');
  assert.equal(stock.orders.find(order => order.orderId === 'market_radish').canFulfill, true);
  const orders = [
    { action: 'fulfill_order', requestId: 'order-a', orderId: 'market_radish' },
    { action: 'fulfill-order', requestId: 'order-b', orderId: 'market_radish' }
  ];
  const deliveries = await Promise.all(orders.map(farm.post));
  assert.deepEqual(deliveries.map(result => result.status).sort(), [200, 409]);
  const winner = deliveries.findIndex(result => result.status === 200);
  const receipt = deliveries[winner];
  assert.equal(deliveries[1 - winner].body.code, 'GARDEN_ORDER_FULFILLED');
  assert.equal(quantity(receipt.body, 'crop:radish'), 0);
  assert.equal(quantity(receipt.body, 'gold'), quantity(stock, 'gold') + 9);
  assert.equal(receipt.body.xp, 3);
  assert.deepEqual((await farm.post(orders[winner])).body, receipt.body);
  const replenished = await grow(app, farm, 'radish-3', 'radish');
  assert.equal((await farm.act('fulfill_order', 'order-again', { orderId: 'market_radish' }, 409)).code, 'GARDEN_ORDER_FULFILLED');
  assert.deepEqual(await farm.me(), replenished);

  const partial = await grow(app, farm, 'carrot-2', 'carrot');
  const basket = { orderId: 'harvest_basket' };
  assert.equal((await farm.act('fulfill_order', 'basket-missing', basket, 409)).code, 'GARDEN_INSUFFICIENT_ITEMS');
  assert.deepEqual(await farm.me(), partial);
  const basketStock = await grow(app, farm, 'corn-2', 'corn');
  const fulfilled = await farm.act('fulfill_order', 'basket-complete', basket);
  assert.equal(quantity(fulfilled, 'crop:corn'), 0);
  assert.equal(quantity(fulfilled, 'crop:carrot'), 0);
  assert.equal(quantity(fulfilled, 'gold'), quantity(basketStock, 'gold') + 20);
  assert.equal(fulfilled.xp, 10);
  assert.ok(fulfilled.orders.every(order => order.fulfilled && !order.canFulfill));
  assert.ok(fulfilled.inventory.every(item => item.quantity >= 0));
  assert.throws(() => app.db.prepare("UPDATE garden_inventory SET quantity=-1 WHERE item_id='gold'").run(), /CHECK constraint/);
  assert.equal(app.db.prepare('SELECT COUNT(*) AS n FROM garden_order_claims WHERE actor_id=?').get(owner.id).n, 2);
  assert.equal(quantity(await garden(app, owner, 'sky-garden').me(), 'gold'), 0);
});

test('sky garden unlocks a second tier and applies pot and bug effects at server maturity', async t => {
  const app = await startApp(t);
  const owner = await app.register('sky_mvp', 'Vườn Mây');
  const sky = garden(app, owner, 'sky-garden');
  const initial = await sky.me();
  assert.deepEqual(initial.tiers.map(({ tier, unlocked }) => [tier, unlocked]), [[1, true], [2, false]]);
  assert.deepEqual(initial.slots.map(({ tier }) => tier), [1, 1]);
  assert.deepEqual(initial.seedShop.map(({ cropId, name, priceGold }) => [cropId, name, priceGold]), [
    ['cloudberry', 'Quả mây', 2]
  ]);
  assert.equal(slot(initial, 1).pot.quality, 'terracotta');
  assert.equal((await sky.act('plant', 'locked-plant', { slotId: 3, cropId: 'cloudberry' }, 409)).code, 'GARDEN_SLOT_LOCKED');
  assert.equal((await sky.act('unlock_tier', 'locked-tier', { tier: 2 }, 409)).code, 'GARDEN_INSUFFICIENT_GOLD');
  assert.equal((await sky.act('buy_seed', 'wrong-crop', { cropId: 'radish', quantity: 1 }, 400)).code, 'GARDEN_INVALID_ACTION');
  assert.equal((await sky.act('buy_seed', 'unfunded', { cropId: 'cloudberry', quantity: 1 }, 409)).code, 'GARDEN_INSUFFICIENT_GOLD');

  const first = await grow(app, sky, 'base-1', 'cloudberry');
  assert.equal(quantity(first, 'crop:cloudberry'), 1);
  await grow(app, sky, 'base-2', 'cloudberry');
  const leaderboard = await sky.leaderboard();
  assert.equal(leaderboard.status, 200);
  assert.deepEqual(leaderboard.body.entries, [
    { rank: 1, userId: owner.id, name: 'Vườn Mây', username: 'sky_mvp', score: 2 }
  ]);
  const unlocked = await sky.act('unlock_tier', 'tier-2', { tier: 2 });
  assert.deepEqual(unlocked.slots.map(({ slotId, tier }) => [slotId, tier]), [[1, 1], [2, 1], [3, 2], [4, 2]]);
  assert.equal(unlocked.tiers[1].unlocked, true);
  assert.equal(quantity(unlocked, 'gold'), 0);
  assert.deepEqual(await sky.act('unlock_tier', 'tier-2', { tier: 2 }), unlocked);
  assert.equal((await sky.act('unlock_tier', 'tier-again', { tier: 2 }, 409)).code, 'GARDEN_TIER_UNLOCKED');

  await grow(app, sky, 'base-tier-2', 'cloudberry', 3);
  const ceramic = await sky.act('upgrade-pot', 'ceramic', { slotId: 3 });
  assert.equal(slot(ceramic, 3).pot.quality, 'ceramic');
  assert.equal(slot(ceramic, 3).pot.growthPercent, 85);
  assert.equal(slot(ceramic, 3).pot.upgradeCostGold, 14);
  const planted = await sky.act('plant', 'ceramic-plant', { slotId: 3, cropId: 'cloudberry' });
  const job = slot(planted, 3).job;
  assert.equal(job.readyAtMs - job.plantedAtMs, 76_500);
  assert.equal(job.hasBug, true);
  assert.equal(slot(planted, 3).pot.canUpgrade, false);
  assert.equal((await sky.act('upgrade_pot', 'occupied', { slotId: 3 }, 409)).code, 'GARDEN_SLOT_OCCUPIED');
  const jobRef = { slotId: 3, jobId: job.jobId };
  const caught = await sky.act('catch-bug', 'catch', jobRef);
  assert.equal(slot(caught, 3).job.hasBug, false);
  assert.equal(slot(caught, 3).job.bugCaught, true);
  assert.deepEqual(await sky.act('catch-bug', 'catch', jobRef), caught);
  assert.equal((await sky.act('catch_bug', 'catch-again', jobRef, 409)).code, 'GARDEN_NO_BUG');
  await sky.act('water', 'ceramic-water', jobRef);
  app.setTime(job.readyAtMs - 1);
  assert.equal((await sky.act('harvest', 'ceramic-early', jobRef, 409)).code, 'GARDEN_NOT_READY');
  app.setTime(job.readyAtMs);
  const ceramicHarvest = await sky.act('harvest', 'ceramic-harvest', jobRef);
  assert.equal(quantity(ceramicHarvest, 'crop:cloudberry') - quantity(ceramic, 'crop:cloudberry'), 2);

  await grow(app, sky, 'base-4', 'cloudberry', 4);
  const silver = await sky.act('upgrade_pot', 'silver', { slotId: 3 });
  assert.equal(slot(silver, 3).pot.quality, 'silver_cloud');
  assert.equal(slot(silver, 3).pot.bonusYield, 1);
  assert.equal(slot(silver, 3).pot.canUpgrade, false);
  assert.equal((await sky.act('upgrade_pot', 'max-pot', { slotId: 3 }, 409)).code, 'GARDEN_POT_MAX_LEVEL');
  const silverHarvest = await grow(app, sky, 'silver-plant', 'cloudberry', 3);
  assert.equal(quantity(silverHarvest, 'crop:cloudberry') - quantity(silver, 'crop:cloudberry'), 2);
  assert.equal(silverHarvest.serverNowMs - silver.serverNowMs, 90_000);

  const full = await sky.act('plant', 'silver-with-bug', { slotId: 3, cropId: 'cloudberry' });
  const fullRef = { slotId: 3, jobId: 'silver-with-bug' };
  await sky.act('catch_bug', 'silver-catch', fullRef);
  await sky.act('water', 'silver-water', fullRef);
  app.setTime(slot(full, 3).job.readyAtMs);
  const harvest = await sky.act('harvest', 'silver-harvest', fullRef);
  assert.equal(quantity(harvest, 'crop:cloudberry') - quantity(full, 'crop:cloudberry'), 3);
  assert.equal(slot(harvest, 3).job, null);

  const purchase = await sky.act('buy_seed', 'buy-cloudberry', { cropId: 'cloudberry', quantity: 1 });
  assert.equal(quantity(purchase, 'gold'), quantity(harvest, 'gold') - initial.seedShop[0].priceGold);
  assert.equal(quantity(purchase, 'seed:cloudberry'), quantity(harvest, 'seed:cloudberry') + 1);
  assert.deepEqual(await sky.act('buy_seed', 'buy-cloudberry', { cropId: 'cloudberry', quantity: 1 }), purchase);
});

async function observeSocket(app, user) {
  const ws = new WebSocket(app.origin.replace('http:', 'ws:'), { headers: { Cookie: user.cookie, Origin: app.origin } });
  const events = [];
  ws.on('message', data => {
    const event = JSON.parse(data);
    if (event.type === 'garden-updated') events.push(event);
  });
  await once(ws, 'open');
  return {
    events,
    async flush() {
      const pong = once(ws, 'pong');
      ws.ping();
      await pong;
    }
  };
}

test('only authenticated owner sockets receive a garden-updated event per committed command', { timeout: 5000 }, async t => {
  const app = await startApp(t);
  const owner = await app.register('mvp_owner');
  const other = await app.register('mvp_viewer');
  const farm = garden(app, owner, 'farm');
  const sky = garden(app, owner, 'sky-garden');
  const [first, second, unrelated] = await Promise.all([
    observeSocket(app, owner), observeSocket(app, owner), observeSocket(app, other)
  ]);
  const plant = { action: 'plant', requestId: 'socket-farm', cropId: 'radish', slotId: 1 };
  const result = await farm.post(plant);
  assert.equal(result.status, 200);
  assert.deepEqual(await farm.post(plant), result);
  await farm.act('harvest', 'socket-early', { slotId: 1, jobId: 'socket-farm' }, 409);
  app.db.exec("CREATE TEMP TRIGGER stop_garden_event BEFORE INSERT ON garden_outbox BEGIN SELECT RAISE(ABORT, 'outbox'); END");
  assert.equal((await farm.post({ action: 'water', requestId: 'socket-water', slotId: 1, jobId: 'socket-farm' })).status, 500);
  app.db.exec('DROP TRIGGER stop_garden_event');
  assert.equal((await farm.me()).revision, 1);
  assert.equal(slot(await farm.me(), 1).job.wateredAtMs, null);
  await farm.act('water', 'socket-water', { slotId: 1, jobId: 'socket-farm' });
  await sky.act('plant', 'socket-sky', { cropId: 'cloudberry', slotId: 1 });
  await sky.act('catch_bug', 'socket-catch', { slotId: 1, jobId: 'socket-sky' });
  await Promise.all([first.flush(), second.flush(), unrelated.flush()]);

  const expected = [
    { type: 'garden-updated', gameId: 'farm', ownerId: owner.id, revision: 1 },
    { type: 'garden-updated', gameId: 'farm', ownerId: owner.id, revision: 2 },
    { type: 'garden-updated', gameId: 'sky-garden', ownerId: owner.id, revision: 1 },
    { type: 'garden-updated', gameId: 'sky-garden', ownerId: owner.id, revision: 2 }
  ];
  assert.deepEqual(first.events, expected);
  assert.deepEqual(second.events, expected);
  assert.deepEqual(unrelated.events, []);
  const outbox = app.db.prepare("SELECT event_json FROM garden_outbox WHERE kind='garden-updated' ORDER BY rowid").all();
  assert.deepEqual(outbox.map(row => JSON.parse(row.event_json)), expected);
});

test('garden assets are served with GET and HEAD while the gameplay flags are off', async t => {
  const app = await startApp(t, {});
  for (const [file, type, marker] of [
    ['v2-games.js', 'text/javascript', /import\("\.\/v2-gardens\.js\?v=[0-9a-f]+"\)/],
    ['v2-gardens.js', 'text/javascript', /export function mountGarden/],
    ['v2-gardens.css', 'text/css', /\.garden-slot/]
  ]) {
    const url = app.origin + '/' + file;
    const response = await fetch(url);
    assert.equal(response.status, 200);
    assert.equal(response.headers.get('content-type'), type + '; charset=utf-8');
    assert.match(await response.text(), marker);
    const head = await fetch(url, { method: 'HEAD' });
    assert.equal(head.status, 200);
    assert.equal(head.headers.get('content-type'), type + '; charset=utf-8');
    assert.equal(await head.text(), '');
  }

  const owner = await app.register('mvp_flags_off');
  for (const gameId of ['farm', 'sky-garden']) {
    const result = await app.request('/api/games/gardens/' + gameId + '/me', owner.cookie);
    assert.equal(result.status, 404);
    assert.equal(result.body.code, 'GARDEN_DISABLED');
  }
  assert.ok(statSync(new URL('../public/v2.js', import.meta.url)).size < 317440);
});

test('SQLite upgrades a Phase 0 database and preserves its active crop and saved command', async t => {
  const app = await startApp(t);
  const owner = await app.register('mvp_existing');
  const sky = garden(app, owner, 'sky-garden');
  app.db.exec(`
    CREATE TABLE garden_profiles (
      actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      game_id TEXT NOT NULL, version INTEGER NOT NULL DEFAULT 0, created_at_ms INTEGER NOT NULL,
      PRIMARY KEY (actor_id, game_id)
    ) STRICT;
    CREATE TABLE garden_slots (
      actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      game_id TEXT NOT NULL, slot_id INTEGER NOT NULL, job_id TEXT,
      PRIMARY KEY (actor_id, game_id, slot_id)
    ) STRICT;
    CREATE TABLE IF NOT EXISTS garden_jobs (
      actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      game_id TEXT NOT NULL CHECK (game_id IN ('farm', 'sky-garden')),
      job_id TEXT NOT NULL,
      slot_id INTEGER NOT NULL CHECK (slot_id > 0),
      crop_id TEXT NOT NULL,
      planted_at_ms INTEGER NOT NULL,
      ready_at_ms INTEGER NOT NULL CHECK (ready_at_ms >= planted_at_ms),
      watered_at_ms INTEGER CHECK (watered_at_ms >= planted_at_ms),
      harvested_at_ms INTEGER CHECK (
        harvested_at_ms IS NULL OR (harvested_at_ms >= ready_at_ms AND watered_at_ms IS NOT NULL AND harvested_at_ms >= watered_at_ms)
      ),
      PRIMARY KEY (actor_id, game_id, job_id)
    ) STRICT;
    CREATE UNIQUE INDEX garden_jobs_active_slot
      ON garden_jobs (actor_id, game_id, slot_id) WHERE harvested_at_ms IS NULL;
    CREATE TABLE garden_commands (
      actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      game_id TEXT NOT NULL, request_id TEXT NOT NULL, payload_hash TEXT NOT NULL,
      status INTEGER NOT NULL, response_json TEXT NOT NULL, created_at_ms INTEGER NOT NULL,
      UNIQUE (actor_id, game_id, request_id)
    ) STRICT;
  `);
  app.db.exec(`
    CREATE TABLE garden_outbox (
      actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      game_id TEXT NOT NULL, version INTEGER NOT NULL, event_json TEXT NOT NULL,
      created_at_ms INTEGER NOT NULL, published_at_ms INTEGER,
      PRIMARY KEY (actor_id, game_id, version)
    ) STRICT;
    CREATE INDEX garden_outbox_pending ON garden_outbox (created_at_ms)
      WHERE published_at_ms IS NULL;
  `);
  const key = [owner.id, 'sky-garden'];
  const revision = { type: 'garden-updated', gameId: 'sky-garden', ownerId: owner.id, revision: 1 };
  app.db.prepare('INSERT INTO garden_outbox VALUES (?, ?, 1, ?, ?, NULL)').run(...key, JSON.stringify(revision), startMs);
  const action = { action: 'plant', cropId: 'cloudberry', slotId: 1 };
  const job = { jobId: 'legacy', cropId: 'cloudberry', plantedAtMs: startMs, readyAtMs: startMs + 90_000, wateredAtMs: null };
  const previous = {
    gameId: 'sky-garden', version: 1, serverNowMs: startMs, slots: [{ slotId: 1, job }, { slotId: 2, job: null }],
    inventory: [{ itemId: 'seed:cloudberry', quantity: 0 }]
  };
  app.db.prepare('INSERT INTO garden_profiles VALUES (?, ?, 1, ?)').run(...key, startMs);
  app.db.prepare('INSERT INTO garden_slots VALUES (?, ?, 1, ?), (?, ?, 2, NULL)').run(...key, job.jobId, ...key);
  app.db.prepare('INSERT INTO garden_jobs VALUES (?, ?, ?, 1, ?, ?, ?, NULL, NULL)')
    .run(...key, job.jobId, job.cropId, job.plantedAtMs, job.readyAtMs);
  app.db.prepare('INSERT INTO garden_commands VALUES (?, ?, ?, ?, 200, ?, ?)')
    .run(...key, job.jobId, createHash('sha256').update(JSON.stringify(action)).digest('hex'), JSON.stringify(previous), startMs);

  const state = await sky.me();
  assert.equal(state.revision, 1);
  assert.deepEqual(state.privacy, { allowFriendVisit: true, allowFriendHelpHarvest: true, gardenPushEnabled: true });
  const outbox = app.db.prepare('SELECT dedupe_key, kind, event_json, due_at_ms FROM garden_outbox ORDER BY rowid').all();
  assert.deepEqual(outbox.map(row => ({ ...row, event_json: JSON.parse(row.event_json) })), [
    { dedupe_key: 'revision:1', kind: 'garden-updated', event_json: revision, due_at_ms: null },
    { dedupe_key: 'crop:legacy:' + job.readyAtMs, kind: 'crop_ready', event_json: { type: 'crop_ready', jobId: 'legacy' }, due_at_ms: job.readyAtMs }
  ]);
  assert.equal(slot(state, 1).pot.quality, 'terracotta');
  assert.deepEqual(slot(state, 1).job, { ...job, kind: 'crop', hasBug: false, bugCaught: false });
  assert.deepEqual(await sky.act(action.action, job.jobId, { cropId: action.cropId, slotId: action.slotId }), previous);
  assert.throws(() => app.db.prepare("UPDATE garden_jobs SET harvested_at_ms=ready_at_ms WHERE job_id='legacy'").run(), /CHECK constraint/);
  assert.throws(() => app.db.prepare(`
    INSERT INTO garden_jobs (actor_id, game_id, job_id, slot_id, crop_id, planted_at_ms, ready_at_ms)
    VALUES (?, ?, 'duplicate', 1, 'cloudberry', ?, ?)
  `).run(...key, startMs, job.readyAtMs), /UNIQUE constraint/);
  await sky.act('water', 'legacy-water', { jobId: job.jobId, slotId: 1 });
  app.setTime(job.readyAtMs);
  const harvested = await sky.act('harvest', 'legacy-harvest', { jobId: job.jobId, slotId: 1 });
  assert.equal(quantity(harvested, 'seed:cloudberry'), 1);
  assert.equal(quantity(harvested, 'crop:cloudberry'), 1);
  assert.equal(harvested.revision, 3);
});
