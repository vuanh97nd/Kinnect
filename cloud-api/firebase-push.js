import { createPrivateKey, createSign } from 'node:crypto';

const TOKEN_URI = 'https://oauth2.googleapis.com/token';
const FCM_SCOPE = 'https://www.googleapis.com/auth/firebase.messaging';

const SOCIAL_NOTIFICATION_TEXT = {
  message: 'đã gửi cho bạn một tin nhắn',
  group_message: 'đã nhắn trong nhóm',
  group_call: 'đã bắt đầu cuộc gọi nhóm',
  missed_call: 'Cuộc gọi nhỡ',
  like: 'đã thích bài viết của bạn',
  comment: 'đã bình luận bài viết của bạn',
  comment_reply: 'đã trả lời bình luận của bạn',
  share: 'đã chia sẻ bài viết của bạn',
  short_like: 'đã thích video của bạn',
  short_comment: 'đã bình luận video của bạn',
  follow: 'đã bắt đầu theo dõi bạn',
  friend_request: 'đã gửi lời mời kết bạn',
  friend_accept: 'đã chấp nhận lời mời kết bạn',
  friend_accepted: 'đã chấp nhận lời mời kết bạn'
};

let cachedSaKey = '';
let cachedSa = null;
let cachedAccessToken = null;
let cachedTokenExpiresAt = 0;
let pendingTokenRefresh = null;

function b64url(input) {
  return Buffer.from(input).toString('base64url');
}

export function isValidFcmToken(token) {
  return typeof token === 'string' && /^[A-Za-z0-9:_\-]{32,4096}$/.test(token.trim());
}

export function isValidAppleToken(token) {
  return typeof token === 'string' && /^[0-9a-f]{64,400}$/.test(token.trim().toLowerCase());
}

export function isFcmFlagEnabled(env = {}) {
  const raw = String(env.FCM_ENABLED ?? 'true').trim().toLowerCase();
  return raw !== 'false' && raw !== '0' && raw !== 'off';
}

export function parseServiceAccountFromEnv(env = {}) {
  if (typeof env.FCM_SERVICE_ACCOUNT_JSON === 'string' && env.FCM_SERVICE_ACCOUNT_JSON.trim()) {
    const raw = env.FCM_SERVICE_ACCOUNT_JSON.trim();
    if (cachedSa && cachedSaKey === raw) return cachedSa;
    const parsed = JSON.parse(raw);
    if (!parsed?.project_id || !parsed?.client_email || !parsed?.private_key) {
      throw new Error('FCM_SERVICE_ACCOUNT_JSON missing project_id, client_email, or private_key');
    }
    cachedSaKey = raw;
    cachedSa = {
      projectId: String(parsed.project_id).trim(),
      clientEmail: String(parsed.client_email).trim(),
      privateKey: String(parsed.private_key).replace(/\\n/g, '\n'),
      tokenUri: String(parsed.token_uri || TOKEN_URI).trim()
    };
    return cachedSa;
  }
  if (env.FCM_PROJECT_ID && env.FCM_CLIENT_EMAIL && env.FCM_PRIVATE_KEY) {
    const key = `${env.FCM_PROJECT_ID}|${env.FCM_CLIENT_EMAIL}|${env.FCM_PRIVATE_KEY}`;
    if (cachedSa && cachedSaKey === key) return cachedSa;
    cachedSaKey = key;
    cachedSa = {
      projectId: String(env.FCM_PROJECT_ID).trim(),
      clientEmail: String(env.FCM_CLIENT_EMAIL).trim(),
      privateKey: String(env.FCM_PRIVATE_KEY).replace(/\\n/g, '\n'),
      tokenUri: String(env.FCM_TOKEN_URI || TOKEN_URI).trim()
    };
    return cachedSa;
  }
  return null;
}

export function isFcmConfigured(env = {}) {
  if (!isFcmFlagEnabled(env)) return false;
  try {
    return Boolean(parseServiceAccountFromEnv(env));
  } catch {
    return false;
  }
}

function isMissingTableOrPermError(err) {
  const code = String(err?.code || '');
  return code === '42P01' || code === '42501';
}

