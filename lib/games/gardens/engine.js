const games = new Map([
  ['farm', { flag: 'KINNECT_GAME_FARM_ENABLED', cropId: 'radish', growthMs: 60_000, gold: 5 }],
  ['sky-garden', { flag: 'KINNECT_GAME_SKY_GARDEN_ENABLED', cropId: 'cloudberry', growthMs: 90_000, gold: 7 }]
]);
const slotCount = 2;
const dayMs = 86_400_000;
const validId = value => typeof value === 'string' && /^[A-Za-z0-9_-]{1,96}$/.test(value);
const error = (status, code, message, details) => ({ status, body: { code, error: message, ...details } });

export function gardenAvailability(gameId, env) {
  const game = games.get(gameId);
  if (!game) return error(404, 'GARDEN_UNKNOWN', 'Không tìm thấy trò chơi.');
  if (env[game.flag] !== '1') return error(404, 'GARDEN_DISABLED', 'Trò chơi chưa được bật.');
  return null;
}

function weekStart(now) {
  const day = Math.floor(now / dayMs);
  return (day - (day + 3) % 7) * dayMs;
}

function canonicalJson(value) {
  if (Array.isArray(value)) return '[' + value.map(canonicalJson).join(',') + ']';
  if (value === null || typeof value !== 'object') return JSON.stringify(value);
  return '{' + Object.keys(value).sort().map(key => JSON.stringify(key) + ':' + canonicalJson(value[key])).join(',') + '}';
}

async function hashPayload(payload) {
  const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(canonicalJson(payload)));
  return Array.from(new Uint8Array(hash), byte => byte.toString(16).padStart(2, '0')).join('');
}

// The engine yields parameterized queries. SQLite drives them synchronously
// on the application's DB, while Postgres drives them on a pinned client.
function* nowMs() {
  const [row] = yield ['SELECT garden_now_ms() AS now_ms'];
  return Number(row.now_ms);
}

function* lockProfile(actorId, gameId, game) {
  const inserted = yield [
    'INSERT INTO garden_profiles (actor_id, game_id, created_at_ms) VALUES (?, ?, garden_now_ms()) ON CONFLICT (actor_id, game_id) DO NOTHING RETURNING version',
    actorId, gameId
  ];
  if (inserted.length) {
    for (let slotId = 1; slotId <= slotCount; slotId++) {
      yield ['INSERT INTO garden_slots (actor_id, game_id, slot_id) VALUES (?, ?, ?)', actorId, gameId, slotId];
    }
    yield ['INSERT INTO garden_inventory (actor_id, game_id, item_id, quantity) VALUES (?, ?, ?, 1)', actorId, gameId, 'seed:' + game.cropId];
  }
  const [profile] = yield ['SELECT version FROM garden_profiles WHERE actor_id=? AND game_id=? FOR UPDATE', actorId, gameId];
  return Number(profile.version);
}

function* slotsFor(actorId, gameId) {
  const rows = yield [`
    SELECT s.slot_id, s.job_id, j.crop_id, j.planted_at_ms, j.ready_at_ms, j.watered_at_ms
    FROM garden_slots s LEFT JOIN garden_jobs j
      ON j.actor_id=s.actor_id AND j.game_id=s.game_id AND j.job_id=s.job_id
    WHERE s.actor_id=? AND s.game_id=? ORDER BY s.slot_id`, actorId, gameId];
  return rows.map(row => ({
    slotId: row.slot_id,
    job: row.job_id === null ? null : {
      jobId: row.job_id, cropId: row.crop_id, plantedAtMs: Number(row.planted_at_ms),
      readyAtMs: Number(row.ready_at_ms), wateredAtMs: row.watered_at_ms === null ? null : Number(row.watered_at_ms)
    }
  }));
}

function* stateFor(actorId, gameId, version, serverNowMs) {
  const slots = yield* slotsFor(actorId, gameId);
  const inventory = yield ['SELECT item_id, quantity FROM garden_inventory WHERE actor_id=? AND game_id=? ORDER BY item_id', actorId, gameId];
  return {
    gameId, serverNowMs, version, slots,
    inventory: inventory.map(row => ({ itemId: row.item_id, quantity: Number(row.quantity) }))
  };
}

