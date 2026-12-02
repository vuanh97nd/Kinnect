import assert from 'node:assert/strict';
import { once } from 'node:events';
import { test } from 'node:test';
import { WebSocket } from 'ws';
import { createApp } from '../server.js';

const startMs = Date.parse('2026-12-02T00:00:00Z');
const dayMs = 86_400_000;

async function fixture(t, sendPush) {
  let now = startMs;
  const pushes = [];
  const app = createApp({
    gardenEnv: { KINNECT_GAME_FARM_ENABLED: '1', KINNECT_GAME_SKY_GARDEN_ENABLED: '1' },
    gardenClock: () => now,
    gardenPushSender: sendPush ?? ((userId, payload) => pushes.push({ userId, ...payload }))
  });
  app.server.listen(0, '127.0.0.1');
  await once(app.server, 'listening');
  t.after(async () => {
    const done = new Promise(resolve => app.server.close(resolve));
    for (const socket of app.wss.clients) socket.terminate();
    await new Promise(resolve => app.wss.close(resolve));
    await done;
    app.social.close();
  });
  const origin = 'http://127.0.0.1:' + app.server.address().port;
  async function request(user, path, data, method = data === undefined ? 'GET' : 'POST') {
    const response = await fetch(origin + path, {
      method,
      headers: { Origin: origin, ...(user ? { Cookie: user.cookie } : {}), ...(method !== 'GET' ? { 'Content-Type': 'application/json' } : {}) },
      body: data === undefined ? undefined : JSON.stringify(data)
    });
    return { status: response.status, body: await response.json(), cookie: response.headers.get('set-cookie')?.split(';')[0] };
  }
  async function register(username) {
    const result = await request(null, '/api/register', {
      username, name: username, password: 'password123', agree18: true, acceptPrivacyNotice: true
    });
    assert.equal(result.status, 200);
    return { id: result.body.user.id, cookie: result.cookie };
  }
  const owner = await register('garden_host');
  const guest = await register('garden_guest');
  const userPath = user => '/api/users/' + user.id;
  async function befriend() {
    assert.equal((await request(guest, userPath(owner) + '/friend-request', {})).status, 200);
    assert.equal((await request(owner, userPath(guest) + '/friend-request/respond', { action: 'accept' })).status, 200);
  }
  async function unfriend() {
    assert.equal((await request(guest, userPath(owner) + '/friendship', undefined, 'DELETE')).status, 200);
  }

  function mode(gameId, cropId) {
    const base = '/api/games/gardens/' + gameId;
    const action = (user, requestId, action, fields) => request(user, base + '/actions', { action, requestId, ...fields });
    async function act(user, requestId, actionName, fields) {
      const result = await action(user, requestId, actionName, fields);
      assert.equal(result.status, 200, JSON.stringify(result.body));
      return result.body;
    }
    const job = (user, actionName, jobId, slotId = 1) => act(user, actionName + '-' + jobId, actionName, { jobId, slotId });
    return {
      base, action, act, job,
      plant: (id, slotId = 1) => act(owner, id, 'plant', { slotId, cropId }),
      me: async user => (await request(user, base + '/me')).body,
      help: (actionName, jobId, requestId = actionName + '-' + jobId) =>
        action(guest, requestId, actionName, { targetUserId: owner.id, jobId, slotId: 1 })
    };
  }

  return {
    app, owner, guest, request, befriend, unfriend, userPath, pushes,
    openSocket: async user => {
      const socket = new WebSocket(origin.replace('http:', 'ws:'), { headers: { Cookie: user.cookie, Origin: origin } });
      await once(socket, 'open');
      return socket;
    },
    flush: app.flushGardenOutbox, setTime: value => { now = value; }, advance: ms => { now += ms; },
    farm: mode('farm', 'radish'), sky: mode('sky-garden', 'cloudberry')
  };
}

const qty = (state, itemId) => state.inventory.find(item => item.itemId === itemId)?.quantity ?? 0;
function nextUpdate(socket) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      socket.off('message', receive);
      reject(Error('Missing garden-updated WebSocket frame'));
    }, 2000);
    function receive(data) {
      const event = JSON.parse(data);
      if (event.type !== 'garden-updated') return;
      clearTimeout(timer);
      socket.off('message', receive);
      resolve(event);
    }
    socket.on('message', receive);
  });
}

