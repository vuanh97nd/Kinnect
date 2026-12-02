import { createGardenService, gardenAvailability } from './engine.js';
import { createSqliteGardenStore } from './sqlite.js';

export function createNodeGardenRoute(db, { env, clock, notify }) {
  let gardens;
  return async ({ req, path, actorId, json, readBody }) => {
    if (!path.startsWith('/api/games/gardens/')) return false;
    const match = /^\/api\/games\/gardens\/([^/]+)\/(me|actions|leaderboard|friends\/([A-Za-z0-9_-]{1,96})(\/visit)?)$/.exec(path);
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
    const method = route === 'actions' || visit ? 'POST' : 'GET';
    if (req.method !== method) {
      json(405, { code: 'GARDEN_METHOD_NOT_ALLOWED', error: 'Phương thức không hợp lệ.' }, { Allow: method });
      return true;
    }
    gardens ??= createGardenService(createSqliteGardenStore(db, { clock }));
    if (route === 'actions') {
      const result = await gardens.action(actorId, gameId, await readBody(req, 4096));
      if (result.event) notify(actorId, result.event);
      json(result.status, result.body);
    } else if (friendId) {
      if (visit && Object.keys(await readBody(req, 4096)).length !== 0) {
        json(400, { code: 'GARDEN_INVALID_VISIT', error: 'Y?u c?u th?m v??n ch? nh?n ??i t??ng r?ng.' });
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
}
