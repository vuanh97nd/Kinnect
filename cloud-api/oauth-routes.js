import { randomBytes, randomUUID, timingSafeEqual } from 'node:crypto';
import { profile } from './profile.js';
import { hasUser2fa, verifyUser2fa } from './two-factor-cloud.js';

const FB_VERSION = 'v21.0';
const encoder = new TextEncoder();
const safeEqual = (a, b) => {
    if (typeof a !== 'string' || typeof b !== 'string') return false;
    const ba = encoder.encode(a), bb = encoder.encode(b);
    return ba.length > 0 && ba.length === bb.length && timingSafeEqual(ba, bb);
};

const PROVIDERS = {
    google: {
        id: env => env.GOOGLE_CLIENT_ID,
        secret: env => env.GOOGLE_CLIENT_SECRET,
        authorize: 'https://accounts.google.com/o/oauth2/v2/auth',
        token: 'https://oauth2.googleapis.com/token',
        scope: 'openid email profile',
        async profile(accessToken) {
            const r = await fetch('https://openidconnect.googleapis.com/v1/userinfo', { headers: { Authorization: 'Bearer ' + accessToken }, signal: AbortSignal.timeout(10000) });
            if (!r.ok) throw Error('Google không trả thông tin tài khoản.');
            const p = await r.json();
            return { subject: p.sub, email: p.email_verified ? p.email : '', name: p.name || '' };
        }
    },
    facebook: {
        id: env => env.FACEBOOK_APP_ID,
        secret: env => env.FACEBOOK_APP_SECRET,
        authorize: `https://www.facebook.com/${FB_VERSION}/dialog/oauth`,
        token: `https://graph.facebook.com/${FB_VERSION}/oauth/access_token`,
        scope: 'public_profile,email',
        async profile(accessToken) {
            const r = await fetch(`https://graph.facebook.com/${FB_VERSION}/me?fields=id,name,email`, { headers: { Authorization: 'Bearer ' + accessToken }, signal: AbortSignal.timeout(10000) });
            if (!r.ok) throw Error('Facebook không trả thông tin tài khoản.');
            const p = await r.json();
            return { subject: p.id, email: p.email || '', name: p.name || '' };
        }
    }
};

function readCookie(req, name) {
    return (req.headers.get('Cookie') || '').split(';').map(x => x.trim()).find(x => x.startsWith(name + '='))?.slice(name.length + 1) || '';
}

function htmlFinish(location, extraHeaders = {}) {
    const escaped = location.replace(/&/g, '&amp;').replace(/"/g, '&quot;');
    const headers = new Headers({
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-store',
        'Referrer-Policy': 'no-referrer',
        'Content-Security-Policy': "default-src 'none'"
    });
    for (const [k, v] of Object.entries(extraHeaders)) {
        if (Array.isArray(v)) for (const item of v) headers.append(k, item);
        else if (v !== undefined) headers.set(k, v);
    }
    return new Response(`<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width"><meta http-equiv="refresh" content="0;url=${escaped}"><title>Kinnect</title><p>Đang chuyển về Kinnect…</p><p><a href="${escaped}">Mở lại Kinnect</a></p>`, { status: 200, headers });
}

async function oauthStorePut(env, key, value, ttlMs) {
    const stub = env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1'));
    await stub.fetch('https://call-hub/oauth-state/put', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ key, value, ttlMs }) });
}

async function oauthStoreGet(env, key, consume = false) {
    const stub = env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1'));
    const res = await stub.fetch('https://call-hub/oauth-state/get', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ key, consume }) });
    const data = await res.json();
    return data?.value || null;
}

async function oauthStoreDelete(env, key) {
    const stub = env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1'));
    await stub.fetch('https://call-hub/oauth-state/delete', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ key }) });
}

