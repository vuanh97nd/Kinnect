import { test } from "node:test";
import assert from "node:assert/strict";
import { createHash, generateKeyPairSync, sign } from "node:crypto";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { createApp } from "../server.js";

function makeAppleJwt(privateKey, claims, kid = "internal-test-kid") {
  const encode = (obj) => Buffer.from(JSON.stringify(obj)).toString("base64url");
  const header = encode({ alg: "RS256", kid, typ: "JWT" });
  const payload = encode(claims);
  const sig = sign("RSA-SHA256", Buffer.from(`${header}.${payload}`), privateKey).toString("base64url");
  return `${header}.${payload}.${sig}`;
}

async function withApp(t, opts) {
  const app = createApp({ dbPath: ":memory:", ...opts });
  await new Promise((resolveListen) => app.server.listen(0, "127.0.0.1", resolveListen));
  const origin = `http://127.0.0.1:${app.server.address().port}`;
  t.after(async () => {
    app.wss.close();
    app.server.closeAllConnections();
    await new Promise((r) => app.server.close(r));
    app.social.close();
  });
  async function req(path, { method = "GET", body, cookie = "", redirect = "manual" } = {}) {
    const headers = {};
    if (body !== undefined) headers["Content-Type"] = "application/json";
    if (cookie) headers.Cookie = cookie;
    const res = await fetch(origin + path, {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
      redirect,
    });
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch { }
    const setCookie = res.headers.get("set-cookie") || "";
    const sessionCookie = setCookie.split(";")[0] || "";
    return { status: res.status, headers: res.headers, text, json, cookie: sessionCookie };
  }
  return { app, origin, req };
}

test("internalTesting mode blocks public registration, OAuth signup, public APK download, news RSS, and live billing/payouts", async (t) => {
  const { publicKey, privateKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const prevPayoutEnv = process.env.KINNECT_PAYOUT_ENABLED;
  process.env.KINNECT_PAYOUT_ENABLED = "true";
  t.after(() => {
    if (prevPayoutEnv === undefined) delete process.env.KINNECT_PAYOUT_ENABLED;
    else process.env.KINNECT_PAYOUT_ENABLED = prevPayoutEnv;
  });

  const { app, req } = await withApp(t, {
    internalTesting: true,
    inviteCode: "kinnect-internal-2026",
    payoutEnabled: true,
    storeEnv: {
      PLAY_STORE_ENABLED: "true",
      PLAY_SERVICE_ACCOUNT_FILE: "dummy.json",
      PLAY_PURCHASE_TOKEN_KEY: "a".repeat(64),
      APPLE_STORE_ENABLED: "true",
    },
    appleKeyResolver: async () => publicKey,
    apkDirectory: null,
    fetchImpl: async () => new Response(JSON.stringify({ tag_name: "v1.0.0", draft: false, assets: [] }), { status: 200 }),
  });

  // 1. /health reports internalTesting: true
  const health = await req("/health");
  assert.equal(health.status, 200);
  assert.equal(health.json.internalTesting, true);

  // 2. Public registration without or with wrong inviteCode is blocked (403)
  const blockedReg = await req("/api/register", {
    method: "POST",
    body: { username: "public_user", password: "password123", name: "Public", agree18: true, acceptPrivacyNotice: true },
  });
  assert.equal(blockedReg.status, 403);

  const wrongInvite = await req("/api/register", {
    method: "POST",
    body: { username: "public_user", password: "password123", name: "Public", agree18: true, inviteCode: "wrong-code-123" },
  });
  assert.equal(wrongInvite.status, 403);

  // 3. First-time Apple OAuth signup without inviteCode is blocked (403)
  const nonce = "nonce-internal-test-1234";
  const appleToken = makeAppleJwt(privateKey, {
    iss: "https://appleid.apple.com",
    aud: "app.kinnect.live",
    exp: Math.floor(Date.now() / 1000) + 300,
    sub: "apple-sub-internal-1",
    nonce: createHash("sha256").update(nonce).digest("hex"),
    jti: "jti-internal-1",
  });
  const blockedApple = await req("/api/auth/apple", {
    method: "POST",
    body: { identityToken: appleToken, nonce, agree18: true },
  });
  assert.equal(blockedApple.status, 403);

  // 4. Invited internal tester can register and existing account can log in
  const invitedReg = await req("/api/register", {
    method: "POST",
    body: { username: "tester_one", password: "password123", name: "Tester One", agree18: true, acceptPrivacyNotice: true, inviteCode: "kinnect-internal-2026" },
  });
  assert.equal(invitedReg.status, 200);
  const testerCookie = invitedReg.cookie;

  const loginRes = await req("/api/login", {
    method: "POST",
    body: { username: "tester_one", password: "password123" },
  });
  assert.equal(loginRes.status, 200);

  // 5. Public /download/android is blocked for guests and non-admin testers (404), allowed for admin
  assert.equal((await req("/download/android")).status, 404);
  assert.equal((await req("/download/android", { cookie: testerCookie })).status, 404);
  app.social.db.prepare("UPDATE users SET role='admin' WHERE username='tester_one'").run();
  app.social.invalidateAuth(invitedReg.json.user.id);
  const adminDl = await req("/download/android", { cookie: testerCookie });
  assert.equal(adminDl.status, 302);

  // 6. Billing and payouts are force-disabled even when env/options try to enable them
  const wallet = await req("/api/wallet", { cookie: testerCookie });
  assert.equal(wallet.status, 200);
  assert.equal(wallet.json.topUpEnabled, false);
  assert.equal(wallet.json.payoutEnabled, false);

  const store = await req("/api/store", { cookie: testerCookie });
  assert.equal(store.status, 200);
  assert.equal(store.json.billingReady, false);
  assert.equal(store.json.appleBillingReady, false);

  const wd = await req("/api/wallet/withdraw", {
    method: "POST",
    cookie: testerCookie,
    body: { amountVnd: 100000, bankName: "VCB", accountNumber: "1234567890", accountHolder: "TESTER" },
  });
  assert.equal(wd.status, 503);

  // 7. RSS news aggregator endpoint is disabled (404)
  const newsRes = await req("/api/news", { cookie: testerCookie });
  assert.equal(newsRes.status, 404);
});

test("internalTesting without inviteCode closes self-registration completely", async (t) => {
  const { req } = await withApp(t, { internalTesting: true, inviteCode: "" });
  const res = await req("/api/register", {
    method: "POST",
    body: { username: "nobody_allowed", password: "password123", name: "No One", agree18: true, inviteCode: "" },
  });
  assert.equal(res.status, 403);
});

test("shared music library contains no unlicensed TikTok remix files", () => {
  const musicDir = resolve("music");
  if (existsSync(musicDir)) {
    const files = readdirSync(musicDir);
    assert.equal(files.some((f) => /^tiktok-/i.test(f)), false, "Unlicensed tiktok-* audio files must not remain in music/");
    const creditsPath = resolve(musicDir, "credits.json");
    if (existsSync(creditsPath)) {
      const credits = JSON.parse(readFileSync(creditsPath, "utf8"));
      for (const [name, meta] of Object.entries(credits)) {
        assert.doesNotMatch(name, /^tiktok-/i);
        assert.doesNotMatch(String(meta?.source || ""), /tiktok\.com/i);
        assert.ok(String(meta?.license || "").trim().length > 0, `Track ${name} must declare a license`);
      }
    }
  }
});
