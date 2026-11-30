#!/usr/bin/env node
/**
 * Google Play Android Publisher API v3 CLI for Kinnect (`app.kinnect.live`).
 * Uses Node.js built-in `node:crypto` + `fetch` with a Google Cloud Service Account JSON key.
 *
 * Never logs or writes private keys or OAuth tokens.
 */
import { createPrivateKey, sign } from 'node:crypto';
import { readFile, stat } from 'node:fs/promises';
import { basename, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

export const DEFAULT_PACKAGE = 'app.kinnect.live';
export const DEFAULT_KEY_PATH = 'D:/Kinnect-Server/data/play-billing/service-account.json';
export const PUBLISHER_SCOPE = 'https://www.googleapis.com/auth/androidpublisher';
export const API_BASE = 'https://androidpublisher.googleapis.com/androidpublisher/v3/applications';
export const UPLOAD_BASE = 'https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications';
export const TOKEN_URI = 'https://oauth2.googleapis.com/token';

const VALID_TRACKS = new Set(['production', 'internal', 'alpha', 'beta']);
const VALID_STATUSES = new Set(['completed', 'draft', 'halted', 'inProgress']);

function b64url(input) {
  return Buffer.from(typeof input === 'string' ? input : JSON.stringify(input)).toString('base64url');
}

export function resolveKeyPath(explicitPath, env = process.env) {
  return resolve(String(explicitPath || env.PLAY_SERVICE_ACCOUNT_FILE || DEFAULT_KEY_PATH));
}

export function parseServiceAccount(rawJson) {
  const parsed = typeof rawJson === 'string' ? JSON.parse(rawJson) : rawJson;
  if (!parsed || typeof parsed !== 'object') {
    throw new Error('Service account JSON must be an object.');
  }
  const clientEmail = String(parsed.client_email || '').trim();
  const privateKey = String(parsed.private_key || '').trim();
  const tokenUri = String(parsed.token_uri || TOKEN_URI).trim();
  if (!clientEmail || !privateKey) {
    throw new Error('Service account JSON is missing client_email or private_key.');
  }
  if (!tokenUri.startsWith('https://')) {
    throw new Error('Service account token_uri must use HTTPS.');
  }
  return {
    projectId: String(parsed.project_id || '').trim(),
    clientEmail,
    privateKey,
    tokenUri,
  };
}

export function buildJwtAssertion(account, nowSec = Math.floor(Date.now() / 1000)) {
  const header = { alg: 'RS256', typ: 'JWT' };
  const payload = {
    iss: account.clientEmail,
    scope: PUBLISHER_SCOPE,
    aud: account.tokenUri || TOKEN_URI,
    iat: nowSec,
    exp: nowSec + 3600,
  };
  const signingInput = `${b64url(header)}.${b64url(payload)}`;
  const signature = sign('RSA-SHA256', Buffer.from(signingInput), createPrivateKey(account.privateKey)).toString('base64url');
  return `${signingInput}.${signature}`;
}

export async function fetchAccessToken(account, fetchImpl = fetch, clock = Date.now) {
  const assertion = buildJwtAssertion(account, Math.floor(clock() / 1000));
  const res = await fetchImpl(account.tokenUri || TOKEN_URI, {
    method: 'POST',
    redirect: 'error',
    signal: AbortSignal.timeout(20000),
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({
      grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
      assertion,
    }).toString(),
  });
  const text = await res.text();
  if (!res.ok) {
    throw new Error(`OAuth2 token exchange failed (${res.status}): ${extractApiError(text)}`);
  }
  const data = JSON.parse(text);
  if (!data.access_token) {
    throw new Error('OAuth2 response did not include access_token.');
  }
  return String(data.access_token);
}

export function extractApiError(raw) {
  try {
    const parsed = JSON.parse(raw);
    if (parsed?.error?.message) return String(parsed.error.message);
    if (parsed?.error_description) return `${parsed.error}: ${parsed.error_description}`;
    if (parsed?.error) return String(parsed.error);
  } catch {
    // plain text fallback
  }
  return String(raw || '').slice(0, 400);
}

export function buildTrackBody({ track, versionCode, status = 'completed', releaseName, notesVi, notesEn, userFraction }) {
  if (!VALID_TRACKS.has(track)) {
    throw new Error(`Unsupported track "${track}". Expected one of: ${[...VALID_TRACKS].join(', ')}`);
  }
  if (!VALID_STATUSES.has(status)) {
    throw new Error(`Unsupported release status "${status}". Expected one of: ${[...VALID_STATUSES].join(', ')}`);
  }
  const codeNum = Number(versionCode);
  if (!Number.isInteger(codeNum) || codeNum <= 0) {
    throw new Error(`Invalid versionCode "${versionCode}".`);
  }
  const release = {
    versionCodes: [String(codeNum)],
    status,
  };
  if (releaseName) release.name = String(releaseName);
  if (status === 'inProgress') {
    const frac = Number(userFraction);
    if (!(frac > 0 && frac < 1)) {
      throw new Error('userFraction (0 < f < 1) is required when status is inProgress.');
    }
    release.userFraction = frac;
  }
  const releaseNotes = [];
  if (notesVi) releaseNotes.push({ language: 'vi-VN', text: String(notesVi).slice(0, 500) });
  if (notesEn) releaseNotes.push({ language: 'en-US', text: String(notesEn).slice(0, 500) });
  if (releaseNotes.length) release.releaseNotes = releaseNotes;
  return { track, releases: [release] };
}

export function parseCliArgs(argv) {
  const args = [...argv];
  const command = args.shift() || 'status';
  const opts = {
    command,
    packageName: DEFAULT_PACKAGE,
    track: 'production',
    status: 'completed',
    changesNotSentForReview: false,
    allowReviewHoldFallback: false,
    dryRun: false,
  };
  for (let i = 0; i < args.length; i++) {
    const flag = args[i];
    const next = () => {
      if (i + 1 >= args.length) throw new Error(`Missing value for ${flag}`);
      return args[++i];
    };
    if (flag === '--key') opts.keyPath = next();
    else if (flag === '--package') opts.packageName = next();
    else if (flag === '--aab') opts.aabPath = next();
    else if (flag === '--version-code') opts.versionCode = Number(next());
    else if (flag === '--track') opts.track = next();
    else if (flag === '--status') opts.status = next();
    else if (flag === '--name') opts.releaseName = next();
    else if (flag === '--notes') opts.notesVi = next();
    else if (flag === '--notes-en') opts.notesEn = next();
    else if (flag === '--rollout') opts.userFraction = Number(next());
    else if (flag === '--changes-not-sent-for-review') opts.changesNotSentForReview = true;
    else if (flag === '--allow-review-hold-fallback') opts.allowReviewHoldFallback = true;
    else if (flag === '--dry-run') opts.dryRun = true;
    else if (flag === '-h' || flag === '--help') opts.command = 'help';
    else throw new Error(`Unknown argument: ${flag}`);
  }
  return opts;
}

export function createPublisherClient({ account, packageName = DEFAULT_PACKAGE, fetchImpl = fetch, clock = Date.now }) {
  let cachedToken = null;
  let expiresAt = 0;

  async function token() {
    if (cachedToken && expiresAt > clock() + 60000) return cachedToken;
    cachedToken = await fetchAccessToken(account, fetchImpl, clock);
    expiresAt = clock() + 50 * 60 * 1000;
    return cachedToken;
  }

  async function api(path, { method = 'GET', body, timeoutMs = 30000 } = {}) {
    const url = `${API_BASE}/${encodeURIComponent(packageName)}${path}`;
    const headers = { Authorization: `Bearer ${await token()}` };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const res = await fetchImpl(url, {
      method,
      redirect: 'error',
      signal: AbortSignal.timeout(timeoutMs),
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
    });
    const text = await res.text();
    if (!res.ok) {
      const err = new Error(`Play API ${method} ${path} failed (${res.status}): ${extractApiError(text)}`);
      err.status = res.status;
      err.body = text;
      throw err;
    }
    return text ? JSON.parse(text) : {};
  }

  async function uploadBundle(editId, aabBuffer) {
    const authToken = await token();
    const initUrl = `${UPLOAD_BASE}/${encodeURIComponent(packageName)}/edits/${encodeURIComponent(editId)}/bundles?uploadType=resumable`;
    const initRes = await fetchImpl(initUrl, {
      method: 'POST',
      redirect: 'error',
      signal: AbortSignal.timeout(30000),
      headers: {
        Authorization: `Bearer ${authToken}`,
        'Content-Type': 'application/json; charset=UTF-8',
        'X-Upload-Content-Type': 'application/octet-stream',
        'X-Upload-Content-Length': String(aabBuffer.length),
      },
      body: '{}',
    });
    const initText = await initRes.text();
    if (!initRes.ok) {
      throw new Error(`Play API resumable init failed (${initRes.status}): ${extractApiError(initText)}`);
    }
    const uploadUri = initRes.headers.get('location');
    if (!uploadUri || !uploadUri.startsWith('https://')) {
      throw new Error('Play API resumable init missing HTTPS Location header.');
    }
    const putRes = await fetchImpl(uploadUri, {
      method: 'PUT',
      redirect: 'error',
      signal: AbortSignal.timeout(300000),
      headers: {
        'Content-Type': 'application/octet-stream',
        'Content-Length': String(aabBuffer.length),
      },
      body: aabBuffer,
    });
    const putText = await putRes.text();
    if (!putRes.ok) {
      throw new Error(`Play API bundle upload failed (${putRes.status}): ${extractApiError(putText)}`);
    }
    return JSON.parse(putText);
  }

  return {
    openEdit: () => api('/edits', { method: 'POST', body: {} }),
    deleteEdit: editId => api(`/edits/${encodeURIComponent(editId)}`, { method: 'DELETE' }),
    listTracks: editId => api(`/edits/${encodeURIComponent(editId)}/tracks`),
    listBundles: editId => api(`/edits/${encodeURIComponent(editId)}/bundles`),
    uploadBundle,
    updateTrack: (editId, track, payload) =>
      api(`/edits/${encodeURIComponent(editId)}/tracks/${encodeURIComponent(track)}`, { method: 'PUT', body: payload }),
    validateEdit: editId => api(`/edits/${encodeURIComponent(editId)}:validate`, { method: 'POST', body: {} }),
    commitEdit: (editId, { changesNotSentForReview = false } = {}) =>
      api(`/edits/${encodeURIComponent(editId)}:commit${changesNotSentForReview ? '?changesNotSentForReview=true' : ''}`, {
        method: 'POST',
        body: {},
      }),
  };
}

export async function runStatus(client, account, packageName) {
  const edit = await client.openEdit();
  try {
    const [tracksRes, bundlesRes] = await Promise.all([
      client.listTracks(edit.id),
      client.listBundles(edit.id),
    ]);
    return {
      ok: true,
      packageName,
      projectId: account.projectId,
      serviceAccount: account.clientEmail,
      tracks: (tracksRes.tracks || []).map(t => ({
        track: t.track,
        releases: (t.releases || []).map(r => ({
          name: r.name || '',
          status: r.status,
          versionCodes: r.versionCodes || [],
          userFraction: r.userFraction,
        })),
      })),
      bundlesCount: (bundlesRes.bundles || []).length,
      latestBundles: (bundlesRes.bundles || []).slice(-5).map(b => ({
        versionCode: b.versionCode,
        sha256: b.sha256,
      })),
    };
  } finally {
    await client.deleteEdit(edit.id).catch(() => {});
  }
}

async function applyTrackAndCommit(client, edit, opts, versionCode, releaseName, extra = {}) {
  const trackPayload = buildTrackBody({
    track: opts.track,
    versionCode,
    status: opts.status,
    releaseName,
    notesVi: opts.notesVi,
    notesEn: opts.notesEn,
    userFraction: opts.userFraction,
  });
  const updatedTrack = await client.updateTrack(edit.id, opts.track, trackPayload);
  await client.validateEdit(edit.id);
  if (opts.dryRun) {
    return {
      ok: true,
      dryRun: true,
      packageName: opts.packageName,
      track: opts.track,
      ...extra,
      updatedTrack,
    };
  }
  let changesNotSentForReview = Boolean(opts.changesNotSentForReview);
  let commitRes;
  try {
    commitRes = await client.commitEdit(edit.id, { changesNotSentForReview });
  } catch (err) {
    if (
      !changesNotSentForReview &&
      opts.allowReviewHoldFallback &&
      err.status === 400 &&
      String(err.message || '').includes('changesNotSentForReview')
    ) {
      changesNotSentForReview = true;
      commitRes = await client.commitEdit(edit.id, { changesNotSentForReview: true });
    } else {
      throw err;
    }
  }
  return {
    ok: true,
    dryRun: false,
    packageName: opts.packageName,
    track: opts.track,
    ...extra,
    updatedTrack,
    changesNotSentForReview,
    committedEditId: commitRes?.id || edit.id,
  };
}

export async function runUpload(client, opts) {
  if (!opts.aabPath) throw new Error('Missing --aab <path> for upload.');
  const aabFile = resolve(opts.aabPath);
  const info = await stat(aabFile);
  if (!info.isFile() || info.size < 1024) {
    throw new Error(`Invalid AAB file: ${aabFile}`);
  }
  const aabBytes = await readFile(aabFile);
  const edit = await client.openEdit();
  let committed = false;
  try {
    const bundle = await client.uploadBundle(edit.id, aabBytes);
    const out = await applyTrackAndCommit(
      client,
      edit,
      opts,
      bundle.versionCode,
      opts.releaseName || basename(aabFile),
      { aab: aabFile, sizeBytes: info.size, uploadedBundle: bundle },
    );
    committed = !opts.dryRun;
    return out;
  } finally {
    if (!committed) {
      await client.deleteEdit(edit.id).catch(() => {});
    }
  }
}

export async function runPromote(client, opts) {
  const codeNum = Number(opts.versionCode);
  if (!Number.isInteger(codeNum) || codeNum <= 0) {
    throw new Error('Missing or invalid --version-code <n> for promote.');
  }
  const edit = await client.openEdit();
  let committed = false;
  try {
    const out = await applyTrackAndCommit(
      client,
      edit,
      opts,
      codeNum,
      opts.releaseName || String(codeNum),
      { versionCode: codeNum },
    );
    committed = !opts.dryRun;
    return out;
  } finally {
    if (!committed) {
      await client.deleteEdit(edit.id).catch(() => {});
    }
  }
}

function usage() {
  return [
    'Usage:',
    '  node scripts/play-console-api.mjs status [--key <service-account.json>] [--package app.kinnect.live]',
    '  node scripts/play-console-api.mjs upload --aab <file.aab> [--track production] [--status completed] [--name "..."] [--notes "..."] [--notes-en "..."] [--changes-not-sent-for-review] [--allow-review-hold-fallback] [--dry-run]',
    '  node scripts/play-console-api.mjs promote --version-code <n> [--track production] [--status completed] [--name "..."] [--notes "..."] [--notes-en "..."] [--changes-not-sent-for-review] [--allow-review-hold-fallback] [--dry-run]',
  ].join('\n');
}

async function main() {
  const opts = parseCliArgs(process.argv.slice(2));
  if (opts.command === 'help') {
    console.log(usage());
    return;
  }
  const keyPath = resolveKeyPath(opts.keyPath);
  const raw = await readFile(keyPath, 'utf8');
  const account = parseServiceAccount(raw);
  const client = createPublisherClient({ account, packageName: opts.packageName });
  let result;
  if (opts.command === 'status') {
    result = await runStatus(client, account, opts.packageName);
  } else if (opts.command === 'upload') {
    result = await runUpload(client, opts);
  } else if (opts.command === 'promote') {
    result = await runPromote(client, opts);
  } else {
    throw new Error(`Unsupported command "${opts.command}".\n${usage()}`);
  }
  console.log(JSON.stringify(result, null, 2));
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  main().catch(err => {
    console.error(JSON.stringify({ ok: false, error: err?.message || String(err) }, null, 2));
    process.exit(1);
  });
}
