import { test } from "node:test";
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";

import {
  mount,
  unmount,
  reset,
  formatGameEvent,
  eventSignature,
  renderResultOverlay,
  __test,
} from "../public/v2-games.js";
import * as v2Plus from "../public/v2-plus.js";

const ROOT = resolve(import.meta.dirname, "..");

function makeFakeElement(tag = "div") {
  const listeners = new Map();
  const el = {
    tagName: tag.toUpperCase(),
    isConnected: true,
    innerHTML: "",
    id: "",
    children: [],
    style: {},
    dataset: {},
    scrollTop: 0,
    addEventListener(type, fn, opts) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(fn);
      if (opts?.signal) {
        opts.signal.addEventListener("abort", () => {
          listeners.get(type)?.delete(fn);
        }, { once: true });
      }
    },
    removeEventListener(type, fn) {
      listeners.get(type)?.delete(fn);
    },
    listenerCount(type) {
      return listeners.get(type)?.size || 0;
    },
    querySelector() {
      return null;
    },
    querySelectorAll() {
      return [];
    },
    append() {},
    contains() {
      return false;
    },
    matches() {
      return false;
    },
    closest() {
      return null;
    },
  };
  return el;
}

function withFakeBrowserEnv(fn) {
  const prevWindow = globalThis.window;
  const prevDocument = globalThis.document;
  const prevLocation = globalThis.location;
  const prevWebSocket = globalThis.WebSocket;
  const prevFetch = globalThis.fetch;

  const sockets = [];
  class FakeWebSocket {
    static CONNECTING = 0;
    static OPEN = 1;
    static CLOSING = 2;
    static CLOSED = 3;
    constructor(url) {
      this.url = url;
      this.readyState = FakeWebSocket.OPEN;
      this.sent = [];
      this.closed = false;
      this.onopen = null;
      this.onmessage = null;
      this.onclose = null;
      this.onerror = null;
      sockets.push(this);
    }
    send(payload) {
      this.sent.push(JSON.parse(payload));
    }
    close() {
      this.closed = true;
      this.readyState = FakeWebSocket.CLOSED;
    }
  }

  const head = { appendChild() {} };
  globalThis.window = globalThis;
  globalThis.location = { protocol: "http:", host: "127.0.0.1:3000", search: "" };
  globalThis.WebSocket = FakeWebSocket;
  globalThis.document = {
    head,
    getElementById() {
      return { id: "kn-games-css" };
    },
    createElement(tag) {
      return makeFakeElement(tag);
    },
    addEventListener() {},
  };
  globalThis.fetch = async () => ({
    ok: true,
    status: 200,
    async json() {
      return { games: [], entries: [], rooms: [] };
    },
  });

  const cleanup = () => {
    reset();
    globalThis.window = prevWindow;
    globalThis.document = prevDocument;
    globalThis.location = prevLocation;
    globalThis.WebSocket = prevWebSocket;
    globalThis.fetch = prevFetch;
  };

  try {
    const out = fn({ sockets, FakeWebSocket });
    if (out && typeof out.then === "function") {
      return out.finally(cleanup);
    }
    cleanup();
    return out;
  } catch (err) {
    cleanup();
    throw err;
  }
}

