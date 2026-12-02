import { test } from "node:test";
import assert from "node:assert/strict";
import { mountGarden } from "../public/v2-gardens.js";
import { openGardenGame } from "../public/v2-games.js";

const flush = () => new Promise(resolve => setImmediate(resolve));
const reply = (data, status = 200) => ({
  ok: status >= 200 && status < 300, status, json: async () => data,
});
const state = (gameId, version, extra = {}) => ({
  gameId, version, serverNowMs: 10_000,
  inventory: [{ itemId: "seed:radish", quantity: 1 }],
  slots: [{ slotId: 1, job: null }],
  ...extra,
});

function browser(handler) {
  const host = new EventTarget();
  const links = [];
  const requests = [];
  const socket = new EventTarget();
  const countdown = { dataset: { countdown: "1" }, textContent: "" };
  const harvest = { dataset: { key: "1" }, disabled: true };
  const select = { dataset: { seeds: "1" }, value: "radish" };
  let monotonic = 15;
  let sequence = 0;
  host.ownerDocument = {
    getElementById: id => links.find(link => link.id === id),
    createElement: () => new EventTarget(),
    head: { appendChild: link => links.push(link) },
  };
  host.contains = () => true;
  host.querySelectorAll = selector => ({
    "[data-seeds]": [select],
    "[data-countdown]": [countdown],
    '[data-garden="harvest"]': [harvest],
  })[selector] ?? [];
  const options = {
    me: { id: "self" }, socket,
    now: () => monotonic,
    newRequestId: () => `request-${++sequence}`,
    async fetch(path, opts) {
      const call = { path, method: opts.method ?? "GET", payload: opts.body && JSON.parse(opts.body), signal: opts.signal };
      requests.push(call);
      return handler(call);
    },
  };
  return {
    host, links, requests, options, countdown, harvest, select,
    advance: ms => { monotonic += ms; },
    emit: data => socket.dispatchEvent(new MessageEvent("message", { data: JSON.stringify(data) })),
    async click(command, key = "") {
      const event = new Event("click");
      const target = { dataset: { garden: command, key } };
      Object.defineProperty(event, "target", { value: { closest: () => target } });
      host.dispatchEvent(event);
      await flush();
    },
  };
}

test("hook loads styles only for garden games and disposes with the host signal", async () => {
  const ui = browser(({ path }) => reply(path === "/api/friends" ? { users: [] } : state("farm", 0)));
  assert.equal(await openGardenGame(ui.host, "caro", ui.options), undefined);
  assert.equal(ui.links.length, 0);
  assert.equal(ui.requests.length, 0);
  const parent = new AbortController();
  const dispose = await openGardenGame(ui.host, "farm", { ...ui.options, signal: parent.signal });
  try {
    await flush();
    assert.equal(ui.links[0].href, "/v2-gardens.css");
    assert.match(ui.host.innerHTML, /Nông Trại/);
    assert.match(ui.host.innerHTML, /Gieo hạt/);
    assert.match(ui.host.innerHTML, /Hạt giống.+Nông sản.+Vàng trong game/s);
    assert.doesNotMatch(ui.host.innerHTML, /2D|ví|Xu nạp|tiền thật/i);
    parent.abort();
    assert.equal(ui.host.innerHTML, "");
    assert.ok(ui.requests.every(call => call.signal.aborted));
  } finally {
    dispose();
  }
});

test("plant, water and harvest use the REST payload and countdown follows the monotonic clock", async () => {
  let version = 0;
  const ui = browser(({ path, payload }) => {
    if (path === "/api/friends") return reply({ users: [] });
    if (!payload) return reply(state("farm", version));
    version++;
    if (payload.action === "harvest") return reply(state("farm", version, { serverNowMs: 12_000 }));
    return reply(state("farm", version, {
      slots: [{ slotId: 1, job: {
        jobId: "job", cropId: "radish", readyAtMs: 12_000,
        wateredAtMs: payload.action === "water" ? 10_000 : null,
      } }],
    }));
  });
  const dispose = mountGarden(ui.host, "farm", ui.options);
  try {
    await flush();
    await ui.click("plant", "1");
    assert.match(ui.host.innerHTML, /0:02/);
    assert.match(ui.host.innerHTML, /Cần tưới nước/);
    await ui.click("water", "1");
    assert.match(ui.host.innerHTML, /Đã tưới/);
    ui.advance(2_000);
    await new Promise(resolve => setTimeout(resolve, 310));
    assert.equal(ui.countdown.textContent, "Đã chín");
    assert.equal(ui.harvest.disabled, false);
    await ui.click("harvest", "1");
    assert.match(ui.host.innerHTML, /Đang trống/);
    const writes = ui.requests.filter(call => call.method === "POST");
    assert.ok(writes.every(call => call.path === "/api/games/gardens/farm/actions"));
    assert.deepEqual(writes.map(call => call.payload), [
      { action: "plant", slotId: 1, cropId: "radish", requestId: "request-1" },
      { action: "water", slotId: 1, jobId: "job", requestId: "request-2" },
      { action: "harvest", slotId: 1, jobId: "job", requestId: "request-3" },
    ]);
  } finally {
    dispose();
  }
});

