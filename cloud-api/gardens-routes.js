import { error, friendNotFound, friendParams, friendsOnly, validId } from '../lib/games/gardens/access.js';
import { games } from '../lib/games/gardens/catalog.js';
import { createGardenService, gardenAvailability, lockProfile } from '../lib/games/gardens/engine.js';
import { createPostgresGardenStore } from '../lib/games/gardens/postgres.js';
import { nativeChatRoute } from './native-chat.js';

const gardenRoute = /^\/api\/games\/gardens\/([^/]+)\/(me|actions|invite|share|leaderboard|friends\/([A-Za-z0-9_-]{1,96})(\/visit)?)$/;
const bodyLimit = 4096;
const appOrigin = 'https://app.kinnect.io.vn';

async function readBody(request) {
  const mediaType = request.headers.get('Content-Type')?.split(';')[0].trim().toLowerCase();
  if (mediaType !== 'application/json') return error(415, 'GARDEN_JSON_REQUIRED', 'Yêu cầu phải dùng JSON.');
  const origin = request.headers.get('Origin');
  if (origin && origin !== new URL(request.url).origin) return error(403, 'GARDEN_ORIGIN_REJECTED', 'Nguồn yêu cầu không hợp lệ.');
  const tooLarge = () => error(413, 'GARDEN_BODY_TOO_LARGE', 'Dữ liệu quá lớn.');
  if (Number(request.headers.get('Content-Length')) > bodyLimit) return tooLarge();

  const reader = request.body?.getReader();
  const decoder = new TextDecoder();
  let raw = '';
  let size = 0;
  try {
    if (reader) {
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        size += value.byteLength;
        if (size > bodyLimit) {
          await reader.cancel();
          return tooLarge();
        }
        raw += decoder.decode(value, { stream: true });
      }
      raw += decoder.decode();
    }
    const input = JSON.parse(raw || '{}');
    if (input && typeof input === 'object' && !Array.isArray(input)) return { input };
  } catch {
    // Invalid JSON and truncated request streams share the same response.
  } finally {
    reader?.releaseLock();
  }
  return error(400, 'GARDEN_INVALID_JSON', 'Dữ liệu JSON không hợp lệ.');
}

async function inviteGarden({ request, store, user, gameId, input, client, chatEnvironment, json, runBackground }) {
  const { targetUserId, groupId } = input;
  if (Object.keys(input).length !== 1 || !validId(targetUserId ?? groupId) || targetUserId === user.id) {
    return error(400, 'GARDEN_INVALID_INVITE', 'Chọn một người bạn hoặc một nhóm để gửi lời mời.');
  }
  const game = games.get(gameId);
  const denied = await store.run(function* () {
    if (targetUserId) {
      const [target] = yield [`
        SELECT u.profile FROM garden_identity.users u WHERE u.id=? AND u.suspended=0 AND ${friendsOnly}`,
        targetUserId, ...friendParams(user.id)];
      if (!target) return friendNotFound();
      if (target.profile?.dm_mode === 'nobody') return error(403, 'GARDEN_INVITE_DM_DISABLED', 'Người dùng đã tắt nhận tin nhắn.');
    }
    yield* lockProfile(user.id, gameId, game);
    const [profile] = yield ['SELECT allow_friend_visit FROM garden_profiles WHERE actor_id=? AND game_id=?', user.id, gameId];
    if (!profile.allow_friend_visit) return error(403, 'GARDEN_VISITS_DISABLED', 'Bạn đã tắt quyền thăm vườn.');
    return null;
  });
  if (denied) return denied;

  const env = await chatEnvironment();
  if (!env.CHAT_DB) return error(503, 'GARDEN_CHAT_UNAVAILABLE', 'Dịch vụ nhắn tin chưa sẵn sàng.');
  const deepLink = '/games/' + gameId + '?visit=' + encodeURIComponent(user.id);
  const chatPath = groupId ? '/api/groups/' + groupId + '/messages' : '/api/users/' + targetUserId + '/messages';
  const chatRequest = new Request(new URL(chatPath, request.url), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ body: 'Mời bạn ghé ' + game.name + '! ' + appOrigin + deepLink })
  });
  const response = await nativeChatRoute({ request: chatRequest, env, client, user, json, runBackground, gardenInvite: true });
  if (!response || response.status === 404) return groupId
    ? error(404, 'GARDEN_GROUP_NOT_FOUND', 'Không tìm thấy nhóm.')
    : friendNotFound();
  const body = await response.json();
  if (response.status === 201) return { status: 201, body: { messageId: body.message.id, deepLink } };
  return { status: response.status, body };
}