test("BUG-T1-001: formatGameEvent formats all Ludo, TLMB, Phom, resign, and string events without [object Object]", () => {
  const room = {
    seats: [
      { name: "Minh Anh", username: "minhanh" },
      { name: "Quốc Bảo", username: "quocbao" },
      { name: "Bot #3", isBot: true },
    ],
  };

  const events = [
    [{ kind: "resign", seat: 0 }, /Minh Anh.*xin thua/],
    // Ludo
    [{ kind: "roll", seat: 0, dice: 6 }, /Minh Anh.*đổ được 6/],
    [{ kind: "triple_six", seat: 1, dice: 6 }, /Quốc Bảo.*3 lần 6/],
    [{ kind: "no_move", seat: 0, dice: 2 }, /Minh Anh.*đổ 2.*không có nước đi/],
    [{ kind: "exit", seat: 0, token: 1, pos: 0 }, /Minh Anh.*ra quân ngựa #2/],
    [{ kind: "move", seat: 1, token: 0, from: 14, to: 18, pos: 18 }, /Quốc Bảo.*đi ngựa #1/],
    [{ kind: "home", seat: 0, token: 2, step: 4 }, /Minh Anh.*ngựa #3.*đích 4/],
    [{ kind: "kick", seat: 0, token: 0, victimSeat: 1, victimToken: 2, pos: 14 }, /Minh Anh.*đá ngựa.*Quốc Bảo/],
    // TLMB
    [{ kind: "pass", seat: 1 }, /Quốc Bảo.*bỏ lượt/],
    [{ kind: "play", seat: 0, cards: ["3S", "3C"], combo: { type: "pair" } }, /Minh Anh.*Đôi.*3♠ 3♣/],
    [{ kind: "chop", seat: 1, victimSeat: 0, cards: ["9S", "9C", "9D", "9H"], combo: { type: "quad" } }, /Quốc Bảo.*chặt.*Minh Anh.*9♠ 9♣ 9D?.*9♥|9♠ 9♣ 9♦ 9♥/],
    // Phom
    [{ kind: "draw", seat: 0 }, /Minh Anh.*bốc 1 lá/],
    [{ kind: "eat", seat: 1, fromSeat: 0, card: "KH" }, /Quốc Bảo.*ăn lá K♥.*Minh Anh/],
    [{ kind: "discard", seat: 0, card: "7D" }, /Minh Anh.*đánh 7♦/],
    [{ kind: "meld", seat: 0, melds: [["3S", "4S", "5S"]] }, /Minh Anh.*hạ 1 bộ Phỏm/],
    [{ kind: "meld", seat: 0, melds: [] }, /Minh Anh.*không có Phỏm/],
    [{ kind: "send", seat: 0, card: "6S", targetSeat: 1, meldIndex: 0 }, /Minh Anh.*gửi 6♠.*Quốc Bảo/],
    [{ kind: "finish_turn", seat: 1 }, /Quốc Bảo.*xong lượt hạ phỏm/],
    [{ kind: "u", seat: 0, winType: "u", denSeat: null }, /Minh Anh.*Ù Phỏm/],
    [{ kind: "u", seat: 0, winType: "u_tron", denSeat: null }, /Minh Anh.*Ù tròn/],
    [{ kind: "u", seat: 0, winType: "u_khan" }, /Minh Anh.*Ù khan/],
    [{ kind: "u", seat: 0, winType: "u_den", denSeat: 1 }, /Minh Anh.*Ù đền làng.*Quốc Bảo đền/],
    [{ kind: "finish", winnerSeat: 1, winType: "points" }, /Quốc Bảo.*thắng tính điểm/],
    [{ kind: "finish", winnerSeat: 0, winType: "mom_all" }, /Cả bàn cháy.*Minh Anh/],
    // String fallback
    ["Thông báo dạng chuỗi", /^Thông báo dạng chuỗi$/],
  ];

  for (const [ev, pattern] of events) {
    const out = formatGameEvent(room, ev);
    assert.ok(out.length > 0, `Expected non-empty output for ${JSON.stringify(ev)}`);
    assert.doesNotMatch(out, /\[object Object\]/);
    assert.match(out, pattern, `Unexpected output "${out}" for ${JSON.stringify(ev)}`);
  }

  assert.equal(formatGameEvent(room, null), "");
  assert.equal(eventSignature({ kind: "roll", seat: 0, dice: 4 }), eventSignature({ kind: "roll", seat: 0, dice: 4 }));
  assert.notEqual(eventSignature({ kind: "roll", seat: 0, dice: 4 }), eventSignature({ kind: "move", seat: 0, token: 0 }));
});

test("BUG-T1-001: handleWsMessage triggers ludoDiceRollTs only on roll/triple_six/no_move, not move or duplicate game-sync", () => {
  withFakeBrowserEnv(() => {
    const host = makeFakeElement("div");
    mount(host, { me: { id: "u1" }, toast() {}, go() {} });
    const st = __test.getState();

    // Initial waiting/roll state
    __test.handleWsMessage({
      type: "game-state",
      room: {
        code: "482910",
        gameId: "ludo",
        status: "playing",
        mySeat: 0,
        seats: [{ name: "A" }, { name: "B" }],
        state: { turn: 0, phase: "roll", dice: null, tokens: [[-1, -1, -1, -1], [-1, -1, -1, -1]], lastEvent: null },
      },
    });
    assert.equal(st.ludoDiceRollTs, 0);

    // Roll event -> triggers dice animation
    __test.handleWsMessage({
      type: "game-state",
      room: {
        code: "482910",
        gameId: "ludo",
        status: "playing",
        mySeat: 0,
        seats: [{ name: "A" }, { name: "B" }],
        state: { turn: 0, phase: "move", dice: 6, tokens: [[-1, -1, -1, -1], [-1, -1, -1, -1]], lastEvent: { kind: "roll", seat: 0, dice: 6 } },
      },
    });
    assert.ok(st.ludoDiceRollTs > 0);

    // Reset timestamp to 1111 and test duplicate cloned game-sync -> MUST NOT update
    st.ludoDiceRollTs = 1111;
    __test.handleWsMessage({
      type: "game-state",
      room: {
        code: "482910",
        gameId: "ludo",
        status: "playing",
        mySeat: 0,
        seats: [{ name: "A" }, { name: "B" }],
        state: { turn: 0, phase: "move", dice: 6, tokens: [[-1, -1, -1, -1], [-1, -1, -1, -1]], lastEvent: { kind: "roll", seat: 0, dice: 6 } },
      },
    });
    assert.equal(st.ludoDiceRollTs, 1111, "Duplicate game-sync object clone must not re-trigger ludoDiceRollTs");

    // Token move event while dice=6 stays in state -> MUST NOT update
    __test.handleWsMessage({
      type: "game-state",
      room: {
        code: "482910",
        gameId: "ludo",
        status: "playing",
        mySeat: 0,
        seats: [{ name: "A" }, { name: "B" }],
        state: { turn: 0, phase: "roll", dice: 6, tokens: [[0, -1, -1, -1], [-1, -1, -1, -1]], lastEvent: { kind: "exit", seat: 0, token: 0, pos: 0 } },
      },
    });
    assert.equal(st.ludoDiceRollTs, 1111, "Token exit/move must not re-trigger ludoDiceRollTs");

    // Triple six -> MUST trigger
    __test.handleWsMessage({
      type: "game-state",
      room: {
        code: "482910",
        gameId: "ludo",
        status: "playing",
        mySeat: 0,
        seats: [{ name: "A" }, { name: "B" }],
        state: { turn: 1, phase: "roll", dice: 6, tokens: [[0, -1, -1, -1], [-1, -1, -1, -1]], lastEvent: { kind: "triple_six", seat: 0, dice: 6 } },
      },
    });
    assert.notEqual(st.ludoDiceRollTs, 1111, "triple_six must trigger ludoDiceRollTs");
  });
});

test("BUG-T1-007: renderResultOverlay renders eloChanges and state.scores for integer seat rankings", () => {
  const html = renderResultOverlay({
    gameId: "phom",
    mySeat: 0,
    seats: [{ name: "An" }, { name: "Bình" }],
    state: { finished: true, winnerSeat: 0, scores: [8, 42] },
    result: {
      winnerSeats: [0],
      draw: false,
      rankings: [0, 1],
      summary: "An thắng ván Phỏm",
      eloChanges: {
        0: { userId: "u1", before: 1200, after: 1216, delta: 16 },
        1: { userId: "u2", before: 1200, after: 1184, delta: -16 },
      },
    },
  });

  assert.match(html, /#1 An/);
  assert.match(html, /8 điểm \(\+16 Elo\)/);
  assert.match(html, /#2 Bình/);
  assert.match(html, /42 điểm \(-16 Elo\)/);

  const objFallbackHtml = renderResultOverlay({
    gameId: "caro",
    mySeat: 0,
    seats: [{ name: "An" }, { name: "Bình" }],
    state: { finished: true },
    result: {
      winnerSeats: [0],
      rankings: [
        { seat: 0, name: "An", eloDelta: 12, score: 1 },
        { seat: 1, name: "Bình", eloDelta: -12, label: "Xin thua" },
      ],
    },
  });
  assert.match(objFallbackHtml, /1 điểm \(\+12 Elo\)/);
  assert.match(objFallbackHtml, /Xin thua \(-12 Elo\)/);
});

test("BUG-T1-008: botLevel uses 'normal', room code enforces /^\\d{4,6}$/, zero '2D' copy, and 4401 stops WS reconnects", () => {
  const gamesSrc = readFileSync(resolve(ROOT, "public/v2-games.js"), "utf8");
  const gamesCss = readFileSync(resolve(ROOT, "public/v2-games.css"), "utf8");
  assert.doesNotMatch(gamesSrc, /\bmedium\b/);
  assert.doesNotMatch(gamesSrc, /K9A4B2/);
  assert.doesNotMatch(gamesSrc, /\b2d\b/i);
  assert.doesNotMatch(gamesCss, /\b2d\b/i);
  assert.match(gamesSrc, /placeholder="VD: 482910"/);

  withFakeBrowserEnv(({ sockets }) => {
    const toasts = [];
    let authExpiredCount = 0;
    const host = makeFakeElement("div");
    mount(host, {
      me: { id: "u1" },
      toast: (m) => toasts.push(m),
      go() {},
      onAuthExpired: () => { authExpiredCount += 1; },
    });

    const st = __test.getState();
    assert.equal(st.setup.botLevel, "normal");

    // Reject non-numeric or short code
    st.modal = "code";
    st.codeInput = "ABC123";
    __test.handleAction("submit-code", "");
    assert.equal(st.modal, "code");
    assert.match(toasts[toasts.length - 1], /4–6 chữ số/);

    // Accept valid 6-digit numeric code
    st.codeInput = "482910";
    __test.handleAction("submit-code", "");
    assert.equal(st.modal, null);
    assert.deepEqual(sockets[0].sent.pop(), { type: "game-join", code: "482910" });

    // WS close 4401 blocks reconnect and subsequent wsSend
    const beforeCount = sockets.length;
    sockets[0].onclose({ code: 4401 });
    assert.equal(st.wsAuthFailed, true);
    assert.equal(st.wsReconnectTimer, 0);
    assert.equal(authExpiredCount, 1);

    __test.wsSend({ type: "game-quick", gameId: "caro", options: {} });
    assert.equal(sockets.length, beforeCount, "Must not open new WebSocket after 4401");
    assert.match(toasts[toasts.length - 1], /hết hạn/i);
  });
});

test("BUG-T1-006: mount/unmount/reset lifecycle cleans up listeners, sockets, timers, and state", () => {
  withFakeBrowserEnv(({ sockets }) => {
    const host = makeFakeElement("div");
    mount(host, { me: { id: "u1" }, toast() {}, go() {} });
    const st = __test.getState();

    assert.equal(st.mounted, true);
    assert.equal(sockets.length, 1);
    assert.ok(st.tickTimer !== 0);
    assert.equal(host.listenerCount("click"), 1);
    assert.equal(host.listenerCount("input"), 1);
    assert.equal(host.listenerCount("change"), 1);
    assert.equal(host.listenerCount("keydown"), 1);

    // Idempotent remount on same host + userId does not duplicate listeners or socket
    const prevHtml = host.innerHTML;
    mount(host, { me: { id: "u1" }, toast() {}, go() {} });
    assert.equal(sockets.length, 1);
    assert.equal(host.listenerCount("click"), 1);
    assert.equal(host.innerHTML, prevHtml);

    // Emote timer & room state are cleaned up on unmount()
    __test.handleWsMessage({ type: "game-emote", seat: 0, emote: "🔥" });
    assert.equal(st.emoteTimers.size, 1);
    st.room = { code: "123456", gameId: "caro", seats: [] };

    unmount();
    assert.equal(st.mounted, false);
    assert.equal(st.ws, null);
    assert.equal(sockets[0].closed, true);
    assert.equal(st.tickTimer, 0);
    assert.equal(st.emoteTimers.size, 0);
    assert.equal(st.sfxTimers.size, 0);
    assert.equal(st.room, null);
    assert.equal(host.listenerCount("click"), 0);
    assert.equal(host.listenerCount("input"), 0);
    assert.equal(host.listenerCount("change"), 0);
    assert.equal(host.listenerCount("keydown"), 0);

    // reset() clears user/session state and restores botLevel: "normal"
    st.invites = [{ code: "123456" }];
    st.setup.botLevel = "hard";
    reset();
    assert.equal(st.userId, "");
    assert.equal(st.invites.length, 0);
    assert.equal(st.setup.botLevel, "normal");
  });
});

test("BUG-T1-009 & BUG-T1-006: v2-plus.js extracted screens render cleanly and v2.js wires #kn-g lifecycle", () => {
  const v2Src = readFileSync(resolve(ROOT, "public/v2.js"), "utf8");
  assert.match(v2Src, /ensureGamesModule\(/);
  assert.match(v2Src, /games-retry/);
  assert.match(v2Src, /nextGames\.replaceWith\(oldGames\)/);
  assert.match(v2Src, /gamesModule\?\.unmount\?\.\(\)/);
  assert.match(v2Src, /gamesModule\?\.reset\?\.\(\)/);
  assert.match(v2Src, /onAuthExpired:/);

  const ctx = {
    s: {
      me: { id: "u1", name: "Minh Anh", username: "minhanh", hasPassword: true, dmMode: "everyone" },
      params: {},
      stories: [{ id: "st1", user_id: "u1", body: "Hello", created: Date.now(), author: { id: "u1", name: "Minh Anh", username: "minhanh" }, viewCount: 2 }],
      storyViewers: { id: "st1", viewers: [{ id: "u2", name: "Bạn", username: "ban" }] },
      editProfile: { name: "Minh Anh", bio: "Hi", city: "HN", birthDate: "", interests: "Game", lookingFor: "Kết bạn", occupation: "", school: "", custom: {}, visibility: {} },
    },
    community: { chat: { id: "g1", name: "Nhóm", isGroup: true, owner: "u1", members: [{ id: "u1", name: "Minh Anh", username: "minhanh" }] }, candidates: [] },
    profileExtras: { sessions: [{ id: "s1", label: "Chrome", current: true, expires: Date.now() + 86400000 }], blocks: [], album: { status: "owner", photos: [] }, privateRequests: [], email: "a@b.c", challenge: "" },
    storiesState: { text: "Tin mới", media: "", background: "purple", index: 0, stage: "choose" },
    identityChoices: { gender: ["Nam"], orientation: ["Đang tìm hiểu"], pronouns: ["Bạn"], relationshipRole: ["Độc thân"], lookingFor: ["Kết bạn"] },
    ic: (n) => `<i data-ic="${n}"></i>`,
    esc: (v) => String(v ?? ""),
    av: () => "<span>av</span>",
    btn: (t, _i, a) => `<button data-do="${a}">${t}</button>`,
    person: (u) => `<div>${u?.name || ""}</div>`,
    ago: () => "Vừa xong",
    loading: () => "<div>loading</div>",
    emptyState: (_i, t) => `<div>${t}</div>`,
    childHeading: (t) => `<h1>${t}</h1>`,
    pushEnv: () => ({ ios: false, standalone: false, android: false, safari: false, supported: true, perm: "default" }),
    pushOn: () => false,
    notificationPreferences: () => ({ enabled: false, messages: true, friends: true, posts: true }),
  };

  const prevLocalStorage = globalThis.localStorage;
  globalThis.localStorage = { getItem: () => "auto" };
  try {
    for (const fnName of [
      "renderSettingsScreen",
      "renderSecurityScreen",
      "renderPasswordScreen",
      "renderAppearanceScreen",
      "renderHelpScreen",
      "renderProfileEditorScreen",
      "renderPreviewProfileScreen",
      "renderEditProfileSheet",
      "renderNotificationSettingsScreen",
      "renderPrivateAlbumScreen",
      "renderBlockedScreen",
      "renderRecoveryEmailScreen",
      "renderDevicesScreen",
      "renderGroupDetailsScreen",
      "renderStoryEditorScreen",
      "renderStoryViewersSheet",
      "renderStoryViewerScreen",
    ]) {
      const html = v2Plus[fnName](ctx);
      assert.equal(typeof html, "string", `${fnName} must return string HTML`);
      assert.ok(html.length > 0, `${fnName} must return non-empty HTML`);
    }
  } finally {
    globalThis.localStorage = prevLocalStorage;
  }
});

test("BUG-T1-010b: orphan landing-pro.{css,js} files removed and website dist references valid assets", () => {
  for (const rel of [
    "website/src/landing-pro.css",
    "website/src/landing-pro.js",
    "website/dist/landing-pro.css",
    "website/dist/landing-pro.js",
  ]) {
    assert.equal(existsSync(resolve(ROOT, rel)), false, `Expected orphan file removed: ${rel}`);
  }
  assert.equal(existsSync(resolve(ROOT, "website/dist/index.html")), false, "Expected public homepage hidden");
  assert.equal(existsSync(resolve(ROOT, "website/dist/game.html")), false, "Expected public game page removed");
  const dist404 = readFileSync(resolve(ROOT, "website/dist/404.html"), "utf8");
  assert.match(dist404, /content="noindex, nofollow"/);
  assert.doesNotMatch(dist404, /Kinnect|play\.google\.com/i);
  const distPrivacy = readFileSync(resolve(ROOT, "website/dist/privacy.html"), "utf8");
  assert.match(distPrivacy, /\/style\.css\?v=/);
  assert.match(distPrivacy, /\/app\.js\?v=/);
  assert.match(distPrivacy, /content="noindex, nofollow"/);
  assert.doesNotMatch(distPrivacy, /landing-pro|play\.google\.com|01\/12|15\/12/);
});

test("T5-02: XSS payloads in name, username, avatar, summary, and emote are escaped in renderResultOverlay and mount()", () => {
  const payload = '<img src=x onerror=alert(1)>"\'';
  const assertNoUnescapedXss = (html, contextLabel) => {
    assert.match(html, /&lt;img src=x onerror=alert\(1\)&gt;&quot;&#39;/, `${contextLabel}: expected HTML-escaped payload`);
    const stripped = html
      .replace(/<span class="kg-av"><img src="[^"<>]*" alt=""><\/span>/g, "")
      .replace(/&lt;img src=x onerror=alert\(1\)&gt;&quot;&#39;/g, "");
    assert.doesNotMatch(stripped, /<img\b/i, `${contextLabel}: unescaped <img tag`);
    assert.doesNotMatch(stripped, /\bonerror\s*=/i, `${contextLabel}: unescaped onerror= attribute`);
    assert.doesNotMatch(stripped, /alert\(1\)/i, `${contextLabel}: unescaped alert(1) payload`);
  };

  // 1. renderResultOverlay escaping across summary, seat name/username, and object ranking name
  const overlayHtml = renderResultOverlay({
    gameId: "caro",
    mySeat: 0,
    seats: [
      { name: payload, username: payload, avatar: payload },
      { name: "Bob", username: payload },
    ],
    state: { finished: true, winnerSeat: 0 },
    result: {
      winnerSeats: [0],
      draw: false,
      rankings: [0, { seat: 1, name: payload, label: payload }],
      summary: payload,
      eloChanges: {
        0: { delta: 12 },
        1: { delta: -12 },
      },
    },
  });
  assertNoUnescapedXss(overlayHtml, "renderResultOverlay");

  // 2. Live mounted DOM escaping across seats (name, username, avatar), lastEvent, summary, and game-emote
  withFakeBrowserEnv(() => {
    const host = makeFakeElement("div");
    mount(host, { me: { id: "u1", name: payload, username: payload, avatar: payload }, toast() {}, go() {} });

    __test.handleWsMessage({
      type: "game-state",
      room: {
        code: "482910",
        gameId: "caro",
        status: "playing",
        mySeat: 0,
        seats: [
          { userId: "u1", name: payload, username: payload, avatar: payload, connected: true },
          { userId: "u2", name: "", username: payload, avatar: payload, connected: true },
        ],
        state: {
          size: 15,
          board: Array.from({ length: 15 }, () => Array(15).fill(0)),
          turn: 0,
          moveCount: 0,
          finished: false,
          lastEvent: { kind: "resign", seat: 1 },
        },
      },
    });
    assertNoUnescapedXss(host.innerHTML, "mount playing room");

    __test.handleWsMessage({
      type: "game-emote",
      seat: 0,
      name: payload,
      emote: payload,
    });
    assertNoUnescapedXss(host.innerHTML, "mount game-emote");

    __test.handleWsMessage({
      type: "game-state",
      room: {
        code: "482910",
        gameId: "caro",
        status: "finished",
        mySeat: 0,
        seats: [
          { userId: "u1", name: payload, username: payload, avatar: payload, connected: true },
          { userId: "u2", name: "", username: payload, avatar: payload, connected: true },
        ],
        state: {
          size: 15,
          board: Array.from({ length: 15 }, () => Array(15).fill(0)),
          turn: 0,
          moveCount: 1,
          finished: true,
          winnerSeat: 0,
        },
        result: {
          winnerSeats: [0],
          draw: false,
          rankings: [0, 1],
          summary: payload,
          eloChanges: { 0: { delta: 12 }, 1: { delta: -12 } },
        },
      },
    });
    assertNoUnescapedXss(host.innerHTML, "mount finished overlay");
  });
});
