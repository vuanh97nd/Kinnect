import { farmOrders, farmSlots, farmStations, games, skyBugBonus, skyPots, skyTiers } from './catalog.js';

import { accessibleGarden, error, friendNotFound, friendParams, friendsOnly, validId } from './access.js';
import { enqueueCropReady, enqueueGardenEvent } from './outbox.js';

const bug = { none: 0, present: 1, caught: 2 };
const slotTier = new Map(skyTiers.flatMap(({ tier, slotIds }) => slotIds.map(slotId => [slotId, tier])));
const dayMs = 86_400_000;
const dailyHelpLimit = 5;
const starterSlotIds = gameId => gameId === 'farm' ? farmSlots : skyTiers[0].slotIds;
const isCropSlot = (gameId, slotId) => gameId === 'farm' ? farmSlots.includes(slotId) : slotTier.has(slotId);
const privacyColumns = {
  allowFriendVisit: 'allow_friend_visit',
  allowFriendHelpHarvest: 'allow_friend_help_harvest',
  gardenPushEnabled: 'garden_push_enabled'
};

const friendActions = new Map([
  ['water_friend', 'water'],
  ['harvest_friend', 'harvest'],
  ['catch_bug_friend', 'catch_bug']
]);

function actionName(payload) {
  const action = typeof payload.action === 'string' ? payload.action.replaceAll('-', '_') : '';
  // The existing web client sends owner action names with a targetUserId.
  if (Object.hasOwn(payload, 'targetUserId') && friendActions.has(action + '_friend')) return action + '_friend';
  return action;
}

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

function* insertSlots(actorId, gameId, slotIds) {
  yield [
    'INSERT INTO garden_slots (actor_id, game_id, slot_id) VALUES ' + slotIds.map(() => '(?, ?, ?)').join(', ') +
      ' ON CONFLICT (actor_id, game_id, slot_id) DO NOTHING',
    ...slotIds.flatMap(slotId => [actorId, gameId, slotId])
  ];
}

export function* lockProfile(actorId, gameId, game) {
  const inserted = yield [
    'INSERT INTO garden_profiles (actor_id, game_id, created_at_ms) VALUES (?, ?, garden_now_ms()) ON CONFLICT (actor_id, game_id) DO NOTHING RETURNING version',
    actorId, gameId
  ];
  if (inserted.length) {
    yield ['INSERT INTO garden_inventory (actor_id, game_id, item_id, quantity) VALUES (?, ?, ?, 1)', actorId, gameId, 'seed:' + game.starterCrop];
  }
  const [profile] = yield ['SELECT version FROM garden_profiles WHERE actor_id=? AND game_id=? FOR UPDATE', actorId, gameId];
  const slotIds = starterSlotIds(gameId);
  yield* insertSlots(actorId, gameId, gameId === 'farm'
    ? [...slotIds, farmStations.animal.slotId, farmStations.craft.slotId]
    : slotIds);
  return Number(profile.version);
}

function* slotsFor(actorId, gameId) {
  const rows = yield [`
    SELECT s.slot_id, s.pot_level, s.job_id, j.crop_id, j.job_kind, j.planted_at_ms, j.ready_at_ms, j.watered_at_ms, j.bug_state
    FROM garden_slots s LEFT JOIN garden_jobs j
      ON j.actor_id=s.actor_id AND j.game_id=s.game_id AND j.job_id=s.job_id
    WHERE s.actor_id=? AND s.game_id=? ORDER BY s.slot_id`, actorId, gameId];
  return rows.map(row => {
    const slot = {
      slotId: row.slot_id,
      job: row.job_id === null ? null : {
        jobId: row.job_id, cropId: row.crop_id, plantedAtMs: Number(row.planted_at_ms),
        readyAtMs: Number(row.ready_at_ms), wateredAtMs: row.watered_at_ms === null ? null : Number(row.watered_at_ms),
        kind: row.job_kind ?? 'crop'
      }
    };
    if (gameId === 'sky-garden') {
      const { costGold, ...pot } = skyPots[row.pot_level - 1];
      const next = skyPots[row.pot_level];
      slot.tier = slotTier.get(slot.slotId);
      slot.pot = { ...pot, level: row.pot_level, canUpgrade: !slot.job && !!next, upgradeCostGold: next?.costGold ?? null };
      if (slot.job) {
        slot.job.hasBug = row.bug_state === bug.present;
        slot.job.bugCaught = row.bug_state === bug.caught;
      }
    }
    return slot;
  });
}

