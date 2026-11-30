import { test } from 'node:test';
import assert from 'node:assert/strict';
import { DatabaseSync } from 'node:sqlite';
import { readFileSync } from 'node:fs';
import { createHash, generateKeyPairSync } from 'node:crypto';
import worker, { CallHub } from '../cloud-api/worker.js';
import { resetFcmCacheForTests } from '../cloud-api/firebase-push.js';
import { publicRoute } from '../cloud-gateway/public-router.js';
import { sharedApiPath } from '../lib/shared-api-paths.js';
import pg from '../cloud-api/node_modules/pg/esm/index.mjs';

const { privateKey: TEST_RSA_PRIVATE_KEY } = generateKeyPairSync('rsa', {
  modulusLength: 2048,
  privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
  publicKeyEncoding: { type: 'spki', format: 'pem' }
});

const TEST_SERVICE_ACCOUNT = JSON.stringify({
  project_id: 'kinnect-test-proj',
  client_email: 'firebase-adminsdk-test@kinnect-test-proj.iam.gserviceaccount.com',
  private_key: TEST_RSA_PRIVATE_KEY,
  token_uri: 'https://oauth2.googleapis.com/token'
});

function createD1Mock() {
  const sql = new DatabaseSync(':memory:');
  sql.exec(readFileSync(new URL('../cloud-chat/migrations/0001_chat.sql', import.meta.url), 'utf8'));
  sql.exec(readFileSync(new URL('../cloud-chat/migrations/0003_visibility.sql', import.meta.url), 'utf8'));
  const db = {
    prepare(query) {
      return {
        bind(...args) {
          return {
            async first() { const r = sql.prepare(query).get(...args); return r ? { ...r } : null; },
            async all() { return { results: sql.prepare(query).all(...args) }; },
            async run() { return { meta: { changes: Number(sql.prepare(query).run(...args).changes) } }; }
          };
        }
      };
    },
    async batch(statements) {
      const out = [];
      for (const s of statements) out.push(await s.run());
      return out;
    }
  };
  return { sql, db };
}

function createFakeCallHubBinding(envRef) {
  const sockets = [];
  const data = new Map();
  const fakeCtx = {
    storage: {
      async get(k) { return data.get(k); },
      async put(k, v) {
        if (typeof k === 'string') data.set(k, v);
        else for (const [key, val] of Object.entries(k)) data.set(key, val);
      },
      async delete(keys) {
        for (const k of (Array.isArray(keys) ? keys : [keys])) data.delete(k);
      },
      async setAlarm() {}
    },
    acceptWebSocket(ws) { sockets.push(ws); },
    getWebSockets() { return sockets.filter(s => !s.closed); }
  };
  const hub = new CallHub(fakeCtx, envRef);
  return {
    hub,
    sockets,
    data,
    binding: {
      idFromName(name) { return name; },
      get() {
        return {
          fetch(input, init) {
            const req = input instanceof Request ? input : new Request(input, init);
            return hub.fetch(req);
          }
        };
      }
    }
  };
}

