export const validId = value => typeof value === 'string' && /^[A-Za-z0-9_-]{1,96}$/.test(value);
export const error = (status, code, message, details) => ({ status, body: { code, error: message, ...details } });

export const friendsOnly = `
  EXISTS (SELECT 1 FROM garden_identity.friendships f WHERE f.status='accepted'
    AND ((f.low_id=? AND f.high_id=u.id) OR (f.high_id=? AND f.low_id=u.id)))
  AND NOT EXISTS (SELECT 1 FROM garden_identity.blocks b
    WHERE (b.actor=? AND b.target=u.id) OR (b.target=? AND b.actor=u.id))`;
export const friendParams = actorId => [actorId, actorId, actorId, actorId];

export function* accessibleGarden(actorId, gameId, ownerId) {
  const [profile] = yield [`
    SELECT p.version, p.allow_friend_help_harvest FROM garden_profiles p JOIN garden_identity.users u ON u.id=p.actor_id
    WHERE p.game_id=? AND u.id=? AND u.suspended=0 AND p.allow_friend_visit=1 AND ${friendsOnly} FOR UPDATE OF p`,
    gameId, ownerId, ...friendParams(actorId)];
  return profile;
}

export const friendNotFound = () => error(404, 'GARDEN_FRIEND_NOT_FOUND', 'Không tìm thấy vườn bạn bè.');