const cropSlots = (slots, gameId) => slots.filter(slot => isCropSlot(gameId, slot.slotId));

function* dailyHelpPoints(actorId, now) {
  const midnight = Math.floor(now / dayMs) * dayMs;
  const [row] = yield [`
    SELECT COALESCE(SUM(delta), 0) AS points FROM garden_ledger
    WHERE actor_id=? AND item_id='help_points' AND created_at_ms>=? AND created_at_ms<?`, actorId, midnight, midnight + dayMs];
  return Number(row?.points ?? 0);
}

function* stateFor(actorId, gameId, version, serverNowMs) {
  const [profile] = yield [`
    SELECT allow_friend_visit, allow_friend_help_harvest, garden_push_enabled FROM garden_profiles
    WHERE actor_id=? AND game_id=?`, actorId, gameId];
  const privacy = Object.fromEntries(Object.entries(privacyColumns).map(([field, column]) => [field, profile?.[column] !== 0]));
  const [help] = yield [`
    SELECT COALESCE(SUM(delta), 0) AS points FROM garden_ledger
    WHERE actor_id=? AND game_id=? AND item_id='help_points'`, actorId, gameId];
  const assistance = {
    points: Number(help?.points ?? 0),
    todayPoints: yield* dailyHelpPoints(actorId, serverNowMs),
    dailyLimit: dailyHelpLimit
  };
  const allSlots = yield* slotsFor(actorId, gameId);
  const inventoryRows = yield ['SELECT item_id, quantity FROM garden_inventory WHERE actor_id=? AND game_id=? ORDER BY item_id', actorId, gameId];
  const inventory = inventoryRows.map(row => ({ itemId: row.item_id, quantity: Number(row.quantity) }));
  const stock = new Map(inventory.map(({ itemId, quantity }) => [itemId, quantity]));
  const gold = stock.get('gold') ?? 0;
  const slots = cropSlots(allSlots, gameId);
  const seedShop = Array.from(games.get(gameId).crops, ([cropId, crop]) => ({
    cropId, name: crop.name, growthMs: crop.growthMs, harvestGold: crop.gold, priceGold: crop.seedPriceGold
  }));
  const state = { gameId, serverNowMs, version, revision: version, slots, inventory, privacy, assistance, seedShop };
  if (gameId === 'sky-garden') {
    const unlockedTiers = new Set(slots.map(slot => slot.tier));
    return {
      ...state, bugBonusYield: skyBugBonus,
      tiers: skyTiers.map(tier => {
        const unlocked = unlockedTiers.has(tier.tier);
        const canUnlock = !unlocked && unlockedTiers.has(tier.tier - 1) && gold >= tier.costGold;
        return { ...tier, unlocked, canUnlock };
      })
    };
  }

  const claims = yield ['SELECT order_id FROM garden_order_claims WHERE actor_id=? AND game_id=?', actorId, gameId];
  const claimed = new Set(claims.map(row => row.order_id));
  const orders = Array.from(farmOrders, ([orderId, order]) => ({
    orderId, ...order, fulfilled: claimed.has(orderId),
    canFulfill: !claimed.has(orderId) && order.items.every(({ cropId, quantity }) => (stock.get('crop:' + cropId) ?? 0) >= quantity)
  }));
  const stations = Object.fromEntries(Object.entries(farmStations).map(([kind, station]) => {
    const job = allSlots.find(slot => slot.slotId === station.slotId)?.job ?? null;
    return [kind, { ...station, job }];
  }));
  return { ...state, xp: stock.get('xp') ?? 0, stations, orders };
}