function setupPgMock({ users, sessions, blocks = new Set(), friendships = new Set(), pushDevices = new Map(), missingPushTable = false }) {
  const OrigClient = pg.Client;
  pg.Client = class MockPgClient {
    async connect() { this._ended = false; }
    async end() { this._ended = true; }
    async query(sqlText, params = []) {
      if (this._ended) throw new Error('Client was closed');
      const s = sqlText.replace(/\s+/g, ' ').trim();
      if (s === 'SELECT 1') return { rows: [{ '?column?': 1 }] };
      if (s.includes('FROM kinnect_core.sessions s JOIN kinnect_core.users u')) {
        const sess = sessions.get(params[0]);
        if (!sess || sess.expires <= params[1]) return { rows: [] };
        const u = users.get(sess.userId);
        return u && u.suspended === 0 ? { rows: [u] } : { rows: [] };
      }
      if (s.startsWith('SELECT expires FROM kinnect_core.sessions WHERE token_hash=$1')) {
        const sess = sessions.get(params[0]);
        return sess ? { rows: [{ expires: sess.expires }] } : { rows: [] };
      }
      if (s.startsWith('SELECT id,name,username,profile FROM kinnect_core.users WHERE id=$1')) {
        const u = users.get(params[0]);
        return u && u.suspended === 0 ? { rows: [u] } : { rows: [] };
      }
      if (s.startsWith('SELECT id,name,username,suspended,profile FROM kinnect_core.users WHERE id=ANY($1::text[])')) {
        return { rows: (params[0] || []).map(id => users.get(id)).filter(Boolean) };
      }
      if (s.startsWith('SELECT id FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended=0')) {
        return { rows: (params[0] || []).map(id => users.get(id)).filter(u => u && u.suspended === 0).map(u => ({ id: u.id })) };
      }
      if (s.startsWith('SELECT * FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended=0')) {
        return { rows: (params[0] || []).map(id => users.get(id)).filter(u => u && u.suspended === 0) };
      }
      if (s.startsWith('SELECT id,suspended,profile FROM kinnect_core.users WHERE id=$1')) {
        const u = users.get(params[0]);
        return { rows: u ? [u] : [] };
      }
      if (s.startsWith('SELECT id FROM kinnect_core.users WHERE id=$1 AND suspended=0')) {
        const u = users.get(params[0]);
        return { rows: u && u.suspended === 0 ? [{ id: u.id }] : [] };
      }
      if (s.includes('FROM kinnect_core.users u WHERE u.id=$2 AND u.suspended=0')) {
        const [actor, sender] = params;
        const u = users.get(sender);
        const ok = u && u.suspended === 0 && !blocks.has(`${actor}:${sender}`) && !blocks.has(`${sender}:${actor}`);
        return { rows: ok ? [{ 1: 1 }] : [] };
      }
      if (s.startsWith('SELECT token_hash FROM kinnect_core.sessions WHERE user_id=$1')) {
        const out = [];
        for (const [hash, sess] of sessions.entries()) {
          if (sess.userId === params[0] && sess.expires > params[1]) out.push({ token_hash: hash });
        }
        return { rows: out };
      }
      if (s.includes('FROM kinnect_core.blocks WHERE (actor=$1 AND target=$2)')) {
        const [a, b] = params;
        return { rows: (blocks.has(`${a}:${b}`) || blocks.has(`${b}:${a}`)) ? [{ 1: 1 }] : [] };
      }
      if (s.includes('FROM kinnect_core.blocks WHERE (actor=$1 AND target=ANY($2::text[]))')) {
        const [actor, targets] = params;
        return { rows: targets.some(t => blocks.has(`${actor}:${t}`) || blocks.has(`${t}:${actor}`)) ? [{ 1: 1 }] : [] };
      }
      if (s.includes('FROM kinnect_core.blocks WHERE actor=ANY($1::text[])')) {
        return { rows: [] };
      }
      if (s.includes('FROM kinnect_core.friendships')) {
        const key = [params[0], params[1]].sort().join(':');
        return { rows: friendships.has(key) ? [{ 1: 1 }] : [] };
      }
      if (s.includes('kinnect_core.push_devices')) {
        if (missingPushTable) {
          throw Object.assign(new Error('relation "kinnect_core.push_devices" does not exist'), { code: '42P01' });
        }
        if (s.startsWith('DELETE FROM kinnect_core.push_devices WHERE kind=$1 AND token=$2 AND user_id<>$3')) {
          const [kind, token, uid] = params;
          for (const [k, v] of pushDevices.entries()) {
            if (v.kind === kind && v.token === token && v.userId !== uid) pushDevices.delete(k);
          }
          return { rows: [] };
        }
        if (s.startsWith('INSERT INTO kinnect_core.push_devices')) {
          const [userId, kind, token, updated] = params;
          pushDevices.set(`${userId}|${kind}|${token}`, { userId, kind, token, updated });
          return { rows: [] };
        }
        if (s.startsWith('DELETE FROM kinnect_core.push_devices WHERE user_id=$1 AND kind=$2 AND token=$3')) {
          const [userId, kind, token] = params;
          pushDevices.delete(`${userId}|${kind}|${token}`);
          return { rows: [] };
        }
        if (s.startsWith("DELETE FROM kinnect_core.push_devices WHERE user_id=$1 AND kind='fcm' AND token=$2")) {
          const [userId, token] = params;
          pushDevices.delete(`${userId}|fcm|${token}`);
          return { rows: [] };
        }
        if (s.startsWith("SELECT token FROM kinnect_core.push_devices WHERE user_id=$1 AND kind='fcm'")) {
          const out = [];
          for (const v of pushDevices.values()) {
            if (v.userId === params[0] && v.kind === 'fcm') out.push({ token: v.token });
          }
          return { rows: out };
        }
      }
      return { rows: [] };
    }
  };
  return () => { pg.Client = OrigClient; };
}

