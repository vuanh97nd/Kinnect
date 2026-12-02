import { createGardenService, gardenAvailability } from './engine.js';
import { createSqliteGardenStore } from './sqlite.js';
import { games } from './catalog.js';
import { inviteGarden, shareGardenMilestone } from './node-social.js';
import { flushGardenOutbox } from './outbox.js';

export function createNodeGardenRoute(db, { env, clock, authenticate, notify, notifyInvite, sendPush }) {
  let store;
  const gardenStore = () => store ??= createSqliteGardenStore(db, { clock });
  const routeRequest = async ({ req, path, actorId, json, readBody }) => {
    if (!path.startsWith('/api/games/gardens/')) return false;
    const match = /^\/api\/games\/gardens\/([^/]+)\/(me|actions|invite|share|leaderboard|friends\/([A-Za-z0-9_-]{1,96})(\/visit)?)$/.exec(path);
    if (!match) {
      json(404, { code: 'GARDEN_ROUTE_NOT_FOUND', error: 'Không tìm thấy đường dẫn vườn.' });
      return true;
    }
    const [, gameId, route, friendId, visit] = match;
    const unavailable = gardenAvailability(gameId, env);
    if (unavailable) {
      json(unavailable.status, unavailable.body);
      return true;
    }
    const method = ['actions', 'invite', 'share'].includes(route) || visit ? 'POST' : 'GET';
    if (req.method !== method) {
      json(405, { code: 'GARDEN_METHOD_NOT_ALLOWED', error: 'Phương thức không hợp lệ.' }, { Allow: method });
      return true;
    }
    const gardens = createGardenService(gardenStore());
    if (route === 'actions') {
      const result = await gardens.action(actorId, gameId, await readBody(req, 4096));
      if (result.event) notify(result.event);
      if (result.ownerEvent) notify(result.ownerEvent);
      json(result.status, result.body);
    } else if (route === 'invite' || route === 'share') {
      const input = await readBody(req, 4096);
      if (authenticate(req) !== actorId) {
        json(401, { code: 'GARDEN_AUTH_REQUIRED', error: 'Vui lòng đăng nhập.' });
        return true;
      }
      const result = route === 'invite'
        ? inviteGarden(gardenStore(), actorId, gameId, input)
        : shareGardenMilestone(gardenStore(), actorId, gameId, input);
      if (result.notifications) notifyInvite(result);
      json(result.status, result.body);
    } else if (friendId) {
      if (visit && Object.keys(await readBody(req, 4096)).length !== 0) {
        json(400, { code: 'GARDEN_INVALID_VISIT', error: 'Yêu cầu thăm vườn chỉ nhận đối tượng rỗng.' });
        return true;
      }
      const result = gardens.friend(actorId, gameId, friendId, { visit: !!visit });
      json(result.status, result.body);
    } else if (route === 'leaderboard') {
      const scope = new URL(req.url, 'http://localhost').searchParams.get('scope');
      if (scope !== null && scope !== 'friends') {
        json(400, { code: 'GARDEN_INVALID_SCOPE', error: 'Bảng xếp hạng chỉ hỗ trợ phạm vi bạn bè.' });
      } else {
        json(200, gardens.leaderboard(actorId, gameId));
      }
    } else {
      json(200, gardens.me(actorId, gameId));
    }
    return true;
  };

  let flushing;
  routeRequest.flushOutbox = () => {
    const gameIds = [...games.keys()].filter(gameId => !gardenAvailability(gameId, env));
    if (!gameIds.length) return Promise.resolve(0);
    flushing ??= flushGardenOutbox(gardenStore(), { gameIds, sendPush }).finally(() => { flushing = null; });
    return flushing;
  };
  return routeRequest;
}