test("a failed write retries the identical command and requestId", async () => {
  let attempts = 0;
  const ui = browser(({ path, payload }) => {
    if (path === "/api/friends") return reply({ users: [] });
    if (!payload) return reply(state("farm", 0));
    if (++attempts === 1) throw new TypeError("Mất kết nối");
    return reply(state("farm", 1));
  });
  const dispose = mountGarden(ui.host, "farm", ui.options);
  try {
    await flush();
    await ui.click("plant", "1");
    assert.match(ui.host.innerHTML, /Thử lại thao tác/);
    await ui.click("retry");
    const writes = ui.requests.filter(call => call.method === "POST");
    assert.equal(writes.length, 2);
    assert.deepEqual(writes[0].payload, writes[1].payload);
    assert.match(ui.host.innerHTML, /Đã cập nhật khu vườn/);
  } finally {
    dispose();
  }
});

test("WebSocket refreshes newer revisions and rejects a stale in-flight snapshot", async () => {
  let reads = 0;
  let finishInitial;
  const initial = new Promise(resolve => { finishInitial = resolve; });
  const ui = browser(({ path }) => {
    if (path === "/api/friends") return reply({ users: [] });
    if (++reads === 1) return initial;
    return reply(state("farm", 3, { slots: [{ slotId: 3, job: null }] }));
  });
  const dispose = mountGarden(ui.host, "farm", ui.options);
  try {
    ui.emit({ type: "garden-updated", gameId: "farm", revision: 3 });
    ui.emit({ type: "garden-updated", gameId: "farm", revision: 3 });
    ui.emit({ type: "garden-updated", gameId: "sky-garden", revision: 9 });
    finishInitial(reply(state("farm", 2)));
    await flush();
    assert.equal(reads, 2);
    assert.match(ui.host.innerHTML, /Ô đất 3/);
    assert.doesNotMatch(ui.host.innerHTML, /Ô đất 1/);
    ui.emit({ type: "garden-updated", gameId: "farm", version: 3 });
    ui.emit({ type: "garden-updated", gameId: "farm", version: 1 });
    await flush();
    assert.equal(reads, 2);
    dispose();
    ui.emit({ type: "garden-updated", gameId: "farm", version: 4 });
    assert.equal(reads, 2);
  } finally {
    dispose();
  }
});

test("farm visits use preview and visit routes, and available help stays scoped to the friend", async () => {
  const friend = state("farm", 2, { userId: "friend-1", slots: [{
    slotId: 1, canWater: true, canHarvest: true, job: { jobId: "friend-job", cropId: "radish", readyAtMs: 9_000 },
  }] });
  const ui = browser(({ path, payload }) => {
    if (path === "/api/friends") return reply({ users: [{ id: "friend-1", name: "<img src=x>" }] });
    if (path.includes("/friends/")) return reply(friend);
    if (payload) return reply(friend);
    return reply(state("farm", 1, { orders: [{
      orderId: "order-1", name: "Quán ăn", items: [{ cropId: "radish", quantity: 2 }], rewardGold: 10,
    }] }));
  });
  const dispose = mountGarden(ui.host, "farm", ui.options);
  try {
    await flush();
    assert.match(ui.host.innerHTML, /Đơn hàng NPC.+Quán ăn.+Củ cải × 2/s);
    assert.match(ui.host.innerHTML, /&lt;img src=x&gt;/);
    assert.doesNotMatch(ui.host.innerHTML, /<img/);
    await ui.click("visit", "friend-1");
    const route = "/api/games/gardens/farm/friends/friend-1";
    assert.ok(ui.requests.some(call => call.path === route && call.method === "GET"));
    assert.ok(ui.requests.some(call => call.path === route + "/visit" && call.method === "POST"));
    assert.match(ui.host.innerHTML, /Tưới hộ.+Thu hoạch hộ/s);
    await ui.click("friend-water", "1");
    assert.deepEqual(ui.requests.find(call => call.path.endsWith("/actions")).payload, {
      action: "water", slotId: 1, jobId: "friend-job", targetUserId: "friend-1", requestId: "request-1",
    });
    await ui.click("home");
    assert.match(ui.host.innerHTML, /Vườn của bạn/);
  } finally {
    dispose();
  }
});

test("sky garden displays ordered tiers, pot details and weekly friend scores", async () => {
  const sky = state("sky-garden", 1, { slots: [
    { slotId: 2, tier: 2, pot: { qualityLabel: "Hiếm", effectLabel: "Tăng tốc lớn", canUpgrade: true } },
    { slotId: 1, tier: 1, job: { jobId: "m1", cropId: "cloudberry", readyAtMs: 30_000, hasBug: true } },
  ] });
  const ui = browser(({ path }) => {
    if (path === "/api/friends") return reply({ users: [] });
    if (path.endsWith("leaderboard?scope=friends")) {
      return reply({ serverNowMs: 10_000, entries: [{ rank: 1, userId: "self", score: 7 }] });
    }
    return reply(sky);
  });
  const dispose = mountGarden(ui.host, "sky-garden", ui.options);
  try {
    await flush();
    assert.match(ui.host.innerHTML, /Tầng mây 1.+Tầng mây 2/s);
    assert.match(ui.host.innerHTML, /Phẩm chất.+Hiếm.+Hiệu ứng.+Tăng tốc lớn/s);
    assert.match(ui.host.innerHTML, /Bắt bọ.+Nâng cấp chậu/s);
    assert.match(ui.host.innerHTML, /Xếp hạng tuần · Bạn bè.+7 điểm/s);
    await ui.click("catch-bug", "1");
    await ui.click("upgrade-pot", "2");
    assert.deepEqual(ui.requests.filter(call => call.method === "POST").map(call => call.payload), [
      { action: "catch-bug", slotId: 1, jobId: "m1", requestId: "request-1" },
      { action: "upgrade-pot", slotId: 2, requestId: "request-2" },
    ]);
  } finally {
    dispose();
  }
});