test('friends water, catch bugs and harvest for the owner with atomic job dedupe and a shared UTC daily limit', async t => {
  const f = await fixture(t);
  const { farm, sky, owner, guest } = f;
  const initialGuest = await sky.me(guest);
  await sky.plant('water-job');
  assert.equal((await sky.help('water_friend', 'water-job', 'not-friends')).status, 404);
  await f.befriend();
  const socket = await f.openSocket(owner);
  const update = nextUpdate(socket);
  const concurrent = await Promise.all([
    sky.help('water_friend', 'water-job', 'try-a'), sky.help('water_friend', 'water-job', 'try-b')
  ]);
  const winner = concurrent.findIndex(result => result.status === 200);
  assert.deepEqual(concurrent.map(result => result.status).sort(), [200, 409]);
  assert.equal(concurrent[1 - winner].body.code, 'GARDEN_HELP_ALREADY_RECORDED');
  assert.deepEqual((await sky.help('water_friend', 'water-job', winner ? 'try-b' : 'try-a')).body, concurrent[winner].body);
  const watered = await sky.me(owner);
  assert.deepEqual(await update, { type: 'garden-updated', gameId: 'sky-garden', ownerId: owner.id, revision: watered.revision });
  assert.equal(watered.slots[0].job.wateredAtMs, startMs);
  assert.equal(watered.slots[0].job.readyAtMs, startMs + 72_000);
  assert.equal((await sky.help('catch_bug_friend', 'water-job')).body.code, 'GARDEN_HELP_ALREADY_RECORDED');

  f.advance(90_000);
  await sky.job(owner, 'harvest', 'water-job');
  await sky.plant('bug-job');
  assert.equal((await sky.help('catch_bug_friend', 'bug-job')).status, 200);
  assert.equal((await sky.me(owner)).slots[0].job.bugCaught, true);
  await sky.job(owner, 'water', 'bug-job');
  f.advance(90_000);
  const afterBug = await sky.job(owner, 'harvest', 'bug-job');
  assert.equal(qty(afterBug, 'crop:cloudberry'), 3);

  await sky.plant('harvest-job');
  await sky.job(owner, 'water', 'harvest-job');
  f.advance(90_000);
  await sky.act(owner, 'private-harvest', 'update_privacy', { allowFriendHelpHarvest: false });
  assert.equal((await sky.help('harvest_friend', 'harvest-job', 'private-help')).status, 403);
  assert.equal((await f.request(guest, sky.base + '/friends/' + owner.id)).body.allowFriendHelpHarvest, false);
  await sky.act(owner, 'public-harvest', 'update_privacy', { allowFriendHelpHarvest: true });
  const db = f.app.social.db;
  db.exec("CREATE TEMP TRIGGER reject_help_push BEFORE INSERT ON garden_outbox WHEN NEW.kind='friend_helped' BEGIN SELECT RAISE(ABORT, 'test rollback'); END");
  assert.equal((await sky.help('harvest_friend', 'harvest-job')).status, 500);
  db.exec('DROP TRIGGER reject_help_push');
  assert.equal((await sky.me(guest)).assistance.points, 2);
  assert.equal(qty(await sky.me(owner), 'crop:cloudberry'), 3);
  const harvested = await sky.help('harvest_friend', 'harvest-job');
  assert.equal(harvested.status, 200);
  assert.deepEqual(harvested.body.inventory, initialGuest.inventory);
  assert.deepEqual(harvested.body.assistance, { points: 3, todayPoints: 3, dailyLimit: 5 });
  const ownerAfter = await sky.me(owner);
  assert.equal(ownerAfter.slots[0].job, null);
  assert.equal(qty(ownerAfter, 'crop:cloudberry'), 4);
  assert.equal(qty(ownerAfter, 'seed:cloudberry'), 1);
  assert.equal((await sky.help('harvest_friend', 'harvest-job', 'harvest-again')).body.code, 'GARDEN_HELP_ALREADY_RECORDED');
  const ranking = await f.request(guest, sky.base + '/leaderboard?scope=friends');
  assert.equal(ranking.body.entries.find(entry => entry.userId === guest.id)?.score, 3);

  for (const jobId of ['farm-a', 'farm-b']) {
    await farm.plant(jobId);
    const helped = await farm.help('water', jobId); // payload used by the current web client
    assert.equal(helped.status, 200);
    f.advance(60_000);
    await farm.job(owner, 'harvest', jobId);
  }
  await farm.plant('farm-c');
  assert.equal((await farm.help('water_friend', 'farm-c')).body.code, 'GARDEN_HELP_DAILY_LIMIT');
  assert.equal((await farm.me(owner)).slots[0].job.wateredAtMs, null);
  assert.deepEqual((await farm.me(guest)).assistance, { points: 2, todayPoints: 5, dailyLimit: 5 });
  f.setTime(startMs + dayMs);
  const nextDay = await farm.help('water_friend', 'farm-c', 'next-day');
  assert.equal(nextDay.status, 200);
  assert.equal(nextDay.body.assistance.todayPoints, 1);
});