async function callHubPush(env, path, payload) {
  if (!env?.CALL_HUB) return null;
  try {
    const stub = env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1'));
    const res = await stub.fetch(`https://call-hub${path}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload || {})
    });
    if (!res.ok) return null;
    return await res.json();
  } catch {
    return null;
  }
}

export async function registerPushDevice({ client, env, userId, kind, token, now = Date.now() }) {
  let storedInPg = false;
  if (client) {
    try {
      await client.query('DELETE FROM kinnect_core.push_devices WHERE kind=$1 AND token=$2 AND user_id<>$3', [kind, token, userId]);
      await client.query(
        'INSERT INTO kinnect_core.push_devices(user_id,kind,token,updated) VALUES($1,$2,$3,$4) ON CONFLICT(user_id,kind,token) DO UPDATE SET updated=EXCLUDED.updated',
        [userId, kind, token, now]
      );
      storedInPg = true;
    } catch (err) {
      if (!isMissingTableOrPermError(err)) throw err;
    }
  }
  if (env?.CALL_HUB) {
    await callHubPush(env, '/push-device/upsert', { userId, kind, token, updated: now });
  } else if (!storedInPg) {
    throw new Error('Push storage unavailable');
  }
}

export async function unregisterPushDevice({ client, env, userId, kind, token }) {
  if (client) {
    try {
      await client.query('DELETE FROM kinnect_core.push_devices WHERE user_id=$1 AND kind=$2 AND token=$3', [userId, kind, token]);
    } catch (err) {
      if (!isMissingTableOrPermError(err)) throw err;
    }
  }
  if (env?.CALL_HUB) {
    await callHubPush(env, '/push-device/delete', { userId, kind, token });
  }
}

export async function getFcmTokensForUser({ client, env, userId }) {
  const tokens = new Set();
  if (client) {
    try {
      const rows = (await client.query("SELECT token FROM kinnect_core.push_devices WHERE user_id=$1 AND kind='fcm'", [userId])).rows;
      for (const row of rows) {
        if (isValidFcmToken(row?.token)) tokens.add(row.token);
      }
    } catch (err) {
      if (!isMissingTableOrPermError(err)) throw err;
    }
  }
  if (env?.CALL_HUB) {
    const data = await callHubPush(env, '/push-device/list', { userId, kind: 'fcm' });
    for (const token of data?.tokens || []) {
      if (isValidFcmToken(token)) tokens.add(token);
    }
  }
  return [...tokens];
}

export async function pruneFcmToken({ client, env, userId, token }) {
  if (client) {
    try {
      await client.query("DELETE FROM kinnect_core.push_devices WHERE user_id=$1 AND kind='fcm' AND token=$2", [userId, token]);
    } catch { }
  }
  if (env?.CALL_HUB) {
    await callHubPush(env, '/push-device/prune', { userId, kind: 'fcm', token });
  }
}

async function getAccessToken(sa, { fetchImpl = fetch, clock = Date.now, forceRefresh = false } = {}) {
  const now = clock();
  if (!forceRefresh && cachedAccessToken && now < cachedTokenExpiresAt - 60000) {
    return cachedAccessToken;
  }
  if (pendingTokenRefresh && !forceRefresh) {
    return pendingTokenRefresh;
  }

  pendingTokenRefresh = (async () => {
    const refreshNow = clock();
    const iat = Math.floor(refreshNow / 1000);
    const exp = iat + 3600;
    const header = b64url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
    const claims = b64url(JSON.stringify({
      iss: sa.clientEmail,
      scope: FCM_SCOPE,
      aud: sa.tokenUri || TOKEN_URI,
      iat,
      exp
    }));
    const unsignedJwt = `${header}.${claims}`;
    const signer = createSign('RSA-SHA256');
    signer.update(unsignedJwt);
    signer.end();
    const signature = signer.sign(createPrivateKey(sa.privateKey)).toString('base64url');
    const assertion = `${unsignedJwt}.${signature}`;

    const resp = await fetchImpl(sa.tokenUri || TOKEN_URI, {
      method: 'POST',
      signal: AbortSignal.timeout(10000),
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
        assertion
      }).toString()
    });
    if (!resp.ok) {
      throw new Error(`FCM OAuth2 token exchange failed: HTTP ${resp.status}`);
    }
    const data = await resp.json();
    if (!data?.access_token) {
      throw new Error('FCM OAuth2 response missing access_token');
    }
    cachedAccessToken = data.access_token;
    cachedTokenExpiresAt = refreshNow + (Number(data.expires_in) || 3600) * 1000;
    return cachedAccessToken;
  })();

  try {
    return await pendingTokenRefresh;
  } finally {
    pendingTokenRefresh = null;
  }
}

function buildDataStrings(dataObj = {}) {
  const out = {};
  for (const [k, v] of Object.entries(dataObj)) {
    if (v === undefined || v === null) continue;
    out[String(k)] = typeof v === 'string' ? v : JSON.stringify(v);
  }
  return out;
}

export async function deliverFcmToUser({
  env,
  client,
  userId,
  tokens: explicitTokens,
  title = '',
  body = '',
  data = {},
  highPriority = true,
  ttlSeconds = 86400,
  channelId = 'kinnect_messages_v1',
  dataOnly = false,
  fetchImpl = fetch,
  clock = Date.now
}) {
  if (!isFcmConfigured(env) || !userId) return [];
  const sa = parseServiceAccountFromEnv(env);
  if (!sa) return [];

  const tokens = Array.isArray(explicitTokens)
    ? explicitTokens.filter(isValidFcmToken)
    : await getFcmTokensForUser({ client, env, userId });
  if (!tokens.length) return [];

  const accessToken = await getAccessToken(sa, { fetchImpl, clock });
  const endpoint = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(sa.projectId)}/messages:send`;

  return Promise.all(tokens.map(async token => {
    const message = {
      token,
      data: buildDataStrings(data),
      android: {
        priority: highPriority ? 'HIGH' : 'NORMAL',
        ttl: `${Math.max(0, Math.min(2419200, Number(ttlSeconds) || 86400))}s`,
        ...(dataOnly ? {} : {
          notification: {
            channel_id: channelId,
            sound: 'default'
          }
        })
      }
    };
    if (!dataOnly && (title || body)) {
      message.notification = { title, body };
    }

    try {
      const sendOnce = async bearer => {
        const resp = await fetchImpl(endpoint, {
          method: 'POST',
          signal: AbortSignal.timeout(10000),
          headers: {
            Authorization: `Bearer ${bearer}`,
            'Content-Type': 'application/json'
          },
          body: JSON.stringify({ message })
        });
        let respBody = {};
        try { respBody = await resp.json(); } catch { }
        return { resp, respBody };
      };

      let { resp, respBody } = await sendOnce(accessToken);
      if (resp.status === 401) {
        cachedAccessToken = null;
        cachedTokenExpiresAt = 0;
        const refreshed = await getAccessToken(sa, { fetchImpl, clock, forceRefresh: true });
        ({ resp, respBody } = await sendOnce(refreshed));
      }

      const details = Array.isArray(respBody?.error?.details) ? respBody.error.details : [];
      const errCode = details.find(d => d?.errorCode)?.errorCode || respBody?.error?.status || '';
      const errMsg = String(respBody?.error?.message || '');
      const isInvalidArg = resp.status === 400 && errCode === 'INVALID_ARGUMENT' && (
        details.some(d => Array.isArray(d?.fieldViolations) && d.fieldViolations.some(v => v?.field === 'message.token' || v?.field === 'token')) ||
        /not a valid fcm registration token|registration token is not a valid|invalid registration token/i.test(errMsg)
      );
      if (resp.status === 404 || errCode === 'UNREGISTERED' || isInvalidArg) {
        await pruneFcmToken({ client, env, userId, token });
      }
      return { ok: resp.ok, status: resp.status, errorCode: errCode || undefined };
    } catch (err) {
      return { ok: false, error: err?.message || 'FCM send failed' };
    }
  }));
}

export async function sendFcmCall({ env, client, targetId, call, callerInfo, tokens, fetchImpl = fetch, clock = Date.now }) {
  if (!isFcmConfigured(env) || !targetId || !call || !callerInfo) return [];
  return deliverFcmToUser({
    env,
    client,
    userId: targetId,
    tokens,
    title: callerInfo.name || 'Kinnect',
    body: call.mode === 'video' ? 'Cuộc gọi video đến…' : 'Cuộc gọi thoại đến…',
    channelId: 'kinnect_calls_v2',
    highPriority: true,
    ttlSeconds: 45,
    dataOnly: true,
    fetchImpl,
    clock,
    data: {
      type: 'call',
      callId: call.id,
      mode: call.mode || 'audio',
      callerId: callerInfo.id || '',
      callerName: callerInfo.name || 'Kinnect',
      at: String(clock())
    }
  });
}

export async function sendFcmCallEnded({ env, client, targetId, call, reason, callerInfo, tokens, fetchImpl = fetch, clock = Date.now }) {
  if (!isFcmConfigured(env) || !targetId || !call) return [];
  return deliverFcmToUser({
    env,
    client,
    userId: targetId,
    tokens,
    highPriority: true,
    ttlSeconds: 60,
    dataOnly: true,
    fetchImpl,
    clock,
    data: {
      type: 'call-ended',
      callId: call.id,
      reason: reason || 'ended',
      mode: call.mode || 'audio',
      callerId: callerInfo?.id || call.callerUserId || '',
      callerName: callerInfo?.name || ''
    }
  });
}

export async function sendFcmChatMessage({
  env,
  client,
  db,
  sender,
  recipientIds,
  conversationId,
  messageId,
  kind,
  bodyText = '',
  attachmentName = '',
  created = Date.now(),
  fetchImpl = fetch,
  clock = Date.now
}) {
  if (!isFcmConfigured(env) || !sender?.id || !Array.isArray(recipientIds) || !recipientIds.length) return [];
  const targets = [...new Set(recipientIds.filter(id => id && id !== sender.id))];
  if (!targets.length) return [];

  let mutedIds = new Set();
  if (db) {
    try {
      const prefRows = (await db.prepare('SELECT user_id, muted FROM chat_preferences WHERE conversation_id=?').bind(conversationId).all()).results || [];
      for (const row of prefRows) {
        if (Number(row?.muted) === 1 && row?.user_id) mutedIds.add(row.user_id);
      }
    } catch { }
  }

  let eligibleIds = targets.filter(id => !mutedIds.has(id));
  if (!eligibleIds.length) return [];

  if (client) {
    try {
      const activeUsers = (await client.query(
        'SELECT id FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended=0 AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=kinnect_core.users.id AND b.target=$2) OR (b.actor=$2 AND b.target=kinnect_core.users.id))',
        [eligibleIds, sender.id]
      )).rows;
      const allowedSet = new Set(activeUsers.map(r => r.id));
      eligibleIds = eligibleIds.filter(id => allowedSet.has(id));
    } catch { }
  }
  if (!eligibleIds.length) return [];

  const cleanText = typeof bodyText === 'string' && !bodyText.startsWith('{')
    ? bodyText.replace(/\s+/g, ' ').trim().slice(0, 160)
    : '';
  const body = cleanText || (attachmentName ? `Đã gửi tệp: ${String(attachmentName).slice(0, 80)}` : (SOCIAL_NOTIFICATION_TEXT[kind] || 'có tin nhắn mới'));
  const title = sender.name || 'Kinnect';
  const ref = kind === 'message' ? messageId : conversationId;

  return Promise.all(eligibleIds.map(async userId => {
    const notificationId = `chat_${messageId}:${userId}`;
    return deliverFcmToUser({
      env,
      client,
      userId,
      title,
      body,
      channelId: 'kinnect_messages_v1',
      highPriority: true,
      ttlSeconds: 86400,
      fetchImpl,
      clock,
      data: {
        type: 'notification',
        notificationId,
        kind,
        actorId: sender.id,
        ref: ref || '',
        created: String(created)
      }
    });
  }));
}

export async function sendFcmSocialNotification({
  env,
  client,
  userId,
  actor,
  kind,
  ref = '',
  notificationId = '',
  tokens,
  created = Date.now(),
  fetchImpl = fetch,
  clock = Date.now
}) {
  if (!isFcmConfigured(env) || !userId || !actor?.id) return [];
  const body = SOCIAL_NOTIFICATION_TEXT[kind] || 'có thông báo mới trên Kinnect';
  return deliverFcmToUser({
    env,
    client,
    userId,
    tokens,
    title: actor.name || 'Kinnect',
    body,
    channelId: 'kinnect_messages_v1',
    highPriority: true,
    ttlSeconds: 86400,
    fetchImpl,
    clock,
    data: {
      type: 'notification',
      notificationId: notificationId || `${kind}_${created}`,
      kind,
      actorId: actor.id,
      ref: ref || '',
      created: String(created)
    }
  });
}

export function resetFcmCacheForTests() {
  cachedSaKey = '';
  cachedSa = null;
  cachedAccessToken = null;
  cachedTokenExpiresAt = 0;
  pendingTokenRefresh = null;
}
