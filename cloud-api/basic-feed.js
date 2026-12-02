import { randomUUID } from 'node:crypto';
import { profile } from './profile.js';
import { notifyCallHub } from './call-hub.js';
import { sendFcmSocialNotification } from './firebase-push.js';
const ALLOWED_COMMENT_REACTIONS = new Set(['like', 'love', 'haha', 'wow', 'sad', 'angry']);
async function emitSocialNotice({ env, client, runBackground, recipientId, actor, kind, ref, notifId }) {
    if (!recipientId || !actor?.id || recipientId === actor.id) return;
    const now = Date.now(), id = notifId || `${kind}_${randomUUID().replace(/-/g, '').slice(0, 20)}`;
    try {
        const ins = await client.query(`INSERT INTO kinnect_core.notifications(id,user_id,actor,kind,ref,seen,created)
   SELECT $1,$2,$3,$4,$5,0,$6 FROM kinnect_core.users u
   WHERE u.id=$2 AND u.suspended=0 AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=$2 AND b.target=$3) OR (b.actor=$3 AND b.target=$2))
   ON CONFLICT(id) DO NOTHING RETURNING id`, [id, recipientId, actor.id, kind, ref || '', now]);
        if (!ins.rows?.length) return;
    } catch { return; }
    const pushWork = Promise.allSettled([
        sendFcmSocialNotification({ env, client, userId: recipientId, actor, kind, ref: ref || '', notificationId: id, created: now }),
        notifyCallHub(env, [recipientId], ['notifications-changed'])
    ]);
    if (typeof runBackground === 'function') await runBackground(pushWork);
    else await pushWork.catch(() => { });
}
function decorateFeedRow(r, userId, bookmarkSet) {
    const p = r.data || {}, reactions = {};
    for (const l of p.reactions || []) reactions[l.reaction] = (reactions[l.reaction] || 0) + 1;
    const mine = (p.reactions || []).find(l => l.user_id === userId)?.reaction || null;
    const { reactions: ignored, media_type, comments: cList, ...data } = p;
    return { ...data, author: profile({ id: r.author_id, username: r.username, name: r.name, role: r.role, suspended: r.suspended, created: r.user_created, profile: r.profile }, r.author_id === userId), created: Number(r.created), likes: (p.reactions || []).length, liked: !!mine, myReaction: mine, reactions, bookmarked: bookmarkSet ? bookmarkSet.has(r.id) : false, comments: Array.isArray(cList) ? cList.length : (data.comments || 0), media: media_type ? { kind: media_type.startsWith('video/') ? 'video' : 'image', url: '/api/posts/' + r.id + '/media' } : null };
}
function applyCommentReaction(comments, commentId, userId, reaction) {
    let found = null;
    const next = comments.map(c => {
        if (!c || c.id !== commentId) return c;
        const byUser = { ...(c.reactionsByUser || {}) };
        if (reaction === null || reaction === undefined) delete byUser[userId];
        else byUser[userId] = reaction;
        const counts = {};
        for (const r of Object.values(byUser)) if (typeof r === 'string' && r) counts[r] = (counts[r] || 0) + 1;
        found = { ...c, reactionsByUser: byUser, reactions: counts, myReaction: byUser[userId] || null };
        return found;
    });
    return { found, next };
}
export async function basicFeed({ request, env, client, user, json, runBackground }) {
    const url = new URL(request.url);
    if (url.pathname === '/api/bookmarks' && request.method === 'GET') {
        const urow = (await client.query('SELECT profile FROM kinnect_core.users WHERE id=$1', [user.id])).rows[0];
        const ids = Array.isArray(urow?.profile?.bookmarks) ? urow.profile.bookmarks.filter(x => typeof x === 'string' && x) : [];
        if (!ids.length) return json({ posts: [], shorts: [] });
        const rows = (await client.query(`SELECT s.*,u.profile,u.username,u.name,u.role,u.suspended,u.created user_created FROM kinnect_core.feed_snapshot s JOIN kinnect_core.users u ON u.id=s.author_id
  WHERE s.id=ANY($2::text[]) AND s.hidden=0 AND u.suspended=0 AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=$1 AND b.target=u.id) OR (b.target=$1 AND b.actor=u.id))
  AND (s.visibility='public' OR s.author_id=$1 OR EXISTS(SELECT 1 FROM kinnect_core.follows f WHERE f.actor=$1 AND f.target=u.id))`, [user.id, ids])).rows;
        const byId = new Map(rows.map(r => [r.id, r]));
        const bookmarkSet = new Set(ids);
        const posts = ids.map(id => byId.get(id)).filter(Boolean).map(r => decorateFeedRow(r, user.id, bookmarkSet));
        return json({ posts, shorts: [] });
    }
    const postCommentReact = url.pathname.match(/^\/api\/posts\/([A-Za-z0-9_-]+)\/comments\/([A-Za-z0-9_-]+)\/reaction$/);
    if (postCommentReact && request.method === 'POST') {
        let b = {}; try { b = JSON.parse((await request.text()) || '{}'); } catch { return json({ error: 'Invalid JSON' }, 400); }
        if (b.reaction !== null && !ALLOWED_COMMENT_REACTIONS.has(b.reaction)) return json({ error: 'Biểu cảm không hợp lệ.' }, 400);
        const row = (await client.query('SELECT * FROM kinnect_core.feed_snapshot WHERE id=$1 AND hidden=0', [postCommentReact[1]])).rows[0];
        if (!row) return json({ error: 'Không tìm thấy bài viết.' }, 404);
        const existing = Array.isArray(row.data?.comments) ? row.data.comments : [];
        const { found, next } = applyCommentReaction(existing, postCommentReact[2], user.id, b.reaction);
        if (!found) return json({ error: 'Không tìm thấy bình luận.' }, 404);
        await client.query('UPDATE kinnect_core.feed_snapshot SET data=$2::jsonb WHERE id=$1', [postCommentReact[1], JSON.stringify({ ...(row.data || {}), comments: next })]);
        return json({ ok: true, comment: found });
    }
    const postIdMatch = url.pathname.match(/^\/api\/posts\/([A-Za-z0-9_-]+)(?:\/(like|reactions|comments|bookmark|share))?$/);
    if (postIdMatch) {
        const postId = postIdMatch[1], sub = postIdMatch[2] || '';
        if (!sub && request.method === 'DELETE') {
            const row = (await client.query('SELECT id,author_id FROM kinnect_core.feed_snapshot WHERE id=$1 AND hidden=0', [postId])).rows[0];
            if (!row) return json({ error: 'Không tìm thấy bài viết.' }, 404);
            if (row.author_id !== user.id && user.role !== 'admin') return json({ error: 'Không có quyền xóa bài viết này.' }, 403);
            await client.query('UPDATE kinnect_core.feed_snapshot SET hidden=1 WHERE id=$1', [postId]);
            try { if (env?.MEDIA_BUCKET) await env.MEDIA_BUCKET.delete('posts/' + postId); } catch { }
            return json({ ok: true });
        }
        if (!sub && request.method === 'PATCH') {
            let b = {}; try { b = JSON.parse((await request.text()) || '{}'); } catch { return json({ error: 'Invalid JSON' }, 400); }
            const row = (await client.query('SELECT * FROM kinnect_core.feed_snapshot WHERE id=$1 AND hidden=0', [postId])).rows[0];
            if (!row) return json({ error: 'Không tìm thấy bài viết.' }, 404);
            if (row.author_id !== user.id && user.role !== 'admin') return json({ error: 'Không có quyền sửa bài viết này.' }, 403);
            const nextBody = typeof b.body === 'string' ? b.body.trim().slice(0, 5000) : row.body;
            const nextVis = ['public', 'followers'].includes(b.visibility) ? b.visibility : row.visibility;
            const nextData = { ...(row.data || {}), body: nextBody, visibility: nextVis };
            await client.query('UPDATE kinnect_core.feed_snapshot SET body=$2,visibility=$3,data=$4::jsonb WHERE id=$1', [postId, nextBody, nextVis, JSON.stringify(nextData)]);
            return json({ ok: true });
        }
        if (sub === 'like' && (request.method === 'POST' || request.method === 'DELETE')) {
            let b = {}; try { b = JSON.parse((await request.text()) || '{}'); } catch { }
            const row = (await client.query('SELECT * FROM kinnect_core.feed_snapshot WHERE id=$1 AND hidden=0', [postId])).rows[0];
            if (!row) return json({ error: 'Không tìm thấy bài viết.' }, 404);
            const list = Array.isArray(row.data?.reactions) ? row.data.reactions.filter(r => r && r.user_id !== user.id) : [];
            const reactionType = request.method === 'DELETE' ? null : (typeof b?.reaction === 'string' && b.reaction.trim() ? b.reaction.trim() : 'like');
            if (reactionType) list.push({ user_id: user.id, reaction: reactionType });
            const nextData = { ...(row.data || {}), reactions: list };
            await client.query('UPDATE kinnect_core.feed_snapshot SET data=$2::jsonb WHERE id=$1', [postId, JSON.stringify(nextData)]);
            if (reactionType) await emitSocialNotice({ env, client, runBackground, recipientId: row.author_id, actor: user, kind: 'like', ref: postId, notifId: `like_${postId}:${user.id}` });
            const counts = {}; for (const l of list) counts[l.reaction] = (counts[l.reaction] || 0) + 1;
            return json({ ok: true, likes: list.length, liked: !!reactionType, myReaction: reactionType, reactions: counts });
        }
        if (sub === 'reactions' && request.method === 'GET') {
            const row = (await client.query('SELECT data FROM kinnect_core.feed_snapshot WHERE id=$1 AND hidden=0', [postId])).rows[0];
            if (!row) return json({ users: [], reactions: {} });
            const list = Array.isArray(row.data?.reactions) ? row.data.reactions : [];
            const ids = [...new Set(list.map(r => r.user_id).filter(Boolean))];
            const usersRows = ids.length ? (await client.query('SELECT * FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended=0', [ids])).rows : [];
            const byId = new Map(usersRows.map(u => [u.id, profile(u, false)]));
            return json({ users: list.filter(r => byId.has(r.user_id)).map(r => ({ ...byId.get(r.user_id), reaction: r.reaction })) });
        }
        if (sub === 'comments') {
            const row = (await client.query('SELECT * FROM kinnect_core.feed_snapshot WHERE id=$1 AND hidden=0', [postId])).rows[0];
            if (!row) return json({ comments: [] });
            const existing = Array.isArray(row.data?.comments) ? row.data.comments : [];
            if (request.method === 'GET') {
                const ids = [...new Set(existing.map(c => c.user_id).filter(Boolean))];
                const usersRows = ids.length ? (await client.query('SELECT * FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended=0', [ids])).rows : [];
                const byId = new Map(usersRows.map(u => [u.id, profile(u, false)]));
                return json({ comments: existing.map(c => ({ ...c, author: byId.get(c.user_id) || null })) });
            }
            if (request.method === 'POST') {
                let b = {}; try { b = JSON.parse((await request.text()) || '{}'); } catch { return json({ error: 'Invalid JSON' }, 400); }
                const text = typeof b.body === 'string' ? b.body.trim().slice(0, 1000) : '';
                if (!text) return json({ error: 'Nhập nội dung bình luận.' }, 400);
                const comment = { id: randomUUID(), user_id: user.id, body: text, parentId: typeof b.parentId === 'string' && b.parentId ? b.parentId : null, created: Date.now(), reactions: {} };
                const nextComments = [...existing, comment];
                const nextData = { ...(row.data || {}), comments: nextComments };
                await client.query('UPDATE kinnect_core.feed_snapshot SET data=$2::jsonb WHERE id=$1', [postId, JSON.stringify(nextData)]);
                await emitSocialNotice({ env, client, runBackground, recipientId: row.author_id, actor: user, kind: 'comment', ref: postId });
                if (comment.parentId) {
                    const parent = existing.find(c => c && c.id === comment.parentId);
                    if (parent?.user_id && parent.user_id !== row.author_id) {
                        await emitSocialNotice({ env, client, runBackground, recipientId: parent.user_id, actor: user, kind: 'comment_reply', ref: postId });
                    }
                }
                return json({ ok: true, comment: { ...comment, author: profile(user, true) } }, 201);
            }
        }
        if (sub === 'bookmark' && (request.method === 'POST' || request.method === 'DELETE')) {
            const row = (await client.query('SELECT id,author_id,visibility FROM kinnect_core.feed_snapshot WHERE id=$1 AND hidden=0', [postId])).rows[0];
            if (!row) return json({ error: 'Không tìm thấy bài viết.' }, 404);
            const urow = (await client.query('SELECT profile FROM kinnect_core.users WHERE id=$1', [user.id])).rows[0];
            if (!urow) return json({ error: 'Không tìm thấy tài khoản.' }, 404);
            const prev = Array.isArray(urow.profile?.bookmarks) ? urow.profile.bookmarks.filter(x => typeof x === 'string' && x) : [];
            const nextList = request.method === 'POST' ? [postId, ...prev.filter(x => x !== postId)].slice(0, 200) : prev.filter(x => x !== postId);
            const nextProfile = { ...(urow.profile || {}), bookmarks: nextList };
            await client.query('UPDATE kinnect_core.users SET profile=$2::jsonb WHERE id=$1', [user.id, JSON.stringify(nextProfile)]);
            return json({ ok: true, bookmarked: request.method === 'POST' });
        }
        if (sub === 'share' && request.method === 'POST') {
            const orig = (await client.query(`SELECT s.*,u.profile,u.username,u.name,u.role,u.suspended,u.created user_created FROM kinnect_core.feed_snapshot s JOIN kinnect_core.users u ON u.id=s.author_id WHERE s.id=$1 AND s.hidden=0 AND u.suspended=0`, [postId])).rows[0];
            if (!orig) return json({ error: 'Không tìm thấy bài viết.' }, 404);
            if (orig.visibility !== 'public') return json({ error: 'Chỉ chia sẻ được bài viết công khai.' }, 403);
            let b = {}; try { b = JSON.parse((await request.text()) || '{}'); } catch { return json({ error: 'Invalid JSON' }, 400); }
            const bodyText = typeof b.body === 'string' ? b.body.trim().slice(0, 2000) : '';
            const vis = ['public', 'followers'].includes(b.visibility) ? b.visibility : 'public';
            const id = randomUUID(), now = Date.now();
            const sharedPost = decorateFeedRow(orig, user.id, null);
            const data = { id, user_id: user.id, body: bodyText, visibility: vis, created: now, reactions: [], comments: [], sharePostId: orig.id, sharedPost };
            await client.query('INSERT INTO kinnect_core.feed_snapshot(id,author_id,body,visibility,hidden,created,data) VALUES($1,$2,$3,$4,0,$5,$6::jsonb)', [id, user.id, bodyText, vis, now, JSON.stringify(data)]);
            await emitSocialNotice({ env, client, runBackground, recipientId: orig.author_id, actor: user, kind: 'share', ref: id });
            return json({ id, ok: true, post: { ...data, author: profile(user, true), likes: 0, liked: false, myReaction: null, reactions: {}, bookmarked: false, comments: 0, media: null } }, 201);
        }
    }
    if (url.pathname === '/api/posts' && request.method === 'POST') {
        const raw = await request.text(); if (raw.length > 20 * 1024 * 1024) return json({ error: 'Dữ liệu quá lớn.' }, 413);
        let b; try { b = JSON.parse(raw || '{}'); } catch { return json({ error: 'Invalid JSON' }, 400); }
        const bodyText = typeof b.body === 'string' ? b.body.trim().slice(0, 5000) : '';
        const vis = ['public', 'followers'].includes(b.visibility) ? b.visibility : 'public';
        const mediaInput = b.media && typeof b.media.data === 'string' ? b.media.data.trim() : '';
        if (!bodyText && !mediaInput) return json({ error: 'Nhập nội dung hoặc chọn ảnh/video.' }, 400);
        const id = randomUUID(), now = Date.now();
        let mediaType = null;
        if (mediaInput) {
            const m = mediaInput.match(/^data:((?:image|video)\/[a-z0-9.+-]+);base64,([A-Za-z0-9+/=]+)$/i);
            if (!m) return json({ error: 'Định dạng media không hợp lệ.' }, 400);
            if (!env?.MEDIA_BUCKET) return json({ error: 'Kho lưu trữ media chưa sẵn sàng.' }, 503);
            mediaType = m[1].toLowerCase();
            const bin = atob(m[2]); const bytes = new Uint8Array(bin.length);
            for (let i = 0; i < bin.length; i++)bytes[i] = bin.charCodeAt(i);
            await env.MEDIA_BUCKET.put('posts/' + id, bytes, { httpMetadata: { contentType: mediaType } });
        }
        const data = { id, user_id: user.id, body: bodyText, visibility: vis, created: now, reactions: [], comments: [], ...(mediaType ? { media_type: mediaType } : {}) };
        await client.query('INSERT INTO kinnect_core.feed_snapshot(id,author_id,body,visibility,hidden,created,data) VALUES($1,$2,$3,$4,0,$5,$6::jsonb)', [id, user.id, bodyText, vis, now, JSON.stringify(data)]);
        return json({ ok: true, post: { ...data, author: profile(user, true), likes: 0, liked: false, myReaction: null, reactions: {}, media: mediaType ? { kind: mediaType.startsWith('video/') ? 'video' : 'image', url: '/api/posts/' + id + '/media' } : null } }, 201);
    }
    if (url.pathname !== '/api/posts' || request.method !== 'GET') return null;
    const limit = Math.min(100, Math.max(1, Number(url.searchParams.get('limit') || 25)));
    const before = Number(url.searchParams.get('before') || 0) || null;
    const rows = (await client.query(`SELECT s.*,u.profile,u.username,u.name,u.role,u.suspended,u.created user_created FROM kinnect_core.feed_snapshot s JOIN kinnect_core.users u ON u.id=s.author_id
 WHERE s.hidden=0 AND u.suspended=0 AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=$1 AND b.target=u.id) OR (b.target=$1 AND b.actor=u.id))
 AND (s.visibility='public' OR s.author_id=$1 OR EXISTS(SELECT 1 FROM kinnect_core.follows f WHERE f.actor=$1 AND f.target=u.id))
 AND ($2::text IS NULL OR s.author_id=$2) AND ($3::text IS NULL OR s.id=$3) AND ($4::bigint IS NULL OR s.created<$4) ORDER BY s.created DESC LIMIT $5`, [user.id, url.searchParams.get('user'), url.searchParams.get('post'), before, limit + 1])).rows;
    const urow = (await client.query('SELECT profile FROM kinnect_core.users WHERE id=$1', [user.id])).rows[0];
    const bookmarkSet = new Set(Array.isArray(urow?.profile?.bookmarks) ? urow.profile.bookmarks : []);
    const hasMore = rows.length > limit;
    const pageRows = hasMore ? rows.slice(0, limit) : rows;
    const posts = pageRows.map(r => decorateFeedRow(r, user.id, bookmarkSet));
    const nextCursor = hasMore && pageRows.length ? Number(pageRows[pageRows.length - 1].created) : null;
    return json({ posts, hasMore, nextCursor });
}
export async function syncFeed(request, client, json) {
    if (request.method !== 'POST') return json({ error: 'Method not allowed' }, 405);
    const raw = await request.text(); if (raw.length > 1048576) return json({ error: 'Too large' }, 413);
    let payload, rows, videos = []; try { payload = JSON.parse(raw); rows = Array.isArray(payload) ? payload : payload.posts; videos = Array.isArray(payload) ? [] : payload.videos || []; } catch { return json({ error: 'Invalid JSON' }, 400); }
    const fullSync = !Array.isArray(payload) && payload?.fullSync === true;
    if (!Array.isArray(rows) || rows.length > 1000 || rows.some(p => typeof p.id !== 'string' || typeof p.user_id !== 'string' || typeof p.body !== 'string' || !Number.isSafeInteger(p.created) || !['public', 'followers'].includes(p.visibility))) return json({ error: 'Invalid snapshot' }, 400);
    if (!Array.isArray(videos) || videos.length > 1000 || videos.some(v => typeof v.id !== 'string' || typeof v.user_id !== 'string' || !Number.isSafeInteger(v.created))) return json({ error: 'Invalid video snapshot' }, 400);
    await client.query('BEGIN'); try {
        if (rows.length) {
            await client.query('INSERT INTO kinnect_core.feed_snapshot(id,author_id,body,visibility,hidden,created,data) SELECT * FROM UNNEST($1::text[],$2::text[],$3::text[],$4::text[],$5::integer[],$6::bigint[],$7::jsonb[]) ON CONFLICT(id) DO UPDATE SET body=excluded.body,visibility=excluded.visibility,hidden=excluded.hidden,data=excluded.data', [rows.map(p => p.id), rows.map(p => p.user_id), rows.map(p => p.body), rows.map(p => p.visibility), rows.map(p => p.hidden ? 1 : 0), rows.map(p => p.created), rows.map(p => JSON.stringify(p))]);
        }
        if (fullSync && rows.length) {
            await client.query("UPDATE kinnect_core.feed_snapshot SET hidden=1 WHERE NOT(id=ANY($1::text[])) AND NOT (data ? 'gardenMilestone')", [rows.map(p => p.id)]);
        }
        if (videos.length) {
            await client.query('INSERT INTO kinnect_core.video_snapshot(id,author_id,hidden,created,data) SELECT * FROM UNNEST($1::text[],$2::text[],$3::integer[],$4::bigint[],$5::jsonb[]) ON CONFLICT(id) DO UPDATE SET hidden=excluded.hidden,data=excluded.data', [videos.map(v => v.id), videos.map(v => v.user_id), videos.map(v => v.hidden ? 1 : 0), videos.map(v => v.created), videos.map(v => JSON.stringify(v))]);
        }
        if (fullSync && videos.length) {
            await client.query('UPDATE kinnect_core.video_snapshot SET hidden=1 WHERE NOT(id=ANY($1::text[]))', [videos.map(v => v.id)]);
        }
        await client.query('COMMIT');
    } catch (e) { await client.query('ROLLBACK'); throw e; }
    return json({ ok: true, count: rows.length });
}
export async function basicVideos({ request, env, client, user, json, runBackground }) {
    const url = new URL(request.url);
    const shortCommentReact = url.pathname.match(/^\/api\/shorts\/([A-Za-z0-9_-]+)\/comments\/([A-Za-z0-9_-]+)\/reaction$/);
    if (shortCommentReact && request.method === 'POST') {
        let b = {}; try { b = JSON.parse((await request.text()) || '{}'); } catch { return json({ error: 'Invalid JSON' }, 400); }
        if (b.reaction !== null && !ALLOWED_COMMENT_REACTIONS.has(b.reaction)) return json({ error: 'Biểu cảm không hợp lệ.' }, 400);
        const row = (await client.query('SELECT * FROM kinnect_core.video_snapshot WHERE id=$1 AND hidden=0', [shortCommentReact[1]])).rows[0];
        if (!row) return json({ error: 'Không tìm thấy video.' }, 404);
        const existing = Array.isArray(row.data?.comments) ? row.data.comments : [];
        const { found, next } = applyCommentReaction(existing, shortCommentReact[2], user.id, b.reaction);
        if (!found) return json({ error: 'Không tìm thấy bình luận.' }, 404);
        await client.query('UPDATE kinnect_core.video_snapshot SET data=$2::jsonb WHERE id=$1', [shortCommentReact[1], JSON.stringify({ ...(row.data || {}), comments: next })]);
        return json({ ok: true, comment: found });
    }
    const shortMatch = url.pathname.match(/^\/api\/shorts\/([A-Za-z0-9_-]+)(?:\/(like|comments))?$/);
    if (shortMatch) {
        const shortId = shortMatch[1], sub = shortMatch[2] || '';
        if (!sub && request.method === 'DELETE') {
            const row = (await client.query('SELECT id,author_id FROM kinnect_core.video_snapshot WHERE id=$1 AND hidden=0', [shortId])).rows[0];
            if (!row) return json({ error: 'Không tìm thấy video.' }, 404);
            if (row.author_id !== user.id && user.role !== 'admin') return json({ error: 'Không có quyền xóa video này.' }, 403);
            await client.query('UPDATE kinnect_core.video_snapshot SET hidden=1 WHERE id=$1', [shortId]);
            try { if (env?.MEDIA_BUCKET) await env.MEDIA_BUCKET.delete('shorts/' + shortId); } catch { }
            return json({ ok: true });
        }
        if (sub === 'like' && (request.method === 'POST' || request.method === 'DELETE')) {
            const row = (await client.query('SELECT * FROM kinnect_core.video_snapshot WHERE id=$1 AND hidden=0', [shortId])).rows[0];
            if (!row) return json({ error: 'Không tìm thấy video.' }, 404);
            const list = Array.isArray(row.data?.likesBy) ? row.data.likesBy.filter(id => id !== user.id) : [];
            if (request.method === 'POST') list.push(user.id);
            const nextData = { ...(row.data || {}), likesBy: list };
            await client.query('UPDATE kinnect_core.video_snapshot SET data=$2::jsonb WHERE id=$1', [shortId, JSON.stringify(nextData)]);
            if (request.method === 'POST') await emitSocialNotice({ env, client, runBackground, recipientId: row.author_id, actor: user, kind: 'short_like', ref: shortId, notifId: `slike_${shortId}:${user.id}` });
            return json({ ok: true, likes: list.length, liked: request.method === 'POST' });
        }
        if (sub === 'comments') {
            const row = (await client.query('SELECT * FROM kinnect_core.video_snapshot WHERE id=$1 AND hidden=0', [shortId])).rows[0];
            if (!row) return json({ comments: [] });
            const existing = Array.isArray(row.data?.comments) ? row.data.comments : [];
            if (request.method === 'GET') {
                const ids = [...new Set(existing.map(c => c.user_id).filter(Boolean))];
                const usersRows = ids.length ? (await client.query('SELECT * FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended=0', [ids])).rows : [];
                const byId = new Map(usersRows.map(u => [u.id, profile(u, false)]));
                return json({ comments: existing.map(c => ({ ...c, author: byId.get(c.user_id) || null })) });
            }
            if (request.method === 'POST') {
                let b = {}; try { b = JSON.parse((await request.text()) || '{}'); } catch { return json({ error: 'Invalid JSON' }, 400); }
                const text = typeof b.body === 'string' ? b.body.trim().slice(0, 1000) : '';
                if (!text) return json({ error: 'Nhập nội dung bình luận.' }, 400);
                const comment = { id: randomUUID(), user_id: user.id, body: text, parentId: typeof b.parentId === 'string' && b.parentId ? b.parentId : null, created: Date.now(), reactions: {} };
                const nextData = { ...(row.data || {}), comments: [...existing, comment] };
                await client.query('UPDATE kinnect_core.video_snapshot SET data=$2::jsonb WHERE id=$1', [shortId, JSON.stringify(nextData)]);
                await emitSocialNotice({ env, client, runBackground, recipientId: row.author_id, actor: user, kind: 'short_comment', ref: shortId });
                if (comment.parentId) {
                    const parent = existing.find(c => c && c.id === comment.parentId);
                    if (parent?.user_id && parent.user_id !== row.author_id) {
                        await emitSocialNotice({ env, client, runBackground, recipientId: parent.user_id, actor: user, kind: 'comment_reply', ref: shortId });
                    }
                }
                return json({ ok: true, comment: { ...comment, author: profile(user, true) } }, 201);
            }
        }
    }
    if (url.pathname === '/api/shorts' && request.method === 'POST') {
        const raw = await request.text(); if (raw.length > 26 * 1024 * 1024) return json({ error: 'Video quá lớn.' }, 413);
        let b; try { b = JSON.parse(raw || '{}'); } catch { return json({ error: 'Invalid JSON' }, 400); }
        const caption = typeof b.caption === 'string' ? b.caption.trim().slice(0, 500) : (typeof b.body === 'string' ? b.body.trim().slice(0, 500) : '');
        const videoInput = typeof b.video === 'string' ? b.video.trim() : (typeof b.video?.data === 'string' ? b.video.data.trim() : (typeof b.media?.data === 'string' ? b.media.data.trim() : ''));
        const m = videoInput.match(/^data:(video\/[a-z0-9.+-]+);base64,([A-Za-z0-9+/=]+)$/i);
        if (!m) return json({ error: 'Chọn video hợp lệ.' }, 400);
        if (!env?.MEDIA_BUCKET) return json({ error: 'Kho lưu trữ media chưa sẵn sàng.' }, 503);
        const mediaType = m[1].toLowerCase();
        const bin = atob(m[2]); const bytes = new Uint8Array(bin.length);
        for (let i = 0; i < bin.length; i++)bytes[i] = bin.charCodeAt(i);
        if (!bytes.length || bytes.length > 20 * 1024 * 1024) return json({ error: 'Video vượt quá giới hạn dung lượng.' }, 413);
        const id = randomUUID(), now = Date.now();
        await env.MEDIA_BUCKET.put('shorts/' + id, bytes, { httpMetadata: { contentType: mediaType } });
        const data = { id, user_id: user.id, caption, body: caption, created: now, likesBy: [], comments: [], media_type: mediaType };
        await client.query('INSERT INTO kinnect_core.video_snapshot(id,author_id,hidden,created,data) VALUES($1,$2,0,$3,$4::jsonb)', [id, user.id, now, JSON.stringify(data)]);
        const { likesBy, ...pubData } = data;
        return json({ ok: true, id, short: { ...pubData, video: '/api/shorts/' + id + '/video', created: now, likes: 0, liked: false, author: profile(user, true) } }, 201);
    }
    if (url.pathname !== '/api/shorts' || request.method !== 'GET') return null;
    const limit = Math.min(100, Math.max(1, Number(url.searchParams.get('limit') || 25) || 25));
    const before = Number(url.searchParams.get('before') || 0) || null;
    const rows = (await client.query(`SELECT s.*,u.profile,u.username,u.name,u.role,u.suspended,u.created user_created FROM kinnect_core.video_snapshot s JOIN kinnect_core.users u ON u.id=s.author_id WHERE s.hidden=0 AND u.suspended=0 AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=$1 AND b.target=u.id) OR (b.target=$1 AND b.actor=u.id)) AND ($2::text IS NULL OR s.author_id=$2) AND ($3::boolean=false OR EXISTS(SELECT 1 FROM kinnect_core.follows f WHERE f.actor=$1 AND f.target=u.id)) AND ($4::text IS NULL OR s.id=$4) AND ($5::bigint IS NULL OR s.created<$5) ORDER BY s.created DESC LIMIT $6`, [user.id, url.searchParams.get('user'), url.searchParams.get('feed') === 'following', url.searchParams.get('video'), before, limit + 1])).rows;
    const hasMore = rows.length > limit;
    const pageRows = hasMore ? rows.slice(0, limit) : rows;
    const nextCursor = hasMore && pageRows.length ? Number(pageRows[pageRows.length - 1].created) : null;
    return json({ shorts: pageRows.map(r => { const { likesBy = [], ...data } = r.data; return { ...data, video: '/api/shorts/' + r.id + '/video', created: Number(r.created), likes: likesBy.length, liked: likesBy.includes(user.id), author: profile({ id: r.author_id, username: r.username, name: r.name, role: r.role, suspended: r.suspended, created: r.user_created, profile: r.profile }, r.author_id === user.id) }; }), hasMore, nextCursor });
}