function makeWs(userId, peerId, tokenHash) {
  const sent = [];
  let attachment = { peerId, userId, name: userId, username: userId, avatar: null, tokenHash, expires: Date.now() + 60000, visible: false, groupCallId: null };
  return {
    sent,
    closed: false,
    send(raw) { sent.push(JSON.parse(raw)); },
    close() { this.closed = true; },
    serializeAttachment(a) { attachment = a; },
    deserializeAttachment() { return attachment; }
  };
}

test('sharedApiPath & cloud-gateway forward /api/devices/push to CLOUD_API instead of stubbing', async () => {
  assert.equal(sharedApiPath('/api/devices/push', 'POST'), true);
  assert.equal(sharedApiPath('/api/devices/push', 'DELETE'), true);
  assert.equal(sharedApiPath('/api/devices/push', 'GET'), false);

  let forwardedPath = '';
  let forwardedMethod = '';
  const env = {
    PREVIEW_KEY: 'pk-test',
    LEGACY_ORIGIN: 'https://app.kinnect.io.vn',
    CLOUD_API: {
      async fetch(req) {
        forwardedPath = new URL(req.url).pathname;
        forwardedMethod = req.method;
        return Response.json({ ok: true, cloudHandled: true });
      }
    }
  };
  const res = await publicRoute(new Request('https://app.kinnect.io.vn/api/devices/push', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Cookie: 'kinnect_session=s1' },
    body: JSON.stringify({ kind: 'fcm', token: 'fcm_tok_' + 'a'.repeat(40) })
  }), env);
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.cloudHandled, true);
  assert.equal(forwardedPath, '/api/devices/push');
  assert.equal(forwardedMethod, 'POST');
});

test('POST/DELETE /api/devices/push validates tokens, supports Postgres and 42P01 CallHub fallback', async () => {
  const t1 = 'a'.repeat(64);
  const h1 = createHash('sha256').update(t1).digest('hex');
  const users = new Map([['u1', { id: 'u1', username: 'u1', name: 'User 1', role: 'user', suspended: 0, profile: {} }]]);
  const sessions = new Map([[h1, { userId: 'u1', expires: Date.now() + 60000 }]]);
  const pushDevices = new Map();
  const env = {
    PREVIEW_KEY: 'pk-test',
    HYPERDRIVE: { connectionString: 'postgres://mock' },
    FCM_ENABLED: 'true',
    FCM_SERVICE_ACCOUNT_JSON: TEST_SERVICE_ACCOUNT
  };
  const callHubMock = createFakeCallHubBinding(env);
  env.CALL_HUB = callHubMock.binding;

  // Health check reports fcmConfigured without leaking credentials
  const healthRes = await worker.fetch(new Request('https://cloud.example/health'), env);
  const health = await healthRes.json();
  assert.equal(health.fcmConfigured, true);

  let restore = setupPgMock({ users, sessions, pushDevices, missingPushTable: false });
  try {
    const badRes = await worker.fetch(new Request('https://cloud.example/api/devices/push', {
      method: 'POST',
      headers: { 'X-Kinnect-Preview': 'pk-test', 'Content-Type': 'application/json', Cookie: `kinnect_session=${t1}` },
      body: JSON.stringify({ kind: 'fcm', token: 'short' })
    }), env);
    assert.equal(badRes.status, 400);

    const goodToken = 'fcm_device_token_' + 'x'.repeat(40);
    const okRes = await worker.fetch(new Request('https://cloud.example/api/devices/push', {
      method: 'POST',
      headers: { 'X-Kinnect-Preview': 'pk-test', 'Content-Type': 'application/json', Cookie: `kinnect_session=${t1}` },
      body: JSON.stringify({ kind: 'fcm', token: goodToken })
    }), env);
    assert.equal(okRes.status, 200);
    assert.equal(pushDevices.size, 1);

    const delRes = await worker.fetch(new Request('https://cloud.example/api/devices/push', {
      method: 'DELETE',
      headers: { 'X-Kinnect-Preview': 'pk-test', 'Content-Type': 'application/json', Cookie: `kinnect_session=${t1}` },
      body: JSON.stringify({ kind: 'fcm', token: goodToken })
    }), env);
    assert.equal(delRes.status, 200);
    assert.equal(pushDevices.size, 0);
  } finally {
    restore();
  }

  // Fallback to CallHub storage when push_devices table is missing (42P01)
  restore = setupPgMock({ users, sessions, pushDevices, missingPushTable: true });
  try {
    const fallbackToken = 'fcm_fallback_token_' + 'y'.repeat(40);
    const res = await worker.fetch(new Request('https://cloud.example/api/devices/push', {
      method: 'POST',
      headers: { 'X-Kinnect-Preview': 'pk-test', 'Content-Type': 'application/json', Cookie: `kinnect_session=${t1}` },
      body: JSON.stringify({ kind: 'fcm', token: fallbackToken })
    }), env);
    assert.equal(res.status, 200);
    const tokens = await callHubMock.hub.getTargetFcmTokens('u1');
    assert.deepEqual(tokens, [fallbackToken]);
  } finally {
    restore();
  }
});

