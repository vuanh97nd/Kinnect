import test from 'node:test';
import assert from 'node:assert/strict';
import { generateKeyPairSync } from 'node:crypto';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  DEFAULT_KEY_PATH,
  DEFAULT_PACKAGE,
  buildJwtAssertion,
  buildTrackBody,
  createPublisherClient,
  parseCliArgs,
  parseServiceAccount,
  resolveKeyPath,
  runPromote,
  runStatus,
  runUpload,
} from '../scripts/play-console-api.mjs';

const { privateKey } = generateKeyPairSync('rsa', {
  modulusLength: 2048,
  privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
  publicKeyEncoding: { type: 'spki', format: 'pem' },
});

const SAMPLE_ACCOUNT = parseServiceAccount({
  project_id: 'kinnect-7dda9',
  client_email: 'kinnect-play-publisher@kinnect-7dda9.iam.gserviceaccount.com',
  private_key: privateKey,
  token_uri: 'https://oauth2.googleapis.com/token',
});

test('play-console-api: resolves service account path and rejects malformed or non-HTTPS keys', () => {
  assert.match(resolveKeyPath(undefined, {}), /service-account\.json$/);
  assert.equal(resolveKeyPath(undefined, {}).replace(/\\/g, '/').endsWith('play-billing/service-account.json'), true);
  assert.equal(DEFAULT_KEY_PATH, 'D:/Kinnect-Server/data/play-billing/service-account.json');
  assert.equal(DEFAULT_PACKAGE, 'app.kinnect.live');

  assert.throws(() => parseServiceAccount({ client_email: 'a@b.c' }), /missing client_email or private_key/i);
  assert.throws(
    () => parseServiceAccount({ client_email: 'a@b.c', private_key: privateKey, token_uri: 'http://insecure.example' }),
    /HTTPS/i,
  );
});

test('play-console-api: builds RS256 JWT assertion and valid track payloads', () => {
  const jwt = buildJwtAssertion(SAMPLE_ACCOUNT, 1700000000);
  const parts = jwt.split('.');
  assert.equal(parts.length, 3);
  const claims = JSON.parse(Buffer.from(parts[1], 'base64url').toString('utf8'));
  assert.equal(claims.iss, SAMPLE_ACCOUNT.clientEmail);
  assert.equal(claims.scope, 'https://www.googleapis.com/auth/androidpublisher');
  assert.equal(claims.exp - claims.iat, 3600);

  const track = buildTrackBody({
    track: 'production',
    versionCode: 145,
    status: 'completed',
    releaseName: '1.2.32 (145)',
    notesVi: 'Nâng cấp giao diện',
    notesEn: 'UI upgrade',
  });
  assert.deepEqual(track, {
    track: 'production',
    releases: [
      {
        versionCodes: ['145'],
        status: 'completed',
        name: '1.2.32 (145)',
        releaseNotes: [
          { language: 'vi-VN', text: 'Nâng cấp giao diện' },
          { language: 'en-US', text: 'UI upgrade' },
        ],
      },
    ],
  });

  assert.throws(() => buildTrackBody({ track: 'invalid', versionCode: 145 }), /Unsupported track/);
  assert.throws(() => buildTrackBody({ track: 'production', versionCode: 145, status: 'inProgress' }), /userFraction/);
});

test('play-console-api: parses CLI options accurately', () => {
  const parsed = parseCliArgs([
    'upload',
    '--aab',
    'dist/google-play/Kinnect-1.2.32-b145-play.aab',
    '--track',
    'internal',
    '--status',
    'draft',
    '--name',
    '1.2.32 (145)',
    '--changes-not-sent-for-review',
    '--allow-review-hold-fallback',
    '--dry-run',
  ]);
  assert.equal(parsed.command, 'upload');
  assert.equal(parsed.track, 'internal');
  assert.equal(parsed.status, 'draft');
  assert.equal(parsed.changesNotSentForReview, true);
  assert.equal(parsed.allowReviewHoldFallback, true);
  assert.equal(parsed.dryRun, true);
});

test('play-console-api: runStatus opens, inspects, and always cleans up edit without leaking token', async () => {
  const calls = [];
  const mockFetch = async (url, init = {}) => {
    calls.push({ url: String(url), method: init.method || 'GET' });
    if (String(url) === 'https://oauth2.googleapis.com/token') {
      return new Response(JSON.stringify({ access_token: 'mock-secret-token', expires_in: 3600 }), { status: 200 });
    }
    if (String(url).endsWith('/edits') && init.method === 'POST') {
      return new Response(JSON.stringify({ id: 'edit-123' }), { status: 200 });
    }
    if (String(url).endsWith('/edits/edit-123/tracks')) {
      return new Response(JSON.stringify({ tracks: [{ track: 'production', releases: [{ name: '1.2.18 (131)', status: 'completed', versionCodes: ['131'] }] }] }), { status: 200 });
    }
    if (String(url).endsWith('/edits/edit-123/bundles')) {
      return new Response(JSON.stringify({ bundles: [{ versionCode: 131, sha256: 'abc' }] }), { status: 200 });
    }
    if (String(url).endsWith('/edits/edit-123') && init.method === 'DELETE') {
      return new Response('', { status: 204 });
    }
    throw new Error(`Unexpected URL: ${url}`);
  };

  const client = createPublisherClient({ account: SAMPLE_ACCOUNT, fetchImpl: mockFetch });
  const res = await runStatus(client, SAMPLE_ACCOUNT, DEFAULT_PACKAGE);
  assert.equal(res.ok, true);
  assert.equal(res.tracks[0].releases[0].versionCodes[0], '131');
  assert.equal(JSON.stringify(res).includes('mock-secret-token'), false);
  assert.equal(calls.some(c => c.method === 'DELETE' && c.url.endsWith('/edits/edit-123')), true);
});