function* inventoryChange(actorId, gameId, requestId, itemId, delta, now) {
  if (delta < 0) {
    const rows = yield [`
      UPDATE garden_inventory SET quantity=quantity-?
      WHERE actor_id=? AND game_id=? AND item_id=? AND quantity>=? RETURNING quantity`,
      -delta, actorId, gameId, itemId, -delta];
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

const isSlotId = value => Number.isSafeInteger(value) && value > 0;
const actionFields = new Map([
  ['plant', { slotId: isSlotId, cropId: validId }],
  ['water', { slotId: isSlotId, jobId: validId }],
  ['harvest', { slotId: isSlotId, jobId: validId }],
  ['catch_bug', { slotId: isSlotId, jobId: validId }],
  ['upgrade_pot', { slotId: isSlotId }],
  ['unlock_tier', {}],
  ['buy_seed', { cropId: validId }],
  ['fulfill_order', { orderId: validId }],
  ['feed_animal', {}],
  ['collect_animal', { jobId: validId }],
  ['start_craft', {}],
  ['collect_craft', { jobId: validId }]
]);
const stationActions = new Map([
  ['feed_animal', { kind: 'animal', start: true }],
  ['collect_animal', { kind: 'animal', start: false }],
  ['start_craft', { kind: 'craft', start: true }],
  ['collect_craft', { kind: 'craft', start: false }]
]);
const skyActions = new Set(['catch_bug', 'upgrade_pot', 'unlock_tier']);
const cropActions = new Set(['plant', 'water', 'harvest', 'buy_seed']);

function invalidAction() {
  return error(400, 'GARDEN_INVALID_ACTION', 'Thao tác hoặc dữ liệu vườn không hợp lệ.');
}

function* chargeGold(key, requestId, price, now) {
  if (!(yield* inventoryChange(...key, requestId, 'gold', -price, now))) {
    return error(409, 'GARDEN_INSUFFICIENT_GOLD', 'Vàng trong game không đủ.');
  }
  return null;
}

function* consumeInputs(key, requestId, inputs, now) {
  // The profile is locked. Check every ingredient before recording any debit.
  for (const { itemId, quantity } of inputs) {
    const [row] = yield ['SELECT quantity FROM garden_inventory WHERE actor_id=? AND game_id=? AND item_id=?', ...key, itemId];
    if (!row || Number(row.quantity) < quantity) {
      return error(409, 'GARDEN_INSUFFICIENT_ITEMS', 'Kho không đủ nguyên liệu.');
    }
  }
  for (const { itemId, quantity } of inputs) {
    if (!(yield* inventoryChange(...key, requestId, itemId, -quantity, now))) {
      throw new Error('Garden inventory changed under profile lock');
    }
  }
  return null;
}

function* startJob(key, slotId, requestId, kind, subjectId, now, readyAtMs, bugState = bug.none) {
  yield [`
    INSERT INTO garden_jobs (actor_id, game_id, job_id, slot_id, job_kind, crop_id, planted_at_ms, ready_at_ms, bug_state)
    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`, ...key, requestId, slotId, kind, subjectId, now, readyAtMs, bugState];
  yield ['UPDATE garden_slots SET job_id=? WHERE actor_id=? AND game_id=? AND slot_id=?', requestId, ...key, slotId];
}

function* finishJob(key, slotId, jobId, now) {
  yield ['UPDATE garden_jobs SET harvested_at_ms=? WHERE actor_id=? AND game_id=? AND job_id=?', now, ...key, jobId];
  yield ['UPDATE garden_slots SET job_id=NULL WHERE actor_id=? AND game_id=? AND slot_id=?', ...key, slotId];
}

function* awardWeekly(key, now) {
  yield [`
    INSERT INTO garden_weekly_scores AS weekly (actor_id, game_id, week_start_ms, score) VALUES (?, ?, ?, 1)
    ON CONFLICT (actor_id, game_id, week_start_ms) DO UPDATE SET score=weekly.score+1`, ...key, weekStart(now)];
}

function* updatePrivacy(key, payload) {
  const fields = Object.keys(payload).filter(field => field !== 'action');
  if (!fields.length || fields.some(field => !Object.hasOwn(privacyColumns, field) || typeof payload[field] !== 'boolean')) {
    return invalidAction();
  }
  yield [`UPDATE garden_profiles SET ${fields.map(field => privacyColumns[field] + '=?').join(', ')}
    WHERE actor_id=? AND game_id=?`, ...fields.map(field => Number(payload[field])), ...key];
  return null;
}

function* mutate(actorId, gameId, game, requestId, payload, now, helping = false) {
  const action = actionName(payload);
  if (action === 'update_privacy') return yield* updatePrivacy([actorId, gameId], payload);
  const fields = actionFields.get(action);
  const stationAction = stationActions.get(action);
  const station = stationAction && farmStations[stationAction.kind];
  const optional = action === 'buy_seed' ? 'quantity' : action === 'unlock_tier' ? 'tier' : station ? 'slotId' : null;
  const { slotId = station?.slotId, cropId, jobId, quantity = 1, orderId } = payload;
  const sky = gameId === 'sky-garden';
  if (!fields ||
      (!cropActions.has(action) && skyActions.has(action) !== sky) ||
      Object.keys(payload).some(field => field !== 'action' && field !== optional && !Object.hasOwn(fields, field)) ||
      !Object.entries(fields).every(([field, check]) => check(payload[field])) ||
      (station && slotId !== station.slotId)) return invalidAction();

  const key = [actorId, gameId];
  if (action === 'buy_seed') {
    const crop = game.crops.get(cropId);
    const priceGold = crop?.seedPriceGold;
    if (!Number.isSafeInteger(priceGold) || !Number.isSafeInteger(quantity) || quantity < 1 || quantity > 100) return invalidAction();
    const denied = yield* chargeGold(key, requestId, priceGold * quantity, now);
    if (denied) return denied;
    yield* inventoryChange(...key, requestId, 'seed:' + cropId, quantity, now);
    return null;
  }

  if (action === 'fulfill_order') {
    const order = farmOrders.get(orderId);
    if (!order) return invalidAction();
    const [claim] = yield ['SELECT order_id FROM garden_order_claims WHERE actor_id=? AND game_id=? AND order_id=?', ...key, orderId];
    if (claim) return error(409, 'GARDEN_ORDER_FULFILLED', 'Đơn hàng đã được giao.');
    const inputs = order.items.map(({ cropId, quantity }) => ({ itemId: 'crop:' + cropId, quantity }));
    const denied = yield* consumeInputs(key, requestId, inputs, now);
    if (denied) return denied;
    yield ['INSERT INTO garden_order_claims (actor_id, game_id, order_id, claimed_at_ms) VALUES (?, ?, ?, ?)', ...key, orderId, now];
    yield* inventoryChange(...key, requestId, 'gold', order.rewardGold, now);
    yield* inventoryChange(...key, requestId, 'xp', order.rewardXp, now);
    return null;
  }

  if (action === 'unlock_tier') {
    const tiers = skyTiers.slice(1);
    const requested = Object.hasOwn(payload, 'tier');
    const target = requested ? tiers.find(tier => tier.tier === payload.tier) : null;
    if (requested && !target) return invalidAction();
    const slots = yield ['SELECT slot_id FROM garden_slots WHERE actor_id=? AND game_id=?', ...key];
    const unlockedTiers = new Set(slots.map(slot => slotTier.get(slot.slot_id)));
    const tier = target ?? tiers.find(tier => !unlockedTiers.has(tier.tier));
    if (!tier || unlockedTiers.has(tier.tier)) return error(409, 'GARDEN_TIER_UNLOCKED', 'Tầng mây đã mở.');
    if (!unlockedTiers.has(tier.tier - 1)) {
      return error(409, 'GARDEN_TIER_LOCKED', 'Hãy mở tầng mây trước đó.');
    }
    const denied = yield* chargeGold(key, requestId, tier.costGold, now);
    if (denied) return denied;
    yield* insertSlots(...key, tier.slotIds);
    return null;
  }

  if (!station && !isCropSlot(gameId, slotId)) return invalidAction();
  const [slot] = yield ['SELECT job_id, pot_level FROM garden_slots WHERE actor_id=? AND game_id=? AND slot_id=?', ...key, slotId];
  if (!slot) return error(409, 'GARDEN_SLOT_LOCKED', 'Ô trồng chưa được mở.');
  const pot = sky ? skyPots[slot.pot_level - 1] : null;
  const planting = action === 'plant';
  const crop = planting ? game.crops.get(cropId) : null;
  if (planting && !crop) return invalidAction();

  if (planting || stationAction?.start || action === 'upgrade_pot') {
    if (slot.job_id !== null) return error(409, 'GARDEN_SLOT_OCCUPIED', 'Ô này đang có công việc.');
    if (action === 'upgrade_pot') {
      const next = skyPots[slot.pot_level];
      if (!next) return error(409, 'GARDEN_POT_MAX_LEVEL', 'Chậu đã đạt cấp cao nhất.');
      const denied = yield* chargeGold(key, requestId, next.costGold, now);
      if (denied) return denied;
      yield ['UPDATE garden_slots SET pot_level=pot_level+1 WHERE actor_id=? AND game_id=? AND slot_id=?', ...key, slotId];
      return null;
    }
    if (station) {
      const denied = yield* consumeInputs(key, requestId, station.inputs, now);
      if (denied) return denied;
      yield* startJob(key, slotId, requestId, stationAction.kind, station.id, now, now + station.growthMs);
      return null;
    }
    if (!(yield* inventoryChange(...key, requestId, 'seed:' + cropId, -1, now))) {
      return error(409, 'GARDEN_INSUFFICIENT_SEED', 'Kho đã hết hạt giống.');
    }
    const growthMs = Math.ceil(crop.growthMs * (pot?.growthPercent ?? 100) / 100);
    const readyAtMs = now + growthMs;
    yield* startJob(key, slotId, requestId, 'crop', cropId, now, readyAtMs, sky ? bug.present : bug.none);
    yield* enqueueCropReady(key, requestId, readyAtMs, now);
    return null;
  }

  if (slot.job_id !== jobId) return error(409, 'GARDEN_JOB_CHANGED', 'Công việc trong ô đã thay đổi.');
  const [job] = yield ['SELECT crop_id, job_kind, ready_at_ms, watered_at_ms, bug_state FROM garden_jobs WHERE actor_id=? AND game_id=? AND job_id=?', ...key, jobId];
  if (job.job_kind !== (stationAction?.kind ?? 'crop')) return invalidAction();
  if (action === 'water') {
    if (job.watered_at_ms !== null) return error(409, 'GARDEN_ALREADY_WATERED', 'Cây đã được tưới.');
    const previousReadyAtMs = Number(job.ready_at_ms);
    const remaining = Math.max(0, previousReadyAtMs - now);
    const readyAtMs = helping ? previousReadyAtMs - Math.floor(remaining / 5) : previousReadyAtMs;
    yield ['UPDATE garden_jobs SET watered_at_ms=?, ready_at_ms=? WHERE actor_id=? AND game_id=? AND job_id=?', now, readyAtMs, ...key, jobId];
    if (readyAtMs !== previousReadyAtMs) yield* enqueueCropReady(key, jobId, readyAtMs, now);
    return null;
  }
  if (action === 'catch_bug') {
    if (job.bug_state !== bug.present) return error(409, 'GARDEN_NO_BUG', 'Cây hiện không có bọ.');
    yield ['UPDATE garden_jobs SET bug_state=? WHERE actor_id=? AND game_id=? AND job_id=?', bug.caught, ...key, jobId];
    return null;
  }

  const readyAtMs = Number(job.ready_at_ms);
  if (now < readyAtMs) return error(409, 'GARDEN_NOT_READY', 'Chưa tới giờ thu hoạch.', { readyAtMs });
  if (!station && job.watered_at_ms === null) return error(409, 'GARDEN_NEEDS_WATER', 'Cần tưới cây trước khi thu hoạch.');

  yield* finishJob(key, slotId, jobId, now);
  if (station) {
    for (const { itemId, quantity } of station.outputs) {
      yield* inventoryChange(...key, requestId, itemId, quantity, now);
    }
    return null;
  }
  const harvestQuantity = 1 + (pot?.bonusYield ?? 0) + (job.bug_state === bug.caught ? skyBugBonus : 0);
  yield* inventoryChange(...key, requestId, 'seed:' + job.crop_id, 1, now);
  yield* inventoryChange(...key, requestId, 'crop:' + job.crop_id, harvestQuantity, now);
  yield* inventoryChange(...key, requestId, 'gold', game.crops.get(job.crop_id).gold, now);
  yield* awardWeekly(key, now);
  return null;
}

function* helpFriend(actorId, gameId, game, requestId, payload, action, now) {
  const { targetUserId, slotId, jobId } = payload;
  const jobKey = ':job:' + targetUserId + ':' + jobId;
  const [priorHelp] = yield [`
    SELECT 1 FROM garden_ledger WHERE actor_id=? AND game_id=? AND request_id=? AND item_id='help_points'`,
    actorId, gameId, jobKey];
  if (priorHelp) return error(409, 'GARDEN_HELP_ALREADY_RECORDED', 'Bạn đã giúp công việc này.');
  if ((yield* dailyHelpPoints(actorId, now)) >= dailyHelpLimit) {
    return error(429, 'GARDEN_HELP_DAILY_LIMIT', 'Bạn đã dùng hết lượt trợ giúp hôm nay.');
  }

  const ownerRequest = ':help:' + actorId + ':' + requestId;
  const denied = yield* mutate(targetUserId, gameId, game, ownerRequest, { action: friendActions.get(action), slotId, jobId }, now, true);
  if (denied) return denied;
  yield [`
    INSERT INTO garden_ledger (actor_id, game_id, request_id, item_id, delta, created_at_ms)
    VALUES (?, ?, ?, 'help_points', 1, ?)`, actorId, gameId, jobKey, now];
  yield* awardWeekly([actorId, gameId], now);
  yield* enqueueGardenEvent([targetUserId, gameId], 'help:' + actorId + ':' + jobId,
    { type: 'friend_helped', helperId: actorId, action, jobId }, now, now);
  return null;
}

function* bumpRevision(key, now) {
  const [ownerId, gameId] = key;
  const [profile] = yield ['UPDATE garden_profiles SET version=version+1 WHERE actor_id=? AND game_id=? RETURNING version', ...key];
  const event = { type: 'garden-updated', gameId, ownerId, revision: Number(profile.version) };
  yield* enqueueGardenEvent(key, 'revision:' + event.revision, event, now);
  return event;
}

function* applyAction(actorId, gameId, game, requestId, payload, hash) {
  const action = actionName(payload);
  const helping = friendActions.has(action);
  const { targetUserId, slotId, jobId } = payload;
  if (helping) {
    if (!validId(targetUserId) || targetUserId === actorId || !isSlotId(slotId) || !validId(jobId) ||
        Object.keys(payload).some(field => !['action', 'targetUserId', 'slotId', 'jobId'].includes(field))) return invalidAction();
    // Serialize a helper's daily limit across game modes and order reciprocal help consistently.
    const accounts = yield [`
      SELECT id FROM garden_identity.users
      WHERE id IN (?, ?) AND suspended=0 ORDER BY id FOR NO KEY UPDATE`, actorId, targetUserId];
    if (accounts.length !== 2) return friendNotFound();
    const profile = yield* accessibleGarden(actorId, gameId, targetUserId);
    if (!profile) return friendNotFound();
    if (action === 'harvest_friend' && profile.allow_friend_help_harvest !== 1) {
      return error(403, 'GARDEN_FRIEND_HARVEST_DISABLED', 'Chủ vườn đã tắt quyền thu hoạch hộ.');
    }
  }
  yield* lockProfile(actorId, gameId, game);
  const key = [actorId, gameId, requestId];
  const [previous] = yield ['SELECT payload_hash, status, response_json FROM garden_commands WHERE actor_id=? AND game_id=? AND request_id=?', ...key];
  if (previous) {
    return previous.payload_hash === hash
      ? { status: previous.status, body: typeof previous.response_json === 'string' ? JSON.parse(previous.response_json) : previous.response_json }
      : error(409, 'GARDEN_REQUEST_CONFLICT', 'Mã yêu cầu đã được dùng với nội dung khác.');
  }

  const now = yield* nowMs();
  let result = helping
    ? yield* helpFriend(actorId, gameId, game, requestId, payload, action, now)
    : yield* mutate(actorId, gameId, game, requestId, payload, now);
  if (result) {
    result.body.serverNowMs = now;
  } else {
    const event = yield* bumpRevision([actorId, gameId], now);
    const ownerEvent = helping ? yield* bumpRevision([targetUserId, gameId], now) : null;
    const state = yield* stateFor(actorId, gameId, event.revision, now);
    result = { status: 200, body: state, event, ownerEvent };
  }
  yield [`
    INSERT INTO garden_commands (actor_id, game_id, request_id, payload_hash, status, response_json, created_at_ms)
    VALUES (?, ?, ?, ?, ?, ?, ?)`, ...key, hash, result.status, JSON.stringify(result.body), now];
  return result;
}

function* friendGarden(actorId, gameId, userId, visit) {
  const profile = yield* accessibleGarden(actorId, gameId, userId);
  if (!profile) return friendNotFound();
  const serverNowMs = yield* nowMs();
  yield* insertSlots(userId, gameId, starterSlotIds(gameId));
  const slots = cropSlots(yield* slotsFor(userId, gameId), gameId);
  const version = Number(profile.version);
  return { status: 200, body: { gameId, userId, serverNowMs, version, revision: version, slots, allowFriendHelpHarvest: profile.allow_friend_help_harvest === 1, ...(visit ? { visited: true } : {}) } };
}

function* leaderboard(actorId, gameId) {
  const serverNowMs = yield* nowMs();
  const weekStartMs = weekStart(serverNowMs);
  const rows = yield [`
    SELECT u.id, u.name, u.username, s.score FROM garden_weekly_scores s JOIN garden_identity.users u ON u.id=s.actor_id
    JOIN garden_profiles p ON p.actor_id=s.actor_id AND p.game_id=s.game_id
    WHERE s.game_id=? AND s.week_start_ms=? AND u.suspended=0 AND (u.id=? OR (p.allow_friend_visit=1 AND ${friendsOnly}))
    ORDER BY s.score DESC, u.id LIMIT 50`, gameId, weekStartMs, actorId, ...friendParams(actorId)];
  return { gameId, scope: 'friends', serverNowMs, weekStartMs, entries: rows.map((row, index) => ({
    rank: index + 1, userId: row.id, name: row.name, username: row.username, score: Number(row.score)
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