function* inventoryChange(actorId, gameId, requestId, itemId, delta, now) {
  if (delta < 0) {
    const rows = yield [`
      UPDATE garden_inventory SET quantity=quantity-1
      WHERE actor_id=? AND game_id=? AND item_id=? AND quantity>=1 RETURNING quantity`,
      actorId, gameId, itemId];
    if (!rows.length) return false;
  } else {
    yield [`
      INSERT INTO garden_inventory AS stock (actor_id, game_id, item_id, quantity) VALUES (?, ?, ?, ?)
      ON CONFLICT (actor_id, game_id, item_id) DO UPDATE SET quantity=stock.quantity+excluded.quantity`,
      actorId, gameId, itemId, delta];
  }
  yield ['INSERT INTO garden_ledger (actor_id, game_id, request_id, item_id, delta, created_at_ms) VALUES (?, ?, ?, ?, ?, ?)',
    actorId, gameId, requestId, itemId, delta, now];
  return true;
}

function* mutate(actorId, gameId, game, requestId, payload, now) {
  const { action, slotId, cropId, jobId } = payload;
  const planting = action === 'plant';
  const fields = ['action', 'slotId', planting ? 'cropId' : 'jobId'];
  if (!['plant', 'water', 'harvest'].includes(action) || !Number.isInteger(slotId) || slotId < 1 || slotId > slotCount ||
      Object.keys(payload).length !== fields.length || !fields.every(key => Object.hasOwn(payload, key)) ||
      (planting ? cropId !== game.cropId : !validId(jobId))) {
    return error(400, 'GARDEN_INVALID_ACTION', 'Thao tác hoặc dữ liệu vườn không hợp lệ.');
  }

  const key = [actorId, gameId];
  const [slot] = yield ['SELECT job_id FROM garden_slots WHERE actor_id=? AND game_id=? AND slot_id=?', ...key, slotId];
  const seed = 'seed:' + game.cropId;
  if (planting) {
    if (slot.job_id !== null) return error(409, 'GARDEN_SLOT_OCCUPIED', 'Ô này đã có cây.');
    if (!(yield* inventoryChange(...key, requestId, seed, -1, now))) {
      return error(409, 'GARDEN_INSUFFICIENT_SEED', 'Kho đã hết hạt giống.');
    }
    yield [`
      INSERT INTO garden_jobs (actor_id, game_id, job_id, slot_id, crop_id, planted_at_ms, ready_at_ms)
      VALUES (?, ?, ?, ?, ?, ?, ?)`, ...key, requestId, slotId, cropId, now, now + game.growthMs];
    yield ['UPDATE garden_slots SET job_id=? WHERE actor_id=? AND game_id=? AND slot_id=?', requestId, ...key, slotId];
    return null;
  }

  if (slot.job_id !== jobId) return error(409, 'GARDEN_JOB_CHANGED', 'Cây trong ô đã thay đổi.');
  const [job] = yield ['SELECT ready_at_ms, watered_at_ms FROM garden_jobs WHERE actor_id=? AND game_id=? AND job_id=?', ...key, jobId];
  if (action === 'water') {
    if (job.watered_at_ms !== null) return error(409, 'GARDEN_ALREADY_WATERED', 'Cây đã được tưới.');
    yield ['UPDATE garden_jobs SET watered_at_ms=? WHERE actor_id=? AND game_id=? AND job_id=?', now, ...key, jobId];
    return null;
  }

  const readyAtMs = Number(job.ready_at_ms);
  if (now < readyAtMs) return error(409, 'GARDEN_NOT_READY', 'Cây chưa tới giờ thu hoạch.', { readyAtMs });
  if (job.watered_at_ms === null) return error(409, 'GARDEN_NEEDS_WATER', 'Cần tưới cây trước khi thu hoạch.');

  yield ['UPDATE garden_jobs SET harvested_at_ms=? WHERE actor_id=? AND game_id=? AND job_id=?', now, ...key, jobId];
  yield ['UPDATE garden_slots SET job_id=NULL WHERE actor_id=? AND game_id=? AND slot_id=?', ...key, slotId];
  yield* inventoryChange(...key, requestId, seed, 1, now);
  yield* inventoryChange(...key, requestId, 'crop:' + game.cropId, 1, now);
  yield* inventoryChange(...key, requestId, 'gold', game.gold, now);
  yield [`
    INSERT INTO garden_weekly_scores AS weekly (actor_id, game_id, week_start_ms, score) VALUES (?, ?, ?, 1)
    ON CONFLICT (actor_id, game_id, week_start_ms) DO UPDATE SET score=weekly.score+1`, ...key, weekStart(now)];
  return null;
}