async function suggestUsername(client, email, name) {
    const raw = (email.split('@')[0] || name || 'ban').normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/đ/gi, 'd').toLowerCase().replace(/[^a-z0-9_]/g, '').slice(0, 24);
    let candidate = raw.length >= 3 ? raw : 'ban_' + raw;
    for (let i = 0; i < 10; i++) {
        const exists = (await client.query('SELECT 1 FROM kinnect_core.users WHERE username=$1', [candidate])).rows.length > 0;
        if (!exists) return candidate;
        candidate = (raw.slice(0, 20) || 'ban') + '_' + randomBytes(2).toString('hex');
    }
    return 'ban_' + randomBytes(4).toString('hex');
}

export async function oauthRoute({ request, env, client, identity, json }) {
    const url = new URL(request.url);
    const path = url.pathname;
    if (!path.startsWith('/api/oauth/')) return null;

    const enabled = Object.keys(PROVIDERS).filter(p => PROVIDERS[p].id(env) && PROVIDERS[p].secret(env));
    const publicBase = (env.PUBLIC_URL || 'https://app.kinnect.io.vn').replace(/\/$/, '');
    const callbackUrl = provider => `${publicBase}/api/oauth/${provider}/callback`;
    const appLink = query => 'kinnect://oauth?' + new URLSearchParams(query).toString();

    if (path === '/api/oauth/providers' && request.method === 'GET') {
        return json({ providers: enabled });
    }

    const startMatch = path.match(/^\/api\/oauth\/(google|facebook)\/start$/);
    if (startMatch && request.method === 'GET') {
        const provider = startMatch[1];
        if (!enabled.includes(provider)) return json({ error: 'Chưa bật đăng nhập bằng ' + provider + '.' }, 404);
        if (!env.CALL_HUB) return json({ error: 'Dịch vụ đăng nhập chưa sẵn sàng.' }, 503);
        const p = PROVIDERS[provider];
        const state = randomBytes(24).toString('hex');
        const clientType = url.searchParams.get('client') === 'android' ? 'android' : 'web';
        const returnTarget = url.searchParams.get('returnTo') === '/delete-account' ? '.del' : '';
        const authUrl = new URL(p.authorize);
        authUrl.search = new URLSearchParams({
            client_id: p.id(env),
            redirect_uri: callbackUrl(provider),
            response_type: 'code',
            scope: p.scope,
            state,
            ...(provider === 'google' ? { prompt: 'select_account' } : {})
        }).toString();
        return new Response(null, {
            status: 302,
            headers: {
                Location: authUrl.toString(),
                'Cache-Control': 'no-store',
                'Set-Cookie': `kinnect_oauth=${provider}.${state}.${clientType}${returnTarget}; HttpOnly; Secure; SameSite=Lax; Path=/api/oauth; Max-Age=600`
            }
        });
    }

    const cbMatch = path.match(/^\/api\/oauth\/(google|facebook)\/callback$/);
    if (cbMatch && request.method === 'GET') {
        const provider = cbMatch[1];
        const p = PROVIDERS[provider];
        const clear = 'kinnect_oauth=; HttpOnly; Secure; SameSite=Lax; Path=/api/oauth; Max-Age=0';
        const storedRaw = readCookie(request, 'kinnect_oauth');
        const toDeleteAccount = storedRaw.endsWith('.del');
        const stored = toDeleteAccount ? storedRaw.slice(0, -4) : storedRaw;
        const webBase = toDeleteAccount ? '/delete-account' : '/';
        const android = stored.endsWith('.android');
        const expected = stored.replace(/\.(android|web)$/, '');
        const back = (web, query) => htmlFinish(android ? appLink(query) : web, { 'Set-Cookie': clear });

        if (url.searchParams.get('error') || !url.searchParams.get('code')) return back(webBase + '?oauth_error=cancelled', { error: 'cancelled' });
        if (!expected || !safeEqual(expected, provider + '.' + (url.searchParams.get('state') || ''))) return back(webBase + '?oauth_error=state', { error: 'state' });

        let info;
        try {
            const t = await fetch(p.token, {
                method: 'POST',
                headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                body: new URLSearchParams({
                    client_id: p.id(env),
                    client_secret: p.secret(env),
                    code: url.searchParams.get('code'),
                    redirect_uri: callbackUrl(provider),
                    grant_type: 'authorization_code'
                }),
                signal: AbortSignal.timeout(10000)
            });
            const tok = await t.json();
            if (!t.ok || !tok.access_token) throw Error('Không đổi được mã đăng nhập.');
            info = await p.profile(tok.access_token);
            if (!info.subject) throw Error('Thiếu mã tài khoản.');
        } catch {
            return back(webBase + '?oauth_error=provider', { error: 'provider' });
        }

        const link = (await client.query('SELECT user_id FROM kinnect_core.oauth_accounts WHERE provider=$1 AND subject=$2', [provider, String(info.subject)])).rows[0];
        const linked = link ? (await client.query('SELECT * FROM kinnect_core.users WHERE id=$1', [link.user_id])).rows[0] : null;
        if (linked) {
            if (linked.suspended !== 0) return back(webBase + '?oauth_error=suspended', { error: 'suspended' });
            let has2fa = false;
            if (env.KINNECT_DISABLE_2FA !== '1') {
                has2fa = await hasUser2fa(client, linked);
            }
            if (android || has2fa) {
                const code = randomBytes(24).toString('hex');
                await oauthStorePut(env, 'code:' + code, { userId: linked.id, requires2fa: has2fa }, has2fa ? 180000 : 60000);
                if (android) return back(webBase, { code, ...(has2fa ? { requires2fa: '1' } : {}) });
                return back(webBase + '?oauth=2fa&code=' + code, { code, requires2fa: '1' });
            }
            const sessionToken = await identity.createSession(linked.id);
            return htmlFinish(webBase, { 'Set-Cookie': [clear, `kinnect_session=${sessionToken}; HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age=604800`] });
        }

        if (toDeleteAccount) return back('/delete-account?oauth_error=not_found', { error: 'not_found' });
        const ticket = randomBytes(24).toString('hex');
        await oauthStorePut(env, 'ticket:' + ticket, { provider, subject: String(info.subject), email: info.email || '', name: (info.name || '').slice(0, 60) }, 15 * 60000);
        return back('/?oauth=complete&ticket=' + ticket, { ticket });
    }

    if (path === '/api/oauth/app-session' && request.method === 'POST') {
        const raw = await request.text(); if (raw.length > 2048) return json({ error: 'Quá lớn.' }, 413);
        let b; try { b = JSON.parse(raw); } catch { return json({ error: 'JSON không hợp lệ.' }, 400); }
        const code = typeof b?.code === 'string' ? b.code : '';
        const v = code ? await oauthStoreGet(env, 'code:' + code, false) : null;
        if (!v?.userId) return json({ error: 'Phiên đăng nhập đã hết hạn. Hãy thử lại.' }, 401);
        const u = (await client.query('SELECT * FROM kinnect_core.users WHERE id=$1 AND suspended=0', [v.userId])).rows[0];
        if (!u) return json({ error: 'Phiên đăng nhập đã hết hạn. Hãy thử lại.' }, 401);
        const needs2fa = env.KINNECT_DISABLE_2FA !== '1' && (Boolean(v.requires2fa) || await hasUser2fa(client, u));
        if (needs2fa) {
            const totpCode = b?.totpCode ?? b?.otp ?? b?.code;
            const otpStr = typeof totpCode === 'string' || typeof totpCode === 'number' ? String(totpCode).trim() : '';
            if (!otpStr) return json({ error: 'Nhập mã xác thực 2 lớp (2FA).', requires2fa: true }, 403);
            const ver = await verifyUser2fa(client, u.id, otpStr);
            if (ver.unavailable) return json({ error: 'Dịch vụ xác thực 2 lớp tạm thời gián đoạn.', requires2fa: true }, 503);
            if (!ver.ok) return json({ error: 'Mã xác thực 2 lớp không đúng.', requires2fa: true }, 401);
        }
        const consumed = await oauthStoreGet(env, 'code:' + code, true);
        if (!consumed?.userId) return json({ error: 'Phiên đăng nhập đã hết hạn. Hãy thử lại.' }, 401);
        const token = await identity.createSession(u.id);
        return json({ user: profile(u, true) }, 200, { 'Set-Cookie': `kinnect_session=${token}; HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age=604800` });
    }

    if (path === '/api/oauth/pending' && request.method === 'GET') {
        const ticket = url.searchParams.get('ticket') || '';
        const v = ticket ? await oauthStoreGet(env, 'ticket:' + ticket, false) : null;
        if (!v) return json({ error: 'Phiên đăng nhập đã hết hạn. Hãy thử lại.' }, 404);
        return json({ provider: v.provider, name: v.name, suggestedUsername: await suggestUsername(client, v.email || '', v.name || '') });
    }

    if (path === '/api/oauth/complete' && request.method === 'POST') {
        const raw = await request.text(); if (raw.length > 4096) return json({ error: 'Quá lớn.' }, 413);
        let b; try { b = JSON.parse(raw); } catch { return json({ error: 'JSON không hợp lệ.' }, 400); }
        const ticket = typeof b?.ticket === 'string' ? b.ticket : '';
        const v = ticket ? await oauthStoreGet(env, 'ticket:' + ticket, false) : null;
        if (!v) return json({ error: 'Phiên đăng nhập đã hết hạn. Hãy thử lại.' }, 404);
        if (env.KINNECT_INTERNAL_TESTING === '1') {
            const expected = typeof env.KINNECT_INVITE_CODE === 'string' ? env.KINNECT_INVITE_CODE.trim() : '';
            const provided = typeof b?.inviteCode === 'string' ? b.inviteCode.trim() : '';
            if (expected.length < 8 || !safeEqual(provided, expected)) {
                return json({ error: 'Kinnect đang trong giai đoạn thử nghiệm nội bộ, tạm đóng đăng ký công khai.' }, 403);
            }
        }
        if (b.agree18 !== true) return json({ error: 'Cần xác nhận bạn đủ 18 tuổi.' }, 400);
        const username = (typeof b.username === 'string' ? b.username : '').trim().toLowerCase();
        if (!/^[a-z0-9_]{3,30}$/.test(username)) return json({ error: 'Tên đăng nhập 3–30 chữ không dấu, số hoặc gạch dưới.' }, 400);
        const name = (typeof b.name === 'string' ? b.name.trim().slice(0, 60) : '') || v.name || username;
        const id = randomUUID();
        const now = Date.now();
        await client.query('BEGIN');
        try {
            await client.query(
                `INSERT INTO kinnect_core.users(id,username,password,salt,role,suspended,name,created,profile)
     VALUES($1,$2,$3,$4,'user',0,$5,$6,$7::jsonb)`,
                [id, username, randomBytes(64).toString('hex'), randomBytes(16).toString('hex'), name, now, JSON.stringify({ dm_mode: 'everyone', discoverable: 1 })]
            );
            await client.query(
                'INSERT INTO kinnect_core.oauth_accounts(provider,subject,user_id,email,created) VALUES($1,$2,$3,$4,$5)',
                [v.provider, v.subject, id, v.email || '', now]
            );
            await client.query('COMMIT');
        } catch (err) {
            await client.query('ROLLBACK').catch(() => { });
            if (err.code === '23505') return json({ error: 'Tên đăng nhập hoặc tài khoản liên kết đã tồn tại.' }, 409);
            throw err;
        }
        await oauthStoreDelete(env, 'ticket:' + ticket);
        const token = await identity.createSession(id);
        return json({ user: { id, username, name } }, 200, { 'Set-Cookie': `kinnect_session=${token}; HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age=604800` });
    }

    return json({ error: 'Phương thức không hỗ trợ.' }, 405);
}