test('CallHub wakes background/offline Android callee via FCM call push and sends call-ended on cancel/accept', async () => {
  resetFcmCacheForTests();
  const d1 = createD1Mock();
  const t1 = '1'.repeat(64), t2 = '2'.repeat(64);
  const h1 = createHash('sha256').update(t1).digest('hex');
  const h2 = createHash('sha256').update(t2).digest('hex');
  const users = new Map([
    ['u1', { id: 'u1', username: 'minhanh', name: 'Minh Anh', role: 'user', suspended: 0, profile: {} }],
    ['u2', { id: 'u2', username: 'hoangnam', name: 'Hoàng Nam', role: 'user', suspended: 0, profile: {} }]
  ]);
  const sessions = new Map([
    [h1, { userId: 'u1', expires: Date.now() + 60000 }],
    [h2, { userId: 'u2', expires: Date.now() + 60000 }]
  ]);
  const pushDevices = new Map();
  const restore = setupPgMock({ users, sessions, pushDevices });

  const fcmRequests = [];
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (url, init = {}) => {
    const u = String(url);
    if (u.startsWith('https://oauth2.googleapis.com/token')) {
      return Response.json({ access_token: 'mock-fcm-bearer', expires_in: 3600 });
    }
    if (u.includes('fcm.googleapis.com/v1/projects/kinnect-test-proj/messages:send')) {
      fcmRequests.push(JSON.parse(init.body));
      return Response.json({ name: 'projects/kinnect-test-proj/messages/1' });
    }
    throw new Error('Unexpected fetch: ' + u);
  };

  try {
    const env = {
      PREVIEW_KEY: 'pk-test',
      HYPERDRIVE: { connectionString: 'postgres://mock' },
      CHAT_DB: d1.db,
      FCM_ENABLED: 'true',
      FCM_SERVICE_ACCOUNT_JSON: TEST_SERVICE_ACCOUNT
    };
    const callHubMock = createFakeCallHubBinding(env);
    env.CALL_HUB = callHubMock.binding;

    // u2 registers FCM token, then closes app (no active WebSocket!)
    const fcmTokU2 = 'fcm_callee_token_' + 'z'.repeat(40);
    const regRes = await worker.fetch(new Request('https://cloud.example/api/devices/push', {
      method: 'POST',
      headers: { 'X-Kinnect-Preview': 'pk-test', 'Content-Type': 'application/json', Cookie: `kinnect_session=${t2}` },
      body: JSON.stringify({ kind: 'fcm', token: fcmTokU2 })
    }), env);
    assert.equal(regRes.status, 200);

    // u1 connects WebSocket and calls offline u2
    const ws1 = makeWs('u1', 'p1', h1);
    callHubMock.sockets.push(ws1);
    await callHubMock.hub.handleCallMessage(ws1, ws1.deserializeAttachment(), {
      type: 'call-start',
      to: 'u2',
      mode: 'video',
      requestId: 'req-bg-1'
    });

    const ringing = ws1.sent.find(m => m.type === 'call-ringing');
    assert.ok(ringing?.callId, 'Caller should receive call-ringing even when callee is backgrounded');
    assert.equal(fcmRequests.length, 1);
    assert.equal(fcmRequests[0].message.token, fcmTokU2);
    assert.equal(fcmRequests[0].message.android.priority, 'HIGH');
    assert.equal(fcmRequests[0].message.notification, undefined, 'Call wakeup push must be dataOnly');
    assert.deepEqual(
      {
        type: fcmRequests[0].message.data.type,
        callId: fcmRequests[0].message.data.callId,
        mode: fcmRequests[0].message.data.mode,
        callerId: fcmRequests[0].message.data.callerId,
        callerName: fcmRequests[0].message.data.callerName
      },
      {
        type: 'call',
        callId: ringing.callId,
        mode: 'video',
        callerId: 'u1',
        callerName: 'Minh Anh'
      }
    );

    // u2 wakes up, opens CallHub WebSocket, receives call-incoming immediately, and accepts
    const prevWebSocketPair = globalThis.WebSocketPair;
    const prevResponse = globalThis.Response;
    globalThis.WebSocketPair = class MockWebSocketPair {
      constructor() {
        const client = makeWs('u2', 'p2-client', h2);
        const server = makeWs('u2', 'p2-server', h2);
        this[0] = client;
        this[1] = server;
      }
    };
    globalThis.Response = class MockResponse extends prevResponse {
      constructor(body, init) {
        if (init && init.status === 101) {
          return { status: 101, webSocket: init.webSocket, headers: new Headers(), ok: false };
        }
        return new prevResponse(body, init);
      }
    };
    let wsRes;
    try {
      wsRes = await callHubMock.hub.fetch(new Request('https://call-hub/', {
        headers: {
          Upgrade: 'websocket',
          'X-User-Id': 'u2',
          'X-User-Name': encodeURIComponent('Hoàng Nam'),
          'X-User-Username': encodeURIComponent('hoangnam'),
          'X-Session-Hash': h2,
          'X-Session-Expires': String(Date.now() + 60000)
        }
      }));
    } finally {
      globalThis.WebSocketPair = prevWebSocketPair;
      globalThis.Response = prevResponse;
    }
    assert.equal(wsRes.status, 101);
    const wokenWs2 = callHubMock.sockets.find(s => s.deserializeAttachment()?.userId === 'u2');
    assert.ok(wokenWs2);
    // Simulate client accepting from the woken socket
    await callHubMock.hub.handleCallMessage(wokenWs2, wokenWs2.deserializeAttachment(), {
      type: 'call-accept',
      callId: ringing.callId
    });
    assert.ok(ws1.sent.some(m => m.type === 'call-accepted' && m.callId === ringing.callId));
    assert.equal(fcmRequests.length, 2);
    assert.equal(fcmRequests[1].message.data.type, 'call-ended');
    assert.equal(fcmRequests[1].message.data.reason, 'answered');
    await callHubMock.hub.handleCallMessage(ws1, ws1.deserializeAttachment(), {
      type: 'call-end',
      callId: ringing.callId
    });

    // Calling u3 with NO WebSocket AND NO FCM token still rejects with unavailable
    users.set('u3', { id: 'u3', username: 'offline', name: 'Offline', role: 'user', suspended: 0, profile: {} });
    await callHubMock.hub.handleCallMessage(ws1, ws1.deserializeAttachment(), {
      type: 'call-start',
      to: 'u3',
      mode: 'audio',
      requestId: 'req-no-push'
    });
    assert.ok(ws1.sent.some(m => m.type === 'call-ended' && m.requestId === 'req-no-push' && m.reason === 'unavailable'));
  } finally {
    globalThis.fetch = originalFetch;
    restore();
    d1.sql.close();
  }
});

