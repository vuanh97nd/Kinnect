import { friendParams, friendsOnly } from './access.js';

const leaseMs = 60_000;
const maxRecipients = 50;

export function* enqueueGardenEvent(key, dedupeKey, event, now, dueAtMs = null) {
  yield [`
    INSERT INTO garden_outbox
      (actor_id, game_id, version, dedupe_key, kind, due_at_ms, event_json, created_at_ms, published_at_ms)
    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
    ON CONFLICT (actor_id, game_id, dedupe_key) DO NOTHING`,
    ...key, event.revision ?? null, dedupeKey, event.type, dueAtMs, JSON.stringify(event), now,
    dueAtMs === null ? now : null];
}

export function* enqueueCropReady(key, jobId, readyAtMs, now) {
  yield* enqueueGardenEvent(key, `crop:${jobId}:${readyAtMs}`, { type: 'crop_ready', jobId }, now, readyAtMs);
}

function* claimBatch(actorId, gameId, now) {
  // Lock the profile before reading jobs and preferences, as in garden actions.
  const [recipient] = yield [`
    SELECT p.garden_push_enabled, p.allow_friend_visit, p.allow_friend_help_harvest, u.suspended
    FROM garden_profiles p JOIN garden_identity.users u ON u.id=p.actor_id
    WHERE p.actor_id=? AND p.game_id=? FOR UPDATE OF p`, actorId, gameId];
  const rows = yield [`
    SELECT dedupe_key, kind, due_at_ms, event_json FROM garden_outbox
    WHERE actor_id=? AND game_id=? AND published_at_ms IS NULL AND due_at_ms<=?
      AND (claim_until_ms IS NULL OR claim_until_ms<=?)
    ORDER BY due_at_ms, dedupe_key`, actorId, gameId, now, now];
  const counts = { crop_ready: 0, friend_helped: 0 };
  const keys = [];
  for (const row of rows) {
    let eligible = false;
    if (recipient?.suspended === 0 && recipient.garden_push_enabled === 1) {
      const event = typeof row.event_json === 'string' ? JSON.parse(row.event_json) : row.event_json;
      if (row.kind === 'crop_ready') {
        const [job] = yield [`
          SELECT 1 FROM garden_jobs j JOIN garden_slots s
            ON s.actor_id=j.actor_id AND s.game_id=j.game_id AND s.slot_id=j.slot_id AND s.job_id=j.job_id
          WHERE j.actor_id=? AND j.game_id=? AND j.job_id=? AND j.job_kind='crop'
            AND j.harvested_at_ms IS NULL AND j.ready_at_ms=?`, actorId, gameId, event.jobId, row.due_at_ms];
        eligible = !!job;
      } else if (recipient.allow_friend_visit === 1 &&
                 (event.action !== 'harvest_friend' || recipient.allow_friend_help_harvest === 1)) {
        const [helper] = yield [`
          SELECT 1 FROM garden_identity.users u WHERE u.id=? AND u.suspended=0 AND ${friendsOnly}`,
          event.helperId, ...friendParams(actorId)];
        eligible = !!helper;
      }
    }
    const [claimed] = yield [`
      UPDATE garden_outbox SET published_at_ms=?, claim_until_ms=?
      WHERE actor_id=? AND game_id=? AND dedupe_key=? AND published_at_ms IS NULL
        AND (claim_until_ms IS NULL OR claim_until_ms<=?) RETURNING dedupe_key`,
      eligible ? null : now, eligible ? now + leaseMs : null, actorId, gameId, row.dedupe_key, now];
    if (eligible && claimed) {
      keys.push(row.dedupe_key);
      counts[row.kind]++;
    }
  }
  return { counts, keys };
}

export async function flushGardenOutbox(store, { gameIds, sendPush }) {
  if (!gameIds.length) return 0;
  const { recipients, now } = await store.run(function* () {
    const [clock] = yield ['SELECT garden_now_ms() AS now_ms'];
    const now = Number(clock.now_ms);
    const recipients = yield [`
      SELECT actor_id, game_id FROM garden_outbox
      WHERE due_at_ms<=? AND published_at_ms IS NULL AND (claim_until_ms IS NULL OR claim_until_ms<=?)
        AND game_id IN (${gameIds.map(() => '?').join(', ')})
      GROUP BY actor_id, game_id ORDER BY MIN(due_at_ms), actor_id, game_id LIMIT ?`,
      now, now, ...gameIds, maxRecipients];
    return { recipients, now };
  });

  const deliveries = await Promise.allSettled(recipients.map(async ({ actor_id: actorId, game_id: gameId }) => {
    const { counts, keys } = await store.run(() => claimBatch(actorId, gameId, now));
    if (!keys.length) return false;
    await sendPush(actorId, { gameId, counts, url: '/games/' + gameId });
    await store.run(function* () {
      for (const key of keys) {
        yield [`
          UPDATE garden_outbox SET published_at_ms=garden_now_ms(), claim_until_ms=NULL
          WHERE actor_id=? AND game_id=? AND dedupe_key=? AND claim_until_ms=?`,
          actorId, gameId, key, now + leaseMs];
      }
    });
    return true;
  }));
  const failed = deliveries.find(result => result.status === 'rejected');
  if (failed) throw failed.reason;
  return deliveries.filter(result => result.value === true).length;
}