test('direct and group invites persist in Chat, and old links and rankings enforce live privacy and relationship checks', async t => {
  const f = await fixture(t);
  const { request, owner, guest, farm } = f;
  const invite = (user, data) => request(user, farm.base + '/invite', data);
  assert.equal((await invite(null, { targetUserId: guest.id })).status, 401);
  assert.equal((await invite(owner, { targetUserId: guest.id })).status, 404);
  await f.befriend();
  const direct = await invite(owner, { targetUserId: guest.id });
  assert.equal(direct.status, 201);
  const link = direct.body.deepLink;
  assert.equal(link, '/games/farm?visit=' + owner.id);
  assert.equal((await request(null, link)).status, 401);
  const chat = await request(guest, f.userPath(owner) + '/messages');
  assert.match(chat.body.messages.find(message => message.id === direct.body.messageId).body, /\/games\/farm\?visit=/);

  const { body: { group } } = await request(owner, '/api/groups', { name: 'Garden group', members: [guest.id] });
  assert.equal((await invite(owner, { groupId: 'missing-group' })).status, 404);
  assert.equal((await invite(owner, { targetUserId: guest.id, groupId: group.id })).status, 400);
  const groupInvite = await invite(owner, { groupId: group.id });
  assert.equal(groupInvite.status, 201);
  assert.equal(groupInvite.body.deepLink, link);
  const notices = await request(guest, '/api/notifications');
  assert.ok(notices.body.notifications.some(notification => notification.kind === 'group_message' && notification.ref === group.id));
  const groupChat = await request(guest, '/api/groups/' + group.id + '/messages');
  assert.ok(groupChat.body.messages.some(message => message.id === groupInvite.body.messageId && message.body.includes(link)));

  await farm.plant('scored');
  await farm.job(owner, 'water', 'scored');
  f.advance(60_000);
  await farm.job(owner, 'harvest', 'scored');
  const preview = farm.base + '/friends/' + owner.id;
  async function expectAccess(allowed) {
    const status = allowed ? 200 : 404;
    assert.equal((await request(guest, link)).status, status);
    assert.equal((await request(guest, preview)).status, status);
    assert.equal((await request(guest, preview + '/visit', {})).status, status);
    const ranking = await request(guest, farm.base + '/leaderboard?scope=friends');
    assert.equal(ranking.body.entries.some(entry => entry.userId === owner.id), allowed);
  }
  await expectAccess(true);
  await farm.act(owner, 'close-garden', 'update_privacy', { allowFriendVisit: false });
  await expectAccess(false);
  assert.equal((await invite(owner, { targetUserId: guest.id })).status, 403);
  await farm.act(owner, 'open-garden', 'update_privacy', { allowFriendVisit: true });
  await expectAccess(true);

  await f.unfriend();
  await expectAccess(false);
  for (const [blocker, blocked] of [[owner, guest], [guest, owner]]) {
    await f.befriend();
    const blockPath = f.userPath(blocked) + '/block';
    assert.equal((await request(blocker, blockPath, {})).status, 200);
    // Exercise both block directions independently of friendship removal.
    const [low, high] = [owner.id, guest.id].sort();
    f.app.social.db.prepare("INSERT INTO friendships VALUES (?, ?, ?, 'accepted', ?)").run(low, high, owner.id, startMs);
    await expectAccess(false);
    assert.equal((await invite(owner, { targetUserId: guest.id })).status, 404);
    assert.equal((await invite(owner, { groupId: group.id })).status, 403);
    assert.equal((await request(blocker, blockPath, undefined, 'DELETE')).status, 200);
    await f.unfriend();
  }
  assert.equal((await request(guest, '/api/groups/' + group.id + '/leave', {})).status, 200);
  assert.equal((await invite(guest, { groupId: group.id })).status, 404);
});

test('Feed share requires an achieved milestone for the authenticated account and game', async t => {
  const { request, owner, guest, farm, sky, advance } = await fixture(t);
  const share = (user, mode, data) => request(user, mode.base + '/share', data);
  const first = { milestoneId: 'first_harvest' };
  assert.equal((await share(null, farm, first)).status, 401);
  assert.equal((await share(owner, farm, { milestoneId: 'invented' })).status, 400);
  assert.equal((await share(owner, farm, { ...first, completed: true })).status, 400);
  assert.equal((await share(owner, farm, first)).body.code, 'GARDEN_MILESTONE_NOT_ACHIEVED');
  await farm.plant('first');
  await farm.job(owner, 'water', 'first');
  advance(60_000);
  assert.equal((await share(owner, farm, first)).status, 403); // ready alone is insufficient
  await farm.job(owner, 'harvest', 'first');
  assert.equal((await share(owner, sky, first)).status, 403);
  assert.equal((await share(guest, farm, first)).status, 403);
  const result = await share(owner, farm, first);
  assert.equal(result.status, 201);
  const feed = await request(guest, '/api/posts?post=' + result.body.id);
  const post = feed.body.posts.find(row => row.id === result.body.id);
  assert.equal(post.user_id, owner.id);
  assert.match(post.body, /vụ thu hoạch đầu tiên trong Nông Trại/);
});

