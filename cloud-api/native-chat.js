import { createHash, randomUUID } from 'node:crypto';
import { profile } from './profile.js';
import { createCloudChatRepository } from '../lib/cloud-chat-repository.js';
import { invalidateUsers } from './realtime.js';
import { notifyCallHub } from './call-hub.js';
import { decodeChatAttachment, formatAttachment, MAX_ATTACHMENT_JSON_CHARS } from './chat-attachments.js';
import { sendFcmChatMessage } from './firebase-push.js';
const fail = (status, message) => { throw Object.assign(Error(message), { status }); };
const pairId = (a, b) => 'dm-' + createHash('sha256').update(JSON.stringify([a, b].sort())).digest('hex').slice(0, 32);
const attachmentKind = mime => mime?.startsWith('image/') ? 'image' : mime?.startsWith('video/') ? 'video' : mime?.startsWith('audio/') ? 'audio' : 'file';
const normalizeNonce = raw => {
    if (typeof raw !== 'string') return randomUUID();
    const trimmed = raw.trim();
    if (!trimmed) return randomUUID();
    return /^[A-Za-z0-9_-]{16,80}$/.test(trimmed) ? trimmed : 'req_' + createHash('sha256').update(trimmed).digest('hex').slice(0, 28);
};
const SQL = {
    summaries: `SELECT c.*,p.hidden,p.muted,p.pinned,p.unread,
 (SELECT json_group_array(json_object('user_id',x.user_id,'role',x.role,'joined_at',x.joined_at)) FROM chat_members x WHERE x.conversation_id=c.id AND x.left_at IS NULL) members_json,
 (SELECT json_object('id',z.id,'body',z.body,'sender_id',z.sender_id,'created_at',z.created_at,'recalled_at',z.recalled_at) FROM chat_messages z WHERE z.conversation_id=c.id AND z.id NOT IN(SELECT message_id FROM chat_hidden_messages WHERE user_id=?) AND z.sender_id NOT IN(SELECT value FROM json_each(?)) ORDER BY z.created_at DESC,z.id DESC LIMIT 1) last_json,
 (SELECT COUNT(*) FROM chat_messages z WHERE z.conversation_id=c.id AND z.sender_id<>? AND z.id NOT IN(SELECT message_id FROM chat_hidden_messages WHERE user_id=?) AND z.sender_id NOT IN(SELECT value FROM json_each(?)) AND NOT EXISTS(SELECT 1 FROM chat_receipts r WHERE r.message_id=z.id AND r.user_id=? AND r.seen_at IS NOT NULL)) unread_count
 FROM chat_conversations c JOIN chat_members m ON m.conversation_id=c.id LEFT JOIN chat_preferences p ON p.conversation_id=c.id AND p.user_id=m.user_id WHERE m.user_id=? AND m.left_at IS NULL AND c.kind=? AND COALESCE(p.hidden,0)=0 ORDER BY c.created_at DESC LIMIT 100`,
    list: `SELECT c.*,p.hidden,p.muted,p.pinned,p.unread FROM chat_conversations c JOIN chat_members m ON m.conversation_id=c.id LEFT JOIN chat_preferences p ON p.conversation_id=c.id AND p.user_id=m.user_id WHERE m.user_id=? AND m.left_at IS NULL AND COALESCE(p.hidden,0)=0 ORDER BY c.created_at DESC LIMIT 100`,
    members: `SELECT * FROM chat_members WHERE conversation_id=? AND left_at IS NULL ORDER BY joined_at,user_id`,
    conversation: `SELECT c.* FROM chat_conversations c JOIN chat_members m ON m.conversation_id=c.id WHERE c.id=? AND m.user_id=? AND m.left_at IS NULL`,
    byId: `SELECT * FROM chat_conversations WHERE id=?`,
    last: `SELECT * FROM chat_messages WHERE conversation_id=? AND id NOT IN(SELECT message_id FROM chat_hidden_messages WHERE user_id=?) AND sender_id NOT IN(SELECT value FROM json_each(?)) ORDER BY created_at DESC,id DESC LIMIT 1`,
    unread: `SELECT COUNT(*) n FROM chat_messages m WHERE m.conversation_id=? AND m.sender_id<>? AND m.id NOT IN(SELECT message_id FROM chat_hidden_messages WHERE user_id=?) AND m.sender_id NOT IN(SELECT value FROM json_each(?)) AND NOT EXISTS(SELECT 1 FROM chat_receipts r WHERE r.message_id=m.id AND r.user_id=? AND r.seen_at IS NOT NULL)`,
    receipts: `SELECT * FROM chat_receipts WHERE message_id IN(SELECT value FROM json_each(?))`,
    reactions: `SELECT * FROM chat_reactions WHERE message_id IN(SELECT value FROM json_each(?))`,
    pins: `SELECT * FROM chat_pins WHERE message_id IN(SELECT value FROM json_each(?))`,
    files: `SELECT * FROM chat_attachment_refs WHERE message_id IN(SELECT value FROM json_each(?))`,
    saveAttachment: `INSERT INTO chat_attachment_refs(id,message_id,name,mime_type,byte_size,source_sha256,local_key) VALUES(?,?,?,?,?,?,?) ON CONFLICT(id) DO NOTHING`,
    attachmentByMessage: `SELECT * FROM chat_attachment_refs WHERE message_id=?`,
    createDirect: `INSERT INTO chat_conversations(id,kind,direct_pair,name,created_by,created_at) VALUES(?,'direct',?,'',?,?) ON CONFLICT(id) DO NOTHING`,
    createGroup: `INSERT INTO chat_conversations(id,kind,name,created_by,created_at) VALUES(?,'group',?,?,?)`,
    addMember: `INSERT INTO chat_members(conversation_id,user_id,role,joined_at) VALUES(?,?,?,?) ON CONFLICT(conversation_id,user_id) DO NOTHING`,
    addMembers: `INSERT INTO chat_members(conversation_id,user_id,role,joined_at) SELECT ?,json_extract(value,'$.id'),json_extract(value,'$.role'),? FROM json_each(?) WHERE true ON CONFLICT(conversation_id,user_id) DO NOTHING`,
    reveal: `UPDATE chat_preferences SET hidden=0,unread=0 WHERE conversation_id=? AND user_id=?`,
    revealAll: `UPDATE chat_preferences SET hidden=0,unread=0 WHERE conversation_id=? AND user_id IN(SELECT user_id FROM chat_members WHERE conversation_id=? AND left_at IS NULL)`,
    totalGroups: `SELECT COUNT(*) n FROM chat_members m JOIN chat_conversations c ON c.id=m.conversation_id WHERE m.user_id=? AND m.left_at IS NULL AND c.kind='group'`,
    markRead: `INSERT INTO chat_receipts(message_id,user_id,delivered_at,seen_at) SELECT z.id,?,?,? FROM chat_messages z JOIN chat_members m ON m.conversation_id=z.conversation_id WHERE z.conversation_id=? AND z.sender_id<>? AND m.user_id=? AND m.left_at IS NULL AND z.created_at>=m.joined_at AND z.id IN(SELECT value FROM json_each(?)) ON CONFLICT(message_id,user_id) DO UPDATE SET delivered_at=COALESCE(chat_receipts.delivered_at,excluded.delivered_at),seen_at=COALESCE(chat_receipts.seen_at,excluded.seen_at) WHERE chat_receipts.seen_at IS NULL`,
    replyTargets: `SELECT id,sender_id,body,kind,recalled_at FROM chat_messages WHERE conversation_id=? AND id IN(SELECT value FROM json_each(?))`,
    messageById: `SELECT m.*,c.kind AS conversation_kind FROM chat_messages m JOIN chat_conversations c ON c.id=m.conversation_id WHERE m.id=?`,
    recallMessage: `UPDATE chat_messages SET recalled_at=?,body='' WHERE id=? AND sender_id=? AND recalled_at IS NULL`,
    deleteAttachmentRefs: `DELETE FROM chat_attachment_refs WHERE message_id=?`,
    deletePin: `DELETE FROM chat_pins WHERE message_id=?`,
    hideMessage: `INSERT INTO chat_hidden_messages(message_id,user_id) VALUES(?,?) ON CONFLICT DO NOTHING`,
    upsertReaction: `INSERT INTO chat_reactions(message_id,user_id,reaction) VALUES(?,?,?) ON CONFLICT(message_id,user_id) DO UPDATE SET reaction=excluded.reaction`,
    deleteReaction: `DELETE FROM chat_reactions WHERE message_id=? AND user_id=?`,
    insertPin: `INSERT INTO chat_pins(message_id,pinned_by) VALUES(?,?) ON CONFLICT DO NOTHING`,
    getPreference: `SELECT * FROM chat_preferences WHERE conversation_id=? AND user_id=?`,
    savePreference: `INSERT INTO chat_preferences(conversation_id,user_id,hidden,muted,pinned,unread) VALUES(?,?,?,?,?,?) ON CONFLICT(conversation_id,user_id) DO UPDATE SET hidden=excluded.hidden,muted=excluded.muted,pinned=excluded.pinned,unread=excluded.unread`,
    renameGroup: `UPDATE chat_conversations SET name=? WHERE id=?`,
    leaveMember: `UPDATE chat_members SET left_at=? WHERE conversation_id=? AND user_id=? AND left_at IS NULL`,
    rejoinMember: `INSERT INTO chat_members(conversation_id,user_id,role,joined_at,left_at) VALUES(?,?,?,?,NULL) ON CONFLICT(conversation_id,user_id) DO UPDATE SET left_at=NULL,role=excluded.role,joined_at=excluded.joined_at`,
    setMemberRole: `UPDATE chat_members SET role=? WHERE conversation_id=? AND user_id=? AND left_at IS NULL`,
};
export async function nativeChatRoute({ request, env, client, user, json, runBackground, gardenInvite = false }) {
    const urlObj = new URL(request.url), path = urlObj.pathname, dm = path.match(/^\/api\/users\/([A-Za-z0-9_-]+)\/messages$/), group = path.match(/^\/api\/groups\/([A-Za-z0-9_-]+)(?:\/(messages|leave|members|roles))?$/), msgAction = path.match(/^\/api\/chat-messages\/(direct|group)\/([A-Za-z0-9-]+)(?:\/(recall|reaction|pin))?$/), prefRoute = path.match(/^\/api\/chat-preferences\/(direct|group)\/([A-Za-z0-9-]+)$/);
    if (!['/api/conversations', '/api/groups'].includes(path) && !dm && !group && !msgAction && !prefRoute) return null;
    const db = env.CHAT_DB;
    const blocked = (await client.query('SELECT target AS id FROM kinnect_core.blocks WHERE actor=$1 UNION SELECT actor AS id FROM kinnect_core.blocks WHERE target=$1', [user.id])).rows.map(x => x.id);
    const blockedSet = new Set(blocked);
    const suspendedIn = async ids => {
        const uniq = [...new Set((ids || []).filter(x => typeof x === 'string' && x))];
        if (!uniq.length) return [];
        return (await client.query('SELECT id FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended<>0', [uniq])).rows.map(x => x.id);
    };
    const excludedFor = async ids => [...new Set([...blocked, ...await suspendedIn(ids)])];
    const statement = (key, ...values) => db.prepare(SQL[key]).bind(...values), rows = async (key, ...values) => (await statement(key, ...values).all()).results;
    async function people(ids) { if (!ids.length) return new Map(); return new Map((await client.query('SELECT * FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended=0', [ids])).rows.map(u => [u.id, u])); }
    async function context(id) {
        const c = await statement('conversation', id, user.id).first(); if (!c) fail(404, 'Không tìm thấy cuộc trò chuyện.');
        const members = await rows('members', id);
        if (c.kind === 'direct') {
            const memberIds = members.map(m => m.user_id);
            if (memberIds.some(uid => blockedSet.has(uid)) || (await suspendedIn(memberIds)).length) fail(404, 'Không tìm thấy cuộc trò chuyện.');
        }
        return { c, members };
    }
    async function summary(c, members, cachedUsers, excludedList) {
        const excluded = excludedList || await excludedFor(members.map(m => m.user_id));
        const users = cachedUsers || await people(members.map(m => m.user_id));
        const last = Object.hasOwn(c, 'last_json') ? (c.last_json ? JSON.parse(c.last_json) : null) : await statement('last', c.id, user.id, JSON.stringify(excluded)).first(), unread = Object.hasOwn(c, 'unread_count') ? { n: c.unread_count } : await statement('unread', c.id, user.id, user.id, JSON.stringify(excluded), user.id).first();
        const common = { conversationId: c.id, pinned: !!c.pinned, muted: !!c.muted, unread: Math.max(c.unread ? 1 : 0, Number(unread.n)), last: last ? { body: last.recalled_at ? 'Tin nhắn đã được thu hồi' : last.body.slice(0, 120), created: last.created_at, mine: last.sender_id === user.id, name: users.get(last.sender_id)?.name || '' } : null };
        if (c.kind === 'direct') { const peer = members.find(m => m.user_id !== user.id); const row = peer && users.get(peer.user_id); if (!row || excluded.includes(row.id)) return null; return { ...profile(row), ...common }; }
        return { id: c.id, name: c.name, owner: c.created_by, created: c.created_at, avatar: null, avatarPreset: 'violet', ...common, members: members.filter(m => users.has(m.user_id) && !excluded.includes(m.user_id)).map(m => ({ ...profile(users.get(m.user_id)), groupRole: m.role })) };
    }
    async function body(maxChars = 8192) { const raw = await request.text(); if (raw.length > maxChars) fail(413, maxChars > 8192 ? 'Tệp đính kèm tối đa 15 MB.' : 'Dữ liệu quá lớn.'); let b; try { b = JSON.parse(raw); } catch { fail(400, 'JSON không hợp lệ.'); } if (!b || typeof b !== 'object' || Array.isArray(b)) fail(400, 'JSON không hợp lệ.'); return b; }
    try {
        if (request.method === 'GET' && ['/api/conversations', '/api/groups'].includes(path)) {
            let contexts = await rows('summaries', user.id, JSON.stringify(blocked), user.id, user.id, JSON.stringify(blocked), user.id, user.id, path === '/api/groups' ? 'group' : 'direct');
            for (const c of contexts) c.members = JSON.parse(c.members_json || '[]');
            const memberIds = [...new Set(contexts.flatMap(c => { const ids = c.members.map(m => m.user_id); if (c.last_json) { try { const l = JSON.parse(c.last_json); if (l?.sender_id) ids.push(l.sender_id); } catch { } } return ids; }))];
            const banned = await suspendedIn(memberIds);
            const excluded = [...new Set([...blocked, ...banned])];
            if (banned.length) {
                contexts = await rows('summaries', user.id, JSON.stringify(excluded), user.id, user.id, JSON.stringify(excluded), user.id, user.id, path === '/api/groups' ? 'group' : 'direct');
                for (const c of contexts) c.members = JSON.parse(c.members_json || '[]');
            }
            const users = await people(memberIds);
            const result = []; for (const c of contexts) { const value = await summary(c, c.members, users, excluded); if (value) result.push(value); }
            result.sort((a, b) => (b.last?.created || b.created || 0) - (a.last?.created || a.created || 0)); return json(path === '/api/groups' ? { groups: result } : { users: result });
        }
        if (path === '/api/groups' && request.method === 'POST') {
            const b = await body(), name = typeof b.name === 'string' ? b.name.trim().slice(0, 80) : ''; if (!Array.isArray(b.members)) fail(400, 'Danh sách thành viên không hợp lệ.'); const ids = [...new Set(b.members)].filter(x => x !== user.id);
            if (!name || !ids.length || ids.length > 49 || ids.some(x => typeof x !== 'string' || blockedSet.has(x))) fail(400, 'Tên hoặc thành viên nhóm không hợp lệ.');
            if ((await people(ids)).size !== ids.length) fail(400, 'Không tìm thấy thành viên.'); if ((await statement('totalGroups', user.id).first()).n >= 100) fail(400, 'Bạn đã tham gia tối đa 100 nhóm.');
            const id = randomUUID(), now = Date.now(); await db.batch([statement('createGroup', id, name, user.id, now), statement('addMembers', id, now, JSON.stringify([user.id, ...ids].map(uid => ({ id: uid, role: uid === user.id ? 'owner' : 'member' }))))]);
            const ctx2 = await context(id); const members = ctx2.members.map(m => m.user_id); await Promise.all([invalidateUsers(env, members), notifyCallHub(env, members, ['conversations-changed', 'notifications-changed'])]); return json({ group: await summary(ctx2.c, ctx2.members) }, 201);
        }
        if (prefRoute) {
            const [, kind, targetId] = prefRoute;
            let targetConvId = targetId;
            if (kind === 'direct') {
                if (targetId === user.id || blockedSet.has(targetId)) fail(404, 'Không tìm thấy cuộc trò chuyện.');
                const person = (await people([targetId])).get(targetId);
                if (!person) fail(404, 'Không tìm thấy cuộc trò chuyện.');
                targetConvId = pairId(user.id, targetId);
            }
            await context(targetConvId);
            const existingPref = (await statement('getPreference', targetConvId, user.id).first()) || { hidden: 0, muted: 0, pinned: 0, unread: 0 };
            let next = { hidden: existingPref.hidden ? 1 : 0, muted: existingPref.muted ? 1 : 0, pinned: existingPref.pinned ? 1 : 0, unread: existingPref.unread ? 1 : 0 };
            if (request.method === 'POST') {
                const b = await body();
                if (!['muted', 'pinned', 'hidden', 'unread'].some(k => typeof b[k] === 'boolean')) fail(400, 'Cài đặt không hợp lệ.');
                if (typeof b.muted === 'boolean') next.muted = b.muted ? 1 : 0;
                if (typeof b.pinned === 'boolean') next.pinned = b.pinned ? 1 : 0;
                if (typeof b.hidden === 'boolean') next.hidden = b.hidden ? 1 : 0;
                if (typeof b.unread === 'boolean') next.unread = b.unread ? 1 : 0;
                await statement('savePreference', targetConvId, user.id, next.hidden, next.muted, next.pinned, next.unread).run();
            } else if (request.method !== 'GET') { fail(405, 'Phương thức không hỗ trợ.'); }
            return json({ muted: !!next.muted, pinned: !!next.pinned, hidden: !!next.hidden, unread: !!next.unread });
        }
        if (msgAction) {
            const [, kind, msgId, action] = msgAction;
            const target = await statement('messageById', msgId).first();
            if (!target || target.conversation_kind !== kind) fail(404, 'Không tìm thấy tin nhắn.');
            const ctxMsg = await context(target.conversation_id);
            const memberIds = ctxMsg.members.map(m => m.user_id);
            if (action === 'pin' && ['POST', 'DELETE'].includes(request.method)) {
                if (target.recalled_at) fail(404, 'Tin nhắn không khả dụng.');
                if (request.method === 'POST') await statement('insertPin', msgId, user.id).run();
                else await statement('deletePin', msgId).run();
                await Promise.all([invalidateUsers(env, memberIds), notifyCallHub(env, memberIds, ['conversations-changed'])]);
                return json({ ok: true });
            }
            if (action === 'reaction' && request.method === 'POST') {
                if (target.recalled_at) fail(404, 'Tin nhắn không khả dụng.');
                const b = await body();
                if (b.reaction === null) await statement('deleteReaction', msgId, user.id).run();
                else {
                    if (!['like', 'love', 'haha', 'wow', 'sad', 'angry'].includes(b.reaction)) fail(400, 'Biểu cảm không hợp lệ.');
                    await statement('upsertReaction', msgId, user.id, b.reaction).run();
                }
                await Promise.all([invalidateUsers(env, memberIds), notifyCallHub(env, memberIds, ['conversations-changed'])]);
                return json({ ok: true });
            }
            if (!action && request.method === 'DELETE') {
                await statement('hideMessage', msgId, user.id).run();
                return json({ ok: true });
            }
            if (action === 'recall' && request.method === 'POST') {
                if (target.sender_id !== user.id) fail(403, 'Chỉ thu hồi tin nhắn do bạn gửi.');
                await db.batch([
                    statement('recallMessage', Date.now(), msgId, user.id),
                    statement('deleteAttachmentRefs', msgId),
                    statement('deletePin', msgId)
                ]);
                await Promise.all([invalidateUsers(env, memberIds), notifyCallHub(env, memberIds, ['conversations-changed'])]);
                return json({ ok: true });
            }
            fail(405, 'Phương thức không hỗ trợ.');
        }
        let conversationId, peer;
        if (dm) {
            peer = dm[1]; if (peer === user.id || blockedSet.has(peer)) fail(404, 'Không tìm thấy người dùng.'); const person = (await people([peer])).get(peer); if (!person) fail(404, 'Không tìm thấy người dùng.'); conversationId = pairId(user.id, peer);
            const existing = await statement('byId', conversationId).first();
            if (request.method === 'POST') {
                const mode = person.profile.dm_mode || 'everyone'; if (mode === 'nobody') fail(403, 'Không thể gửi tin nhắn.'); if (mode === 'friends') { const p = [user.id, peer].sort(); if (!(await client.query("SELECT 1 FROM kinnect_core.friendships WHERE low_id=$1 AND high_id=$2 AND status='accepted'", p)).rows.length) fail(403, 'Chỉ bạn bè được nhắn tin.'); }
                if (!existing) await db.batch([statement('createDirect', conversationId, JSON.stringify([user.id, peer].sort()), user.id, Date.now()), ...[user.id, peer].map(uid => statement('addMember', conversationId, uid, 'member', 0))]);
            } else if (!existing && request.method === 'GET') return json({ messages: [] });
        } else if (group) {
            conversationId = group[1]; const subGroup = group[2] || ''; const ctx = await context(conversationId); if (ctx.c.kind !== 'group') fail(404, 'Không tìm thấy nhóm.');
            const myMember = ctx.members.find(m => m.user_id === user.id);
            const myRole = myMember?.role || 'member';
            const currentIds = ctx.members.map(m => m.user_id);
            if (!subGroup && request.method === 'GET') return json({ group: await summary(ctx.c, ctx.members) });
            if (!subGroup && request.method === 'PATCH') {
                const b = await body(), nextName = typeof b.name === 'string' ? b.name.trim().slice(0, 80) : '';
                if (!nextName) fail(400, 'Tên nhóm không hợp lệ.');
                await statement('renameGroup', nextName, conversationId).run();
                await Promise.all([invalidateUsers(env, currentIds), notifyCallHub(env, currentIds, ['conversations-changed'])]);
                const ctx2 = await context(conversationId);
                return json({ ok: true, group: await summary(ctx2.c, ctx2.members) });
            }
            if (subGroup === 'leave' && request.method === 'POST') {
                const now = Date.now();
                const remaining = ctx.members.filter(m => m.user_id !== user.id);
                const ops = [statement('leaveMember', now, conversationId, user.id)];
                if (myRole === 'owner' && remaining.length) {
                    const successor = remaining.find(m => m.role === 'deputy') || remaining[0];
                    ops.push(statement('setMemberRole', 'owner', conversationId, successor.user_id));
                }
                await db.batch(ops);
                await Promise.all([invalidateUsers(env, currentIds), notifyCallHub(env, currentIds, ['conversations-changed'])]);
                return json({ ok: true });
            }
            if (subGroup === 'members' && request.method === 'POST') {
                if (!['owner', 'deputy'].includes(myRole)) fail(403, 'Chỉ trưởng nhóm hoặc phó nhóm được thêm thành viên.');
                const b = await body();
                const rawList = Array.isArray(b.members) ? b.members : (typeof b.userId === 'string' ? [b.userId] : []);
                const reqIds = [...new Set(rawList.filter(x => typeof x === 'string').map(x => x.trim()).filter(x => x && x !== user.id && !currentIds.includes(x)))].slice(0, 50);
                if (!reqIds.length) fail(400, 'Chọn thành viên hợp lệ để thêm.');
                const validMap = await people(reqIds);
                const addIds = reqIds.filter(id => validMap.has(id) && !blockedSet.has(id));
                if (!addIds.length) fail(400, 'Không thể thêm thành viên đã chọn.');
                if (currentIds.length + addIds.length > 100) fail(400, 'Nhóm tối đa 100 thành viên.');
                const now = Date.now();
                await db.batch(addIds.map(id => statement('rejoinMember', conversationId, id, 'member', now)));
                const notifyIds = [...new Set([...currentIds, ...addIds])];
                await Promise.all([invalidateUsers(env, notifyIds), notifyCallHub(env, notifyIds, ['conversations-changed'])]);
                const ctx2 = await context(conversationId);
                return json({ ok: true, group: await summary(ctx2.c, ctx2.members) });
            }
            if (subGroup === 'members' && request.method === 'DELETE') {
                const b = await body();
                const targetId = typeof b.userId === 'string' ? b.userId.trim() : '';
                const target = ctx.members.find(m => m.user_id === targetId);
                if (!target || targetId === user.id) fail(400, 'Thành viên không hợp lệ.');
                if (target.role === 'owner') fail(403, 'Không thể xóa trưởng nhóm.');
                if (myRole !== 'owner' && !(myRole === 'deputy' && target.role === 'member')) fail(403, 'Không có quyền xóa thành viên này.');
                await statement('leaveMember', Date.now(), conversationId, targetId).run();
                await Promise.all([invalidateUsers(env, currentIds), notifyCallHub(env, currentIds, ['conversations-changed'])]);
                const ctx2 = await context(conversationId);
                return json({ ok: true, group: await summary(ctx2.c, ctx2.members) });
            }
            if (subGroup === 'roles' && request.method === 'PATCH') {
                if (myRole !== 'owner') fail(403, 'Chỉ trưởng nhóm mới đổi được vai trò.');
                const b = await body();
                const targetId = typeof b.userId === 'string' ? b.userId.trim() : '';
                const nextRole = typeof b.role === 'string' ? b.role.trim() : '';
                if (!['member', 'deputy', 'owner'].includes(nextRole)) fail(400, 'Vai trò không hợp lệ.');
                const target = ctx.members.find(m => m.user_id === targetId);
                if (!target || targetId === user.id) fail(404, 'Không tìm thấy thành viên.');
                const ops = nextRole === 'owner'
                    ? [statement('setMemberRole', 'owner', conversationId, targetId), statement('setMemberRole', 'member', conversationId, user.id)]
                    : [statement('setMemberRole', nextRole, conversationId, targetId)];
                await db.batch(ops);
                await Promise.all([invalidateUsers(env, currentIds), notifyCallHub(env, currentIds, ['conversations-changed'])]);
                const ctx2 = await context(conversationId);
                return json({ ok: true, group: await summary(ctx2.c, ctx2.members) });
            }
            if (subGroup !== 'messages') fail(405, 'Phương thức không hỗ trợ.');
        }
        if (!conversationId) fail(405, 'Phương thức không hỗ trợ.');
        const repository = createCloudChatRepository({ db, authorize: async (_, id) => { await context(id); return true; } }), ctx = await context(conversationId);
        if (request.method === 'GET') {
            const reqLimit = Math.min(100, Math.max(1, Number(urlObj.searchParams.get('limit') || 50) || 50));
            const rawBefore = (urlObj.searchParams.get('before') || '').trim();
            let beforeCursor = null;
            if (rawBefore) {
                const colonIdx = rawBefore.indexOf(':');
                if (colonIdx > 0) {
                    const ts = Number(rawBefore.slice(0, colonIdx)), cid = rawBefore.slice(colonIdx + 1).trim();
                    if (Number.isSafeInteger(ts) && ts > 0 && cid) beforeCursor = { created: ts, id: cid };
                } else {
                    const ts = Number(rawBefore);
                    if (Number.isSafeInteger(ts) && ts > 0) beforeCursor = { created: ts, id: '~' };
                }
            }
            const fetchLimit = reqLimit < 100 ? reqLimit + 1 : 100;
            const fetched = await repository.list({ actor: user.id, conversationId, before: beforeCursor, limit: fetchLimit });
            const hasMore = reqLimit < 100 ? fetched.length > reqLimit : fetched.length === 100;
            const rawList = fetched.slice(0, reqLimit);
            const rawIds = JSON.stringify(rawList.map(m => m.id));
            const reactions = rawList.length ? await rows('reactions', rawIds) : [];
            const excluded = await excludedFor([...ctx.members.map(m => m.user_id), ...rawList.map(m => m.sender_id), ...reactions.map(r => r.user_id)]);
            const list = rawList.filter(m => !excluded.includes(m.sender_id));
            const replyIds = [...new Set(list.map(m => m.reply_to).filter(Boolean))];
            const replyRows = replyIds.length ? await rows('replyTargets', conversationId, JSON.stringify(replyIds)) : [];
            const replyById = new Map(replyRows.map(r => [r.id, r]));
            const messageIds = JSON.stringify(list.map(m => m.id)), at = Date.now(); const acknowledged = list.length ? await statement('markRead', user.id, at, at, conversationId, user.id, user.id, messageIds).run() : { meta: { changes: 0 } };
            if (acknowledged.meta?.changes) await invalidateUsers(env, ctx.members.filter(m => m.user_id !== user.id).map(m => m.user_id));
            const receipts = list.length ? await rows('receipts', messageIds) : [], pins = list.length ? await rows('pins', messageIds) : [], files = list.length ? await rows('files', messageIds) : [], users = await people([...new Set([...ctx.members.map(m => m.user_id), ...replyRows.map(r => r.sender_id)])]);
            await statement('reveal', conversationId, user.id).run();
            await client.query(dm ? "UPDATE kinnect_core.notifications SET seen=1 WHERE user_id=$1 AND actor=$2 AND kind IN ('message','missed_call')" : "UPDATE kinnect_core.notifications SET seen=1 WHERE user_id=$1 AND ref=$2 AND kind='group_message'", [user.id, dm ? peer : conversationId]);
            const nextCursor = hasMore && rawList.length ? `${rawList[rawList.length - 1].created_at}:${rawList[rawList.length - 1].id}` : null;
            return json({
                messages: list.reverse().map(m => {
                    const seen = receipts.filter(r => r.message_id === m.id), react = reactions.filter(r => r.message_id === m.id && !excluded.includes(r.user_id)), f = files.find(f => f.message_id === m.id), r = seen.find(r => r.user_id === peer) || {};
                    const counts = {}; for (const item of react) counts[item.reaction] = (counts[item.reaction] || 0) + 1;
                    let replyTo = null;
                    if (!m.recalled_at && m.reply_to) {
                        const rt = replyById.get(m.reply_to);
                        if (!rt || excluded.includes(rt.sender_id)) {
                            replyTo = { id: m.reply_to, sender: null, senderName: '', body: 'Tin nhắn không còn khả dụng', recalled: false, unavailable: true, attachmentKind: null };
                        } else if (rt.recalled_at) {
                            replyTo = { id: rt.id, sender: rt.sender_id, senderName: users.get(rt.sender_id)?.name || '', body: 'Tin nhắn đã được thu hồi', recalled: true, unavailable: false, attachmentKind: null };
                        } else {
                            replyTo = { id: rt.id, sender: rt.sender_id, senderName: users.get(rt.sender_id)?.name || '', body: (rt.body || '').slice(0, 120), recalled: false, unavailable: false, attachmentKind: rt.kind === 'attachment' ? 'file' : null };
                        }
                    }
                    return { id: m.id, sender: m.sender_id, ...(dm ? { recipient: peer === m.sender_id ? user.id : peer } : { group_id: conversationId, author: users.has(m.sender_id) ? { ...profile(users.get(m.sender_id)), groupRole: ctx.members.find(x => x.user_id === m.sender_id)?.role || 'member' } : null }), body: m.body, created: m.created_at, editedAt: m.edited_at || null, recalled: !!m.recalled_at, replyTo, pinned: !m.recalled_at && pins.some(p => p.message_id === m.id), reactions: m.recalled_at ? {} : counts, myReaction: m.recalled_at ? null : react.find(r => r.user_id === user.id)?.reaction || null, mentions: [], privateAlbum: null, receipt: dm ? { deliveredAt: r.delivered_at || null, seenAt: r.seen_at || null } : { deliveredCount: seen.filter(x => x.delivered_at !== null).length, seenCount: seen.filter(x => x.seen_at !== null).length }, attachment: f && !m.recalled_at ? { id: f.id, name: f.name, type: f.mime_type, size: f.byte_size, url: '/api/chat-attachments/' + f.id, kind: attachmentKind(f.mime_type) } : null };
                }), hasMore, nextCursor
            });
        }
        if (request.method === 'POST') {
            if (gardenInvite && group) {
                const excluded = new Set(await excludedFor(ctx.members.map(member => member.user_id)));
                if (!ctx.members.some(member => member.user_id !== user.id && !excluded.has(member.user_id))) {
                    return json({ code: 'GARDEN_INVITE_NO_RECIPIENTS', error: 'Không có thành viên có thể nhận lời mời.' }, 403);
                }
            }
            const b = await body(MAX_ATTACHMENT_JSON_CHARS);
            const bodyText = typeof b.body === 'string' ? b.body.trim().slice(0, 2000) : '';
            let file = null;
            if (b.attachment) {
                if (!env.MEDIA_BUCKET) fail(503, 'Kho lưu trữ tệp (R2) chưa được cấu hình.');
                file = decodeChatAttachment(b.attachment);
            }
            if (!bodyText && !file) fail(400, 'Nhập nội dung hoặc chọn tệp.');
            const replyTo = typeof b.replyToId === 'string' && b.replyToId.trim() ? b.replyToId.trim() : (typeof b.replyTo === 'string' && b.replyTo.trim() ? b.replyTo.trim() : null);
            const nonce = normalizeNonce(b.requestId ?? b.nonce);
            if (file) {
                await env.MEDIA_BUCKET.put(file.r2Key, file.bytes, { httpMetadata: { contentType: file.type }, customMetadata: { name: file.name, conversationId, senderId: user.id } });
            }
            let message;
            try {
                message = await repository.send({ actor: user.id, conversationId, nonce, body: bodyText, replyTo, kind: file ? 'attachment' : 'text', attachmentKey: file ? file.storageKey : null });
                if (file) {
                    await statement('saveAttachment', file.id, message.id, file.name, file.type, file.size, file.sha256, file.storageKey).run();
                }
            } catch (err) {
                if (file) await env.MEDIA_BUCKET.delete(file.r2Key).catch(() => { });
                throw err;
            }
            const savedAttachment = file ? (formatAttachment(await statement('attachmentByMessage', message.id).first()) || { id: file.id, name: file.name, type: file.type, size: file.size, url: '/api/chat-attachments/' + file.id, kind: attachmentKind(file.type) }) : null;
            await client.query(`INSERT INTO kinnect_core.notifications(id,user_id,actor,kind,ref,seen,created)
    SELECT 'chat_'||md5($1||':'||u.id),u.id,$2,$3,$4,0,$5 FROM kinnect_core.users u
    WHERE u.id=ANY($6::text[]) AND u.id<>$2 AND u.suspended=0 AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=u.id AND b.target=$2) OR (b.actor=$2 AND b.target=u.id)) ON CONFLICT(id) DO NOTHING`, [message.id, user.id, dm ? 'message' : 'group_message', dm ? message.id : conversationId, message.created_at, ctx.members.map(m => m.user_id)]);
            const memberIds = ctx.members.map(m => m.user_id);
            await statement('revealAll', conversationId, conversationId).run();
            await Promise.all([invalidateUsers(env, memberIds), notifyCallHub(env, memberIds, ['conversations-changed', 'notifications-changed'])]);
            const pushWork = sendFcmChatMessage({
                env,
                client,
                db,
                sender: user,
                recipientIds: memberIds,
                conversationId,
                messageId: message.id,
                kind: dm ? 'message' : 'group_message',
                bodyText: bodyText,
                attachmentName: savedAttachment?.name || '',
                created: message.created_at
            });
            if (typeof runBackground === 'function') await runBackground(pushWork);
            else await pushWork.catch(() => { });
            return json({ message: { id: message.id, sender: message.sender_id, ...(dm ? { recipient: peer } : { group_id: conversationId }), body: message.body, created: message.created_at, ...(message.reply_to ? { replyToId: message.reply_to } : {}), ...(savedAttachment ? { attachment: savedAttachment } : {}) } }, 201);
        }
        if (request.method === 'DELETE') {
            await db.prepare('INSERT INTO chat_hidden_messages(user_id,message_id) SELECT ?,id FROM chat_messages WHERE conversation_id=? ON CONFLICT DO NOTHING').bind(user.id, conversationId).run();
            await invalidateUsers(env, [user.id]);
            return json({ ok: true });
        }
        fail(405, 'Phương thức không hỗ trợ.');
    } catch (error) { if (error.status) return json({ error: error.message }, error.status); if (error.message?.startsWith('Invalid')) return json({ error: 'Tin nhắn không hợp lệ.' }, 400); throw error; }
}
