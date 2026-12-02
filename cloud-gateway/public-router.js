import { sharedApiPath } from '../lib/shared-api-paths.js';
const json = (value, status = 200) => Response.json(value, { status, headers: { 'Cache-Control': 'no-store' } });
const gardenAssets = new Set(['/v2-gardens.js', '/v2-gardens.css', '/v2-games.js']);
export const gardenAssetPath = path => gardenAssets.has(path) || /^\/gardens-assets\/[a-z][a-z0-9-]*\.svg$/.test(path);

async function gardenAsset(request, env, url) {
    if (!['GET', 'HEAD'].includes(request.method)) return json({ error: 'Method not allowed' }, 405);
    if (!env.LEGACY_ORIGIN || env.SERVERLESS_ONLY === 'true') return json({ error: 'Origin unavailable' }, 503);
    try {
        const target = new URL(url.pathname + url.search, env.LEGACY_ORIGIN);
        if (target.protocol !== 'https:' || target.username || target.password) throw Error('Invalid asset origin');
        const headers = new Headers();
        for (const key of ['Accept', 'If-None-Match', 'If-Modified-Since']) {
            const value = request.headers.get(key);
            if (value) headers.set(key, value);
        }
        const response = await fetch(new Request(target, { method: request.method, headers, redirect: 'manual', signal: AbortSignal.timeout(8000) }));
        if (response.status === 304 || response.status < 300 || response.status === 404) {
            const publicHeaders = new Headers(response.headers);
            publicHeaders.delete('Set-Cookie');
            return new Response(response.body, { status: response.status, headers: publicHeaders });
        }
    } catch {
        // The origin may be offline.
    }
    return json({ error: 'Origin unavailable' }, 503);
}