test('push outbox coalesces, validates live jobs and friendships, and honors opt-out', async t => {
  const f = await fixture(t);
  const { farm, sky, owner, guest, pushes, flush } = f;
  await f.befriend();
  await farm.me(owner);
  // Give the owner a second starter seed to create two simultaneous deadlines.
  const db = f.app.social.db;
  db.prepare("UPDATE garden_inventory SET quantity=2 WHERE actor_id=? AND game_id='farm' AND item_id='seed:radish'").run(owner.id);
  await farm.plant('a', 1);
  await farm.plant('b', 2);
  await farm.job(owner, 'water', 'a', 1);
  await farm.job(owner, 'water', 'b', 2);
  f.advance(59_999);
  assert.equal(await flush(), 0);
  f.advance(1);
  assert.deepEqual(await Promise.all([flush(), flush()]), [1, 1]);
  assert.deepEqual(pushes, [{ userId: owner.id, gameId: 'farm', counts: { crop_ready: 2, friend_helped: 0 }, url: '/games/farm' }]);
  assert.equal(await flush(), 0);

  await farm.job(owner, 'harvest', 'a', 1);
  await farm.job(owner, 'harvest', 'b', 2);
  await farm.plant('changed-deadline', 1);
  await farm.plant('harvested-before-flush', 2);
  assert.equal((await farm.help('water_friend', 'changed-deadline')).status, 200);
  await farm.job(owner, 'water', 'harvested-before-flush', 2);

  const pending = db.prepare(`
    SELECT due_at_ms, dedupe_key FROM garden_outbox
    WHERE kind='crop_ready' AND dedupe_key LIKE 'crop:changed-deadline:%' ORDER BY due_at_ms`).all();
  assert.deepEqual(pending.map(row => row.due_at_ms), [startMs + 108_000, startMs + 120_000]);
  assert.equal(new Set(pending.map(row => row.dedupe_key)).size, 2);

  f.advance(48_000);
  assert.equal(await flush(), 1);
  assert.deepEqual(pushes.at(-1).counts, { crop_ready: 1, friend_helped: 1 });
  f.advance(12_000);
  await farm.job(owner, 'harvest', 'harvested-before-flush', 2);
  assert.equal((await farm.me(owner)).slots[0].job.jobId, 'changed-deadline');
  assert.equal(await flush(), 0);
  assert.equal(pushes.length, 2);

  await sky.plant('revoked');
  assert.equal((await sky.help('catch_bug_friend', 'revoked')).status, 200);
  await f.unfriend();
  assert.equal(await flush(), 0);
  await f.befriend();
  await sky.act(owner, 'mute', 'update_privacy', { gardenPushEnabled: false });
  assert.equal((await sky.me(owner)).privacy.gardenPushEnabled, false);
  f.advance(90_000);
  assert.equal(await flush(), 0);
  await sky.act(owner, 'unmute', 'update_privacy', { gardenPushEnabled: true });
  assert.equal(await flush(), 0, 'discarded events must not replay after opt-in');
  assert.equal(pushes.length, 2);
  assert.equal(db.prepare("SELECT COUNT(*) AS n FROM garden_outbox WHERE due_at_ms IS NOT NULL AND published_at_ms IS NULL").get().n, 0);
});

test('temporary push failure retries after the lease and revalidates job state', async t => {
  let attempts = 0;
  const f = await fixture(t, () => {
    attempts++;
    throw Error('temporary provider error');
  });
  await f.farm.plant('retry');
  await f.farm.job(f.owner, 'water', 'retry');
  f.advance(60_000);
  await assert.rejects(f.flush(), /temporary provider error/);
  assert.equal(await f.flush(), 0);
  f.advance(60_000);
  await assert.rejects(f.flush(), /temporary provider error/);
  assert.equal(attempts, 2);
  await f.farm.job(f.owner, 'harvest', 'retry');
  f.advance(60_000);
  assert.equal(await f.flush(), 0);
  assert.equal(attempts, 2);
});