test('DM & group messages trigger high-priority FCM background notifications, respect mute, and prune UNREGISTERED tokens', async () => {
  resetFcmCacheForTests();
  const d1 = createD1Mock();
  const t1 = '1'.repeat(64);
  const h1 = createHash('sha256').update(t1).digest('hex');
  const users = new Map([
    ['u1', { id: 'u1', username: 'u1', name: 'Minh Anh', role: 'user', suspended: 0, profile: {} }],
    ['u2', { id: 'u2', username: 'u2', name: 'Hoàng Nam', role: 'user', suspended: 0, profile: {} }],
    ['u3', { id: 'u3', username: 'u3', name: 'Linh Nhi', role: 'user', suspended: 0, profile: {} }]
  ]);
  const sessions = new Map([[h1, { userId: 'u1', expires: Date.now() + 60000 }]]);
  const staleTok = 'fcm_stale_u2_' + 's'.repeat(40);
  const liveTokU3 = 'fcm_live_u3_' + 'l'.repeat(40);
  const pushDevices = new Map([
    ['u2|fcm|' + staleTok, { userId: 'u2', kind: 'fcm', token: staleTok, updated: 1000 }],
    ['u3|fcm|' + liveTokU3, { userId: 'u3', kind: 'fcm', token: liveTokU3, updated: 1000 }]
  ]);
  const restore = setupPgMock({ users, sessions, pushDevices });

  const sentPushes = [];
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (url, init = {}) => {
    const u = String(url);
    if (u.startsWith('https://oauth2.googleapis.com/token')) {
      return Response.json({ access_token: 'mock-fcm-bearer', expires_in: 3600 });
    }
    if (u.includes('fcm.googleapis.com/v1/projects/kinnect-test-proj/messages:send')) {
      const payload = JSON.parse(init.body);
      sentPushes.push(payload);
      if (payload.message.token === staleTok) {
        return Response.json({ error: { status: 'NOT_FOUND', details: [{ errorCode: 'UNREGISTERED' }] } }, { status: 404 });
      }
      return Response.json({ name: 'projects/kinnect-test-proj/messages/2' });
    }
    throw new Error('Unexpected fetch: ' + u);
  };

  try {
    const env = {
      PREVIEW_KEY: 'pk-test',
      HYPERDRIVE: { connectionString: 'postgres://mock' },
      CHAT_DB: d1.db,
      FCM_ENABLED: 'true',
      FCM_SERVICE_ACCOUNT_JSON: TEST_SERVICE_ACCOUNT
    };

    // 1. DM to u2 -> triggers push AND prunes UNREGISTERED token
    const dmRes = await worker.fetch(new Request('https://cloud.example/api/users/u2/messages', {
      method: 'POST',
      headers: { 'X-Kinnect-Preview': 'pk-test', 'Content-Type': 'application/json', Cookie: `kinnect_session=${t1}` },
      body: JSON.stringify({ body: 'Alo bạn ơi!', requestId: 'dm_fcm_001' })
    }), env);
    assert.equal(dmRes.status, 201);
    assert.equal(sentPushes.length, 1);
    assert.equal(sentPushes[0].message.notification.title, 'Minh Anh');
    assert.equal(sentPushes[0].message.notification.body, 'Alo bạn ơi!');
    assert.equal(sentPushes[0].message.data.kind, 'message');
    assert.equal(sentPushes[0].message.data.actorId, 'u1');
    assert.equal(pushDevices.has('u2|fcm|' + staleTok), false, 'UNREGISTERED token must be pruned');

    // 2. Group chat: u2 muted, u3 unmuted -> only u3 receives push
    d1.sql.exec(`
      INSERT INTO chat_conversations VALUES('grp-push','group',NULL,'Nhóm Test','u1',1);
      INSERT INTO chat_members VALUES('grp-push','u1','owner',1,NULL),('grp-push','u2','member',1,NULL),('grp-push','u3','member',1,NULL);
      INSERT INTO chat_preferences VALUES('grp-push','u2',0,1,0,0),('grp-push','u3',0,0,0,0);
    `);
    pushDevices.set('u2|fcm|' + liveTokU3.replace('u3', 'u2'), { userId: 'u2', kind: 'fcm', token: liveTokU3.replace('u3', 'u2'), updated: 2000 });

    const waits = [];
    const grpRes = await worker.fetch(new Request('https://cloud.example/api/groups/grp-push/messages', {
      method: 'POST',
      headers: { 'X-Kinnect-Preview': 'pk-test', 'Content-Type': 'application/json', Cookie: `kinnect_session=${t1}` },
      body: JSON.stringify({ body: 'Tin nhắn nhóm mới', requestId: 'grp_fcm_001' })
    }), env, { waitUntil: p => waits.push(p) });
    assert.equal(grpRes.status, 201);
    assert.equal(waits.length, 1, 'worker.fetch must defer client.end() & push inside ctx.waitUntil');
    await Promise.all(waits);
    assert.equal(sentPushes.length, 2);
    assert.equal(sentPushes[1].message.token, liveTokU3);
    assert.equal(sentPushes[1].message.data.kind, 'group_message');
    assert.equal(sentPushes[1].message.data.ref, 'grp-push');
  } finally {
    globalThis.fetch = originalFetch;
    restore();
    d1.sql.close();
  }
});