export async function publicRoute(request, env) {
    const url = new URL(request.url), path = url.pathname;
    if (gardenAssetPath(path)) return gardenAsset(request, env, url);
    if (!env.PREVIEW_KEY || !env.CLOUD_API) return json({ error: 'Dịch vụ đang kết nối lại.' }, 503);
    if (!['GET', 'HEAD', 'POST', 'PUT', 'PATCH', 'DELETE'].includes(request.method)) return json({ error: 'Phương thức không hỗ trợ.' }, 405);
    if (!['GET', 'HEAD'].includes(request.method)) {
        const origin = request.headers.get('Origin'); if (origin && origin !== url.origin) return json({ error: 'Origin rejected' }, 403);
    }
    const cloud = async (input) => {
        const target = new URL(input.url); target.hostname = 'kinnect-cloud-api.vuanh97nd.workers.dev';
        const headers = new Headers(input.headers); headers.delete('X-Kinnect-Original-Url'); headers.set('X-Kinnect-Preview', env.PREVIEW_KEY);
        headers.set('X-Kinnect-Client-IP', request.headers.get('CF-Connecting-IP') || 'unknown');
        if (headers.has('Origin')) headers.set('Origin', target.origin);
        const hasBody = !['GET', 'HEAD'].includes(input.method) && input.body != null;
        return env.CLOUD_API.fetch(new Request(target, { method: input.method, headers, ...(hasBody ? { body: input.body, duplex: 'half' } : {}), redirect: 'manual' }));
    };
    try {
        if (sharedApiPath(path, request.method)) {
            const response = await cloud(request); const headers = new Headers(response.headers); headers.set('X-Kinnect-Backend', 'cloud'); headers.set('Cache-Control', 'no-store');
            if (path === '/api/me' && response.ok) {
                const data = await response.json();
                const legacyOrigin = env.LEGACY_ORIGIN || 'https://app.kinnect.io.vn';
                if (legacyOrigin && legacyOrigin !== url.origin && env.SERVERLESS_ONLY !== 'true') {
                    try {
                        const pc = await fetch(new URL('/api/me?legacy=1', legacyOrigin), { headers: { Cookie: request.headers.get('Cookie') || '' }, redirect: 'manual', signal: AbortSignal.timeout(1800) });
                        if (pc.ok) { const extra = (await pc.json()).user; if (extra?.id === data.user.id) data.user = { ...data.user, ...extra, role: data.user.role, suspended: data.user.suspended, blockedUserIds: data.user.blockedUserIds, hasLocation: data.user.hasLocation, showDistance: data.user.showDistance, locationAt: data.user.locationAt ?? null }; }
                    } catch { }
                }
                return new Response(JSON.stringify(data), { status: 200, headers });
            }
            return new Response(response.body, { status: response.status, headers });
        }
        if (['GET', 'HEAD'].includes(request.method) && /^\/share\/(post|short|live)\/[A-Za-z0-9_-]{1,64}$/.test(path)) {
            const legacy = new URL(url.pathname + url.search, env.LEGACY_ORIGIN || 'https://app.kinnect.io.vn');
            if (legacy.origin !== url.origin && env.LEGACY_ORIGIN && env.SERVERLESS_ONLY !== 'true') {
                const headers = new Headers(request.headers);
                for (const key of ['Host', 'X-Kinnect-Preview', 'X-Kinnect-Original-Url', 'X-Kinnect-Client-IP', 'Cookie']) headers.delete(key);
                const res = await fetch(new Request(legacy, { method: request.method, headers, redirect: 'manual', signal: AbortSignal.timeout(8000) }));
                if (res.status < 500) return res;
            }
            return json({ error: 'Trang chia sẻ cần máy chủ chính.' }, 503);
        }
        // Authenticate on cloud before forwarding private media/social requests to the PC.
        const auth = await cloud(new Request(url.origin + '/api/me', { headers: { Cookie: request.headers.get('Cookie') || '' } }));
        if (auth.status !== 200) return json({ error: auth.status === 401 ? 'Vui lòng đăng nhập.' : 'Dịch vụ đang kết nối lại.' }, auth.status === 401 ? 401 : 503);
        const legacy = new URL(url.pathname + url.search, env.LEGACY_ORIGIN || 'https://app.kinnect.io.vn');
        const legacySameOrigin = legacy.origin === url.origin;
        const headers = new Headers(request.headers); for (const key of ['Host', 'X-Kinnect-Preview', 'X-Kinnect-Original-Url', 'X-Kinnect-Client-IP']) headers.delete(key);
        if (headers.has('Origin')) headers.set('Origin', legacy.origin);
        if (request.headers.get('Upgrade')?.toLowerCase() === 'websocket') {
            if (path === '/' || path === '/api/cloud/ws') {
                if (!legacySameOrigin && env.LEGACY_ORIGIN && env.SERVERLESS_ONLY !== 'true') {
                    try {
                        const ready = await fetch(new URL('/api/me?legacy=1', legacy), { headers: { Cookie: request.headers.get('Cookie') || '' }, redirect: 'manual', signal: AbortSignal.timeout(2000) });
                        if (ready.ok) {
                            const wsRes = await fetch(new Request(legacy, { method: request.method, headers, redirect: 'manual', signal: AbortSignal.timeout(8000) }));
                            if (wsRes.status === 101) return wsRes;
                        }
                    } catch { }
                }
                const cloudWs = await cloud(request);
                if (cloudWs.status === 101) return cloudWs;
                return cloudWs;
            }
            if (legacySameOrigin || env.SERVERLESS_ONLY === 'true') return json({ error: 'Dịch vụ này cần máy chủ PC.' }, 503);
            const ready = await fetch(new URL('/api/me?legacy=1', legacy), { headers: { Cookie: request.headers.get('Cookie') || '' }, redirect: 'manual', signal: AbortSignal.timeout(3000) });
            if (!ready.ok) return json({ error: 'Máy chủ cuộc gọi đang ngoại tuyến.' }, 503);
        }
        if (legacySameOrigin || env.SERVERLESS_ONLY === 'true') throw Error('PC unavailable');
        const response = await fetch(new Request(legacy, { method: request.method, headers, body: ['GET', 'HEAD'].includes(request.method) ? undefined : request.body, redirect: 'manual', signal: AbortSignal.timeout(8000) }));
        if (response.status >= 500) throw Error('PC unavailable');
        if (response.status === 101) return response;
        if (response.status >= 300 && response.status < 400) return json({ error: 'Đường dẫn chưa sẵn sàng.' }, 503);
        return response;
    } catch {
        if (request.method === 'GET' && (['/api/discover', '/api/friends', '/api/friend-requests', '/api/friend-suggestions'].includes(path) || /^\/api\/users\/[^/]+$/.test(path))) return cloud(request);
        if (request.method === 'GET' && ['/api/posts', '/api/shorts'].includes(path)) return cloud(request);
        if (request.method === 'GET' && path === '/api/stories') return json({ stories: [] });
        if (request.method === 'GET' && path === '/api/blocks') return json({ users: [] });
        if (request.method === 'GET' && path === '/api/bookmarks') return json({ posts: [], shorts: [] });
        if (request.method === 'GET' && path === '/api/me/private/requests') return json({ requests: [] });
        if (request.method === 'GET' && path === '/api/me/private-photos') return json({ photos: [] });
        if (request.method === 'GET' && path === '/api/remembered') return json({ accounts: [] });
        if (request.method === 'GET' && path === '/api/music') return json({ tracks: [] });
        if (request.method === 'GET' && path === '/api/support') return json({ user: null });
        if (request.method === 'GET' && path === '/api/me/ai-consent') return json({ accepted: true, required: false });
        if (request.method === 'GET' && /^\/api\/posts\/[^/]+\/comments$/.test(path)) return json({ comments: [] });
        if (request.method === 'GET' && /^\/api\/shorts\/[^/]+\/comments$/.test(path)) return json({ comments: [] });
        if (request.method === 'GET' && /^\/api\/users\/[^/]+\/private$/.test(path)) return json({ status: 'none', photos: [] });
        if (request.method === 'GET' && /^\/api\/chat-preferences\//.test(path)) return json({ muted: false, pinned: false, unread: 0 });
        if (request.method === 'POST' && ['/api/me/activity', '/api/me/ai-consent'].includes(path)) return json({ ok: true });
        return json({ error: 'Máy chủ ảnh/video đang ngoại tuyến. Đăng nhập và nhắn tin vẫn sử dụng được.', offline: true }, 503);
    }
}
