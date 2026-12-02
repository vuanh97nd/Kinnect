import { randomUUID } from 'node:crypto';
import { error, friendNotFound, friendParams, friendsOnly, validId } from './access.js';
import { games } from './catalog.js';
import { lockProfile } from './engine.js';

const appOrigin = 'https://app.kinnect.io.vn';
const inviteFields = ['targetUserId', 'groupId'];

export function inviteGarden(store, actorId, gameId, input) {
  const { targetUserId, groupId } = input;
  const fields = Object.keys(input);
  if (fields.length !== 1 || !inviteFields.includes(fields[0]) || !validId(input[fields[0]]) || targetUserId === actorId) {
    return error(400, 'GARDEN_INVALID_INVITE', 'Chọn một người bạn hoặc một nhóm để gửi lời mời.');
  }

  return store.run(function* () {
    const [actor] = yield ['SELECT suspended FROM users WHERE id=?', actorId];
    if (actor?.suspended !== 0) return error(401, 'GARDEN_AUTH_REQUIRED', 'Vui lòng đăng nhập.');

    let recipients;
    if (targetUserId) {
      const [target] = yield [`
        SELECT u.dm_mode FROM users u WHERE u.id=? AND u.suspended=0 AND ${friendsOnly}`,
        targetUserId, ...friendParams(actorId)];
      if (!target) return friendNotFound();
      if (target.dm_mode === 'nobody') return error(403, 'GARDEN_INVITE_DM_DISABLED', 'Người dùng đã tắt nhận tin nhắn.');
      recipients = [targetUserId];
    } else {
      const [membership] = yield ['SELECT 1 FROM group_members WHERE group_id=? AND user_id=?', groupId, actorId];
      if (!membership) return error(404, 'GARDEN_GROUP_NOT_FOUND', 'Không tìm thấy nhóm.');
      const members = yield [`
        SELECT u.id FROM group_members m JOIN users u ON u.id=m.user_id
        WHERE m.group_id=? AND u.id<>? AND u.suspended=0 AND NOT EXISTS (
          SELECT 1 FROM blocks b WHERE (b.actor=? AND b.target=u.id) OR (b.target=? AND b.actor=u.id)
        )`, groupId, actorId, actorId, actorId];
      if (!members.length) return error(403, 'GARDEN_INVITE_NO_RECIPIENTS', 'Không có thành viên có thể nhận lời mời.');
      recipients = members.map(member => member.id);
    }

    const game = games.get(gameId);
    yield* lockProfile(actorId, gameId, game);
    const [profile] = yield ['SELECT allow_friend_visit FROM garden_profiles WHERE actor_id=? AND game_id=?', actorId, gameId];
    if (!profile.allow_friend_visit) return error(403, 'GARDEN_VISITS_DISABLED', 'Bạn đã tắt quyền thăm vườn.');

    const kind = groupId ? 'group' : 'direct';
    const deepLink = '/games/' + gameId + '?visit=' + encodeURIComponent(actorId);
    const messageId = randomUUID();
    const content = 'Mời bạn ghé ' + game.name + '! ' + appOrigin + deepLink;
    const [latest] = groupId
      ? yield ['SELECT MAX(created) AS created FROM group_messages WHERE group_id=?', groupId]
      : yield [`SELECT MAX(created) AS created FROM messages
          WHERE (sender=? AND recipient=?) OR (sender=? AND recipient=?)`, actorId, targetUserId, targetUserId, actorId];
    const created = Math.max(Date.now(), (latest.created ?? 0) + 1);
    if (groupId) {
      yield ['INSERT INTO group_messages (id, group_id, sender, body, created) VALUES (?, ?, ?, ?, ?)',
        messageId, groupId, actorId, content, created];
    } else {
      yield ['INSERT INTO messages (id, sender, recipient, body, created) VALUES (?, ?, ?, ?, ?)',
        messageId, actorId, targetUserId, content, created];
    }
    const notifications = [];
    for (const userId of [actorId, ...recipients]) {
      const conversation = groupId ?? (userId === actorId ? targetUserId : actorId);
      yield ['DELETE FROM hidden_conversations WHERE kind=? AND conversation_id=? AND user_id=?', kind, conversation, userId];
      if (userId === actorId) continue;
      const id = randomUUID();
      yield [`INSERT INTO notifications (id, user_id, actor, kind, ref, created) VALUES (?, ?, ?, ?, ?, ?)`,
        id, userId, actorId, groupId ? 'group_message' : 'message', groupId ?? messageId, created];
      if (groupId) yield ['INSERT INTO notification_targets (notification_id, comment_id) VALUES (?, ?)', id, messageId];
      notifications.push({ userId, id });
    }
    return { status: 201, body: { messageId, deepLink }, notifications, conversationUsers: [actorId, ...recipients] };
  });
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

export function shareGardenMilestone(store, actorId, gameId, input) {
  const { milestoneId } = input;
  const milestone = milestones.get(milestoneId);
  if (Object.keys(input).length !== 1 || !milestone || (milestone.game && milestone.game !== gameId)) {
    return error(400, 'GARDEN_INVALID_MILESTONE', 'Mốc thành tích không hợp lệ.');
  }

  return store.run(function* () {
    const [actor] = yield ['SELECT suspended FROM users WHERE id=?', actorId];
    if (actor?.suspended !== 0) return error(401, 'GARDEN_AUTH_REQUIRED', 'Vui lòng đăng nhập.');
    const [achieved] = yield [milestone.query, actorId, gameId];
    if (!achieved) return error(403, 'GARDEN_MILESTONE_NOT_ACHIEVED', 'Bạn chưa đạt mốc thành tích này.');

    const id = randomUUID();
    const content = 'Tôi ' + milestone.text + ' trong ' + games.get(gameId).name + '!';
    yield ["INSERT INTO posts (id, user_id, body, visibility, created) VALUES (?, ?, ?, 'public', ?)",
      id, actorId, content, Date.now()];
    yield ["INSERT INTO post_categories (post_id, category) VALUES (?, 'community')", id];
    return { status: 201, body: { id, milestoneId } };
  });
}