const milestones = new Map([
  ['first_harvest', {
    query: "SELECT 1 FROM garden_jobs WHERE actor_id=? AND game_id=? AND job_kind='crop' AND harvested_at_ms IS NOT NULL LIMIT 1",
    text: 'đã hoàn thành vụ thu hoạch đầu tiên'
  }],
  ['first_help', {
    query: "SELECT 1 FROM garden_ledger WHERE actor_id=? AND game_id=? AND item_id='help_points' LIMIT 1",
    text: 'đã giúp bạn bè lần đầu'
  }],
  ['first_order', {
    game: 'farm',
    query: 'SELECT 1 FROM garden_order_claims WHERE actor_id=? AND game_id=? LIMIT 1',
    text: 'đã giao đơn hàng đầu tiên'
  }],
  ['sky_tier_2', {
    game: 'sky-garden',
    query: 'SELECT 1 FROM garden_slots WHERE actor_id=? AND game_id=? AND slot_id=5',
    text: 'đã mở tầng mây thứ hai'
  }]
]);

function shareGardenMilestone(store, actorId, gameId, input) {
  const { milestoneId } = input;
  const milestone = milestones.get(milestoneId);
  if (Object.keys(input).length !== 1 || !milestone || (milestone.game && milestone.game !== gameId)) {
    return error(400, 'GARDEN_INVALID_MILESTONE', 'Mốc thành tích không hợp lệ.');
  }

  return store.run(function* () {
    const [achieved] = yield [milestone.query, actorId, gameId];
    if (!achieved) return error(403, 'GARDEN_MILESTONE_NOT_ACHIEVED', 'Bạn chưa đạt mốc thành tích này.');

    const id = crypto.randomUUID();
    const body = 'Tôi ' + milestone.text + ' trong ' + games.get(gameId).name + '!';
    const created = Date.now();
    const data = {
      id, user_id: actorId, body, visibility: 'public', category: 'community', created,
      reactions: [], comments: [], gardenMilestone: { gameId, milestoneId }
    };
    yield [`INSERT INTO garden_identity.feed_snapshot (id, author_id, body, visibility, hidden, created, data)
      VALUES (?, ?, ?, 'public', 0, ?, ?::jsonb)`, id, actorId, body, created, JSON.stringify(data)];
    return { status: 201, body: { id, milestoneId } };
  });
}

export async function gardensRoute({ request, env, client, authenticate, chatEnvironment, json, runBackground }) {
  const respond = ({ status, body }) => json(body, status);
  const user = await authenticate();
  if (!user) return respond(error(401, 'GARDEN_AUTH_REQUIRED', 'Vui lòng đăng nhập.'));

  const url = new URL(request.url);
  const match = gardenRoute.exec(url.pathname);
  if (!match) return respond(error(404, 'GARDEN_ROUTE_NOT_FOUND', 'Không tìm thấy đường dẫn vườn.'));
  const [, gameId, route, friendId, visit] = match;
  const unavailable = gardenAvailability(gameId, env);
  if (unavailable) return respond(unavailable);

  const method = visit || ['actions', 'invite', 'share'].includes(route) ? 'POST' : 'GET';
  if (request.method !== method) {
    return json({ code: 'GARDEN_METHOD_NOT_ALLOWED', error: 'Phương thức không hợp lệ.' }, 405, { Allow: method });
  }
  const store = createPostgresGardenStore(client);
  const gardens = createGardenService(store);

  if (route === 'leaderboard') {
    const scope = url.searchParams.get('scope');
    if (scope !== null && scope !== 'friends') {
      return respond(error(400, 'GARDEN_INVALID_SCOPE', 'Bảng xếp hạng chỉ hỗ trợ phạm vi bạn bè.'));
    }
    return json(await gardens.leaderboard(user.id, gameId));
  }
  if (route === 'me') return json(await gardens.me(user.id, gameId));
  if (friendId && !visit) return respond(await gardens.friend(user.id, gameId, friendId));

  const parsed = await readBody(request);
  if (!parsed.input) return respond(parsed);
  const { input } = parsed;
  if (route === 'actions') return respond(await gardens.action(user.id, gameId, input));
  if (visit) {
    if (Object.keys(input).length !== 0) {
      return respond(error(400, 'GARDEN_INVALID_VISIT', 'Yêu cầu thăm vườn chỉ nhận đối tượng rỗng.'));
    }
    return respond(await gardens.friend(user.id, gameId, friendId, { visit: true }));
  }
  if (!await authenticate()) return respond(error(401, 'GARDEN_AUTH_REQUIRED', 'Vui lòng đăng nhập.'));
  return respond(route === 'share'
    ? await shareGardenMilestone(store, user.id, gameId, input)
    : await inviteGarden({ request, store, user, gameId, input, client, chatEnvironment, json, runBackground }));
}