function* applyAction(actorId, gameId, game, requestId, payload, hash) {
  yield* lockProfile(actorId, gameId, game);
  const key = [actorId, gameId, requestId];
  const [previous] = yield ['SELECT payload_hash, status, response_json FROM garden_commands WHERE actor_id=? AND game_id=? AND request_id=?', ...key];
  if (previous) {
    return previous.payload_hash === hash
      ? { status: previous.status, body: typeof previous.response_json === 'string' ? JSON.parse(previous.response_json) : previous.response_json }
      : error(409, 'GARDEN_REQUEST_CONFLICT', 'Mã yêu cầu đã được dùng với nội dung khác.');
  }

  const now = yield* nowMs();
  let result = yield* mutate(actorId, gameId, game, requestId, payload, now);
  if (result) {
    result.body.serverNowMs = now;
  } else {
    const [profile] = yield ['UPDATE garden_profiles SET version=version+1 WHERE actor_id=? AND game_id=? RETURNING version', actorId, gameId];
    const version = Number(profile.version);
    const state = yield* stateFor(actorId, gameId, version, now);
    const event = { type: 'garden-updated', gameId, version, serverNowMs: now };
    yield ['INSERT INTO garden_outbox (actor_id, game_id, version, event_json, created_at_ms) VALUES (?, ?, ?, ?, ?)',
      actorId, gameId, version, JSON.stringify(event), now];
    result = { status: 200, body: state, event };
  }
  yield [`
    INSERT INTO garden_commands (actor_id, game_id, request_id, payload_hash, status, response_json, created_at_ms)
    VALUES (?, ?, ?, ?, ?, ?, ?)`, ...key, hash, result.status, JSON.stringify(result.body), now];
  return result;
}

const friendsOnly = `
  EXISTS (SELECT 1 FROM garden_identity.friendships f WHERE f.status='accepted'
    AND ((f.low_id=? AND f.high_id=u.id) OR (f.high_id=? AND f.low_id=u.id)))
  AND NOT EXISTS (SELECT 1 FROM garden_identity.blocks b
    WHERE (b.actor=? AND b.target=u.id) OR (b.target=? AND b.actor=u.id))`;
const friendParams = actorId => [actorId, actorId, actorId, actorId];

function* friendGarden(actorId, gameId, userId, visit) {
  const [profile] = yield [`
    SELECT p.version FROM garden_profiles p JOIN garden_identity.users u ON u.id=p.actor_id
    WHERE p.game_id=? AND u.id=? AND u.suspended=0 AND ${friendsOnly} FOR UPDATE OF p`,
    gameId, userId, ...friendParams(actorId)];
  if (!profile) return error(404, 'GARDEN_FRIEND_NOT_FOUND', 'Không tìm thấy vườn bạn bè.');
  const serverNowMs = yield* nowMs();
  const slots = yield* slotsFor(userId, gameId);
  return { status: 200, body: { gameId, userId, serverNowMs, version: Number(profile.version), slots, ...(visit ? { visited: true } : {}) } };
}

function* leaderboard(actorId, gameId) {
  const serverNowMs = yield* nowMs();
  const weekStartMs = weekStart(serverNowMs);
  const rows = yield [`
    SELECT u.id, s.score FROM garden_weekly_scores s JOIN garden_identity.users u ON u.id=s.actor_id
    WHERE s.game_id=? AND s.week_start_ms=? AND u.suspended=0 AND (u.id=? OR (${friendsOnly}))
    ORDER BY s.score DESC, u.id LIMIT 50`, gameId, weekStartMs, actorId, ...friendParams(actorId)];
  return { gameId, scope: 'friends', serverNowMs, weekStartMs, entries: rows.map((row, index) => ({
    rank: index + 1, userId: row.id, score: Number(row.score)
  })) };
}

export function createGardenService(store) {
  return {
    me(actorId, gameId) {
      return store.run(function* () {
        const version = yield* lockProfile(actorId, gameId, games.get(gameId));
        return yield* stateFor(actorId, gameId, version, yield* nowMs());
      });
    },
    async action(actorId, gameId, input) {
      if (!input || typeof input !== 'object' || Array.isArray(input) || !validId(input.requestId)) {
        return error(400, 'GARDEN_INVALID_REQUEST_ID', 'Cần mã yêu cầu hợp lệ.');
      }
      const { requestId, ...payload } = input;
      const hash = await hashPayload(payload);
      return store.run(() => applyAction(actorId, gameId, games.get(gameId), requestId, payload, hash));
    },
    friend(actorId, gameId, userId, { visit = false } = {}) {
      return store.run(() => friendGarden(actorId, gameId, userId, visit));
    },
    leaderboard(actorId, gameId) {
      return store.run(() => leaderboard(actorId, gameId));
    }
  };
}