test('play-console-api: runUpload handles resumable upload, validation, and commit fallback cleanly', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'kinnect-play-api-'));
  try {
    const aabPath = join(dir, 'Kinnect-1.2.32-b145-play.aab');
    writeFileSync(aabPath, Buffer.alloc(2048, 7));

    let commitCalls = 0;
    const mockFetch = async (url, init = {}) => {
      const sUrl = String(url);
      if (sUrl === 'https://oauth2.googleapis.com/token') {
        return new Response(JSON.stringify({ access_token: 'tok', expires_in: 3600 }), { status: 200 });
      }
      if (sUrl.endsWith('/edits') && init.method === 'POST') {
        return new Response(JSON.stringify({ id: 'edit-upload-1' }), { status: 200 });
      }
      if (sUrl.includes('/bundles?uploadType=resumable') && init.method === 'POST') {
        return new Response('', { status: 200, headers: { Location: 'https://androidpublisher.googleapis.com/upload/resumable/session-99' } });
      }
      if (sUrl === 'https://androidpublisher.googleapis.com/upload/resumable/session-99' && init.method === 'PUT') {
        return new Response(JSON.stringify({ versionCode: 145, sha256: 'deadbeef' }), { status: 200 });
      }
      if (sUrl.endsWith('/tracks/production') && init.method === 'PUT') {
        return new Response(init.body, { status: 200 });
      }
      if (sUrl.endsWith(':validate') && init.method === 'POST') {
        return new Response(JSON.stringify({ id: 'edit-upload-1' }), { status: 200 });
      }
      if (sUrl.includes(':commit') && init.method === 'POST') {
        commitCalls++;
        if (!sUrl.includes('changesNotSentForReview=true')) {
          return new Response(JSON.stringify({ error: { message: 'Please set changesNotSentForReview to true' } }), { status: 400 });
        }
        return new Response(JSON.stringify({ id: 'edit-upload-1' }), { status: 200 });
      }
      throw new Error(`Unexpected request: ${init.method} ${sUrl}`);
    };

    const client = createPublisherClient({ account: SAMPLE_ACCOUNT, fetchImpl: mockFetch });
    const out = await runUpload(client, {
      packageName: DEFAULT_PACKAGE,
      aabPath,
      track: 'production',
      status: 'completed',
      releaseName: '1.2.32 (145)',
      allowReviewHoldFallback: true,
    });
    assert.equal(out.ok, true);
    assert.equal(out.uploadedBundle.versionCode, 145);
    assert.equal(out.changesNotSentForReview, true);
    assert.equal(commitCalls, 2);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('play-console-api: runPromote promotes existing versionCode to production track cleanly', async () => {
  const parsed = parseCliArgs(['promote', '--version-code', '154', '--track', 'production', '--name', '1.2.41 (154)']);
  assert.equal(parsed.command, 'promote');
  assert.equal(parsed.versionCode, 154);

  let trackBody = null;
  const mockFetch = async (url, init = {}) => {
    const sUrl = String(url);
    if (sUrl === 'https://oauth2.googleapis.com/token') {
      return new Response(JSON.stringify({ access_token: 'tok', expires_in: 3600 }), { status: 200 });
    }
    if (sUrl.endsWith('/edits') && init.method === 'POST') {
      return new Response(JSON.stringify({ id: 'edit-promote-1' }), { status: 200 });
    }
    if (sUrl.endsWith('/tracks/production') && init.method === 'PUT') {
      trackBody = JSON.parse(init.body);
      return new Response(init.body, { status: 200 });
    }
    if (sUrl.endsWith(':validate') && init.method === 'POST') {
      return new Response(JSON.stringify({ id: 'edit-promote-1' }), { status: 200 });
    }
    if (sUrl.includes(':commit') && init.method === 'POST') {
      return new Response(JSON.stringify({ id: 'edit-promote-1' }), { status: 200 });
    }
    throw new Error(`Unexpected request: ${init.method} ${sUrl}`);
  };

  const client = createPublisherClient({ account: SAMPLE_ACCOUNT, fetchImpl: mockFetch });
  const out = await runPromote(client, parsed);
  assert.equal(out.ok, true);
  assert.equal(out.versionCode, 154);
  assert.equal(out.committedEditId, 'edit-promote-1');
  assert.deepEqual(trackBody.releases[0].versionCodes, ['154']);
});
