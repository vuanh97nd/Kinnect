import { test } from "node:test";
import assert from "node:assert/strict";
import { once } from "node:events";
import { readFile, readdir } from "node:fs/promises";
import { mountGarden } from "../public/v2-gardens.js";
import { openGardenGame } from "../public/v2-games.js";
import { gardenAssetPath } from "../cloud-gateway/public-router.js";
import gateway from "../cloud-gateway/worker.js";
import { createApp } from "../server.js";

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
  const growth = { dataset: { growth: "1" }, className: "" };
  const harvest = { dataset: { key: "1" }, disabled: true };
  const select = { dataset: { seeds: "1" }, value: "radish" };
  const stationTimers = [];
  const stationButtons = [];
  const privacy = [];
  const social = new Map();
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
    "[data-growth]": [growth],
    "[data-station-countdown]": stationTimers,
    '[data-garden="collect_animal"], [data-garden="collect_craft"]': stationButtons,
    "[data-privacy]": privacy,
    '[data-garden="harvest"]': [harvest],
  })[selector] ?? [];
  host.querySelector = selector => {
    const name = /data-social="([^"]+)"/.exec(selector)?.[1];
    return social.has(name) ? { value: social.get(name) } : null;
  };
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
    host, links, requests, options, countdown, growth, harvest, select, stationTimers, stationButtons, privacy, social,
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
    assert.match(ui.host.innerHTML, /garden-stage.+garden-barn.+garden-kitchen.+garden-growth-empty/s);
    assert.match(ui.host.innerHTML, /Hạt giống.+Nông sản.+Vàng trong game/s);
    assert.doesNotMatch(ui.host.innerHTML, new RegExp("2" + "D|ví|Xu nạp|tiền thật", "i"));
    assert.doesNotMatch(ui.host.innerHTML, /\sstyle\s*=|<style\b/i);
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
        jobId: "job", cropId: "radish", plantedAtMs: 10_000, readyAtMs: 12_000,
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
    assert.match(ui.host.innerHTML, /garden-growth-seed.+data-growth="1".+garden-crop-radish/s);
    assert.doesNotMatch(ui.host.innerHTML, /garden-water/);
    await ui.click("water", "1");
    assert.match(ui.host.innerHTML, /Đã tưới/);
    assert.match(ui.host.innerHTML, /garden-water/);
    ui.advance(700);
    await new Promise(resolve => setTimeout(resolve, 310));
    assert.equal(ui.growth.className, "garden-growth garden-growth-sprout");
    ui.advance(700);
    await new Promise(resolve => setTimeout(resolve, 310));
    assert.equal(ui.growth.className, "garden-growth garden-growth-leaf");
    ui.advance(600);
    await new Promise(resolve => setTimeout(resolve, 310));
    assert.equal(ui.growth.className, "garden-growth garden-growth-ripe");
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
    if (path === "/api/groups") return reply({ groups: [] });
    if (path.endsWith("/leaderboard?scope=friends")) return reply({ serverNowMs: 10_000, entries: [] });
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

test("farm visits and watering use the friend contract and refresh the daily allowance", async () => {
  let watered = false;
  const friend = () => state("farm", watered ? 3 : 2, {
    userId: "friend-1", allowFriendHelpHarvest: true, slots: [{
      slotId: 1, job: { jobId: "friend-job", cropId: "radish", readyAtMs: 9_000, wateredAtMs: watered ? 8_000 : null },
    }],
  });
  const ui = browser(({ path, payload }) => {
    if (path === "/api/friends") return reply({ users: [{ id: "friend-1", name: "<img src=x>" }] });
    if (path.includes("/friends/")) return reply(friend());
    if (path.endsWith("/actions") && payload) watered = true;
    return reply(state("farm", watered ? 2 : 1, {
      assistance: { points: watered ? 1 : 0, todayPoints: watered ? 4 : 3, dailyLimit: 5 }, orders: [{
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
    const visit = ui.requests.find(call => call.path === route + "/visit" && call.method === "POST");
    assert.deepEqual(visit.payload, {});
    assert.match(ui.host.innerHTML, /Tưới hộ/);
    assert.match(ui.host.innerHTML, /2\/5 \(UTC\)/);
    await ui.click("water_friend", "1");
    assert.ok(ui.requests.some(call => call.path === route && call.method === "GET"));
    assert.match(ui.host.innerHTML, /1\/5 \(UTC\)/);
    assert.match(ui.host.innerHTML, /data-garden="harvest_friend" data-key="1" disabled/);
    assert.deepEqual(ui.requests.find(call => call.path.endsWith("/actions")).payload, {
      action: "water_friend", slotId: 1, jobId: "friend-job", targetUserId: "friend-1", requestId: "request-1",
    });
    await ui.click("home");
    assert.match(ui.host.innerHTML, /Vườn của bạn/);
  } finally {
    dispose();
  }
});

function assertGardenButton(ui, action, key, disabled) {
  const tag = ui.host.innerHTML.match(
    new RegExp(`<button[^>]+data-garden="${action}" data-key="${key}"[^>]*>`)
  )?.[0];
  assert.ok(tag, `${action}:${key}`);
  assert.equal(/\sdisabled\b/.test(tag), disabled, `${action}:${key}`);
}

test("farm seed shop uses snapshot prices, disables unaffordable seeds and updates stock after purchase", async () => {
  const seedShop = [
    { cropId: "radish", name: "Củ cải", priceGold: 2 },
    { cropId: "carrot", name: "Cà rốt", priceGold: 3 },
    { cropId: "corn", name: "Bắp", priceGold: 4 },
  ];
  const ui = browser(({ payload }) => reply(state("farm", payload ? 2 : 1, {
    seedShop, inventory: payload ? [{ itemId: "seed:radish", quantity: 2 }]
      : [{ itemId: "seed:radish", quantity: 1 }, { itemId: "gold", quantity: 2 }],
  })));
  const dispose = mountGarden(ui.host, "farm", ui.options);
  try {
    await flush();
    assert.match(ui.host.innerHTML, /Cửa hàng hạt giống.+Củ cải<\/strong><p>2 vàng.+Cà rốt<\/strong><p>3 vàng.+Bắp<\/strong><p>4 vàng/s);
    assertGardenButton(ui, "buy_seed", "radish", false);
    assertGardenButton(ui, "buy_seed", "carrot", true);
    assertGardenButton(ui, "buy_seed", "corn", true);
    await ui.click("buy_seed", "radish");
    assertGardenButton(ui, "buy_seed", "radish", true);
    assert.match(ui.host.innerHTML, /Củ cải × 2/);
    assert.deepEqual(ui.requests.filter(call => call.method === "POST").map(call => call.payload), [
      { action: "buy_seed", cropId: "radish", quantity: 1, requestId: "request-1" },
    ]);
  } finally {
    dispose();
  }
});

test("farm stations consume snapshot ingredients and unlock collection at the server deadline", async () => {
  let version = 1;
  const stock = new Map([["crop:corn", 1], ["crop:radish", 1]]);
  const stations = {
    animal: { slotId: 101, inputs: [{ itemId: "crop:corn", quantity: 1 }], job: null },
    craft: { slotId: 102, inputs: [{ itemId: "crop:radish", quantity: 1 }, { itemId: "crop:carrot", quantity: 1 }], job: null },
  };
  const ui = browser(({ payload }) => {
    if (payload) {
      const station = payload.slotId === 101 ? stations.animal : stations.craft;
      if (payload.action === "feed_animal" || payload.action === "start_craft") {
        for (const { itemId, quantity } of station.inputs) stock.set(itemId, stock.get(itemId) - quantity);
        station.job = { jobId: payload.requestId, readyAtMs: payload.slotId === 101 ? 12_000 : 11_000 };
      } else {
        station.job = null;
        stock.set(payload.slotId === 101 ? "animal:egg" : "product:vegetable_soup", 1);
      }
      version++;
    }
    return reply(state("farm", version, {
      stations: structuredClone(stations),
      inventory: Array.from(stock, ([itemId, quantity]) => ({ itemId, quantity })),
    }));
  });
  const dispose = mountGarden(ui.host, "farm", ui.options);
  try {
    await flush();
    assert.match(ui.host.innerHTML, /Chuồng gà.+Nguyên liệu: Bắp × 1.+Cho gà ăn/s);
    assert.match(ui.host.innerHTML, /Bếp nấu súp.+Nguyên liệu: Củ cải × 1, Cà rốt × 1.+Nấu súp/s);
    assertGardenButton(ui, "feed_animal", "animal", false);
    assertGardenButton(ui, "start_craft", "craft", true);
    stock.set("crop:carrot", 1);
    ui.emit({ type: "garden-updated", gameId: "farm", revision: ++version });
    await flush();
    assertGardenButton(ui, "start_craft", "craft", false);
    await ui.click("feed_animal", "animal");
    await ui.click("start_craft", "craft");
    assert.match(ui.host.innerHTML, /data-station-countdown="animal" role="timer">0:02<.+Thu trứng/s);
    assert.match(ui.host.innerHTML, /data-station-countdown="craft" role="timer">0:01<.+Lấy súp/s);
    assertGardenButton(ui, "collect_animal", "animal", true);
    assertGardenButton(ui, "collect_craft", "craft", true);

    const animalTimer = { dataset: { stationCountdown: "animal" } };
    const craftTimer = { dataset: { stationCountdown: "craft" } };
    const animalButton = { dataset: { key: "animal" }, disabled: true };
    const craftButton = { dataset: { key: "craft" }, disabled: true };
    ui.stationTimers.push(animalTimer, craftTimer);
    ui.stationButtons.push(animalButton, craftButton);
    ui.advance(1_000);
    await new Promise(resolve => setTimeout(resolve, 310));
    assert.equal(animalTimer.textContent, "0:01");
    assert.equal(animalButton.disabled, true);
    assert.equal(craftTimer.textContent, "Đã hoàn thành");
    assert.equal(craftButton.disabled, false);
    await ui.click("collect_craft", "craft");
    assertGardenButton(ui, "start_craft", "craft", true);

    ui.advance(1_000);
    await new Promise(resolve => setTimeout(resolve, 310));
    assert.equal(animalTimer.textContent, "Đã hoàn thành");
    assert.equal(animalButton.disabled, false);
    await ui.click("collect_animal", "animal");
    assertGardenButton(ui, "feed_animal", "animal", true);
    assert.match(ui.host.innerHTML, /Sản phẩm.+Súp rau củ × 1, Trứng × 1/s);
    assert.deepEqual(ui.requests.filter(call => call.method === "POST").map(call => call.payload), [
      { action: "feed_animal", slotId: 101, requestId: "request-1" },
      { action: "start_craft", slotId: 102, requestId: "request-2" },
      { action: "collect_craft", slotId: 102, jobId: "request-2", requestId: "request-3" },
      { action: "collect_animal", slotId: 101, jobId: "request-1", requestId: "request-4" },
    ]);
  } finally {
    dispose();
  }
});

test("sky seed purchase and tier unlock follow gold and render the unlocked pots", async () => {
  let version = 1;
  let gold = 13;
  let bought = false;
  let unlocked = false;
  const ui = browser(({ payload }) => {
    if (payload?.action === "buy_seed") { bought = true; gold -= 2; version++; }
    if (payload?.action === "unlock_tier") { unlocked = true; gold -= 14; version++; }
    return reply(state("sky-garden", version, {
      seedShop: [{ cropId: "cloudberry", name: "Quả mây", priceGold: 2 }],
      slots: [{ slotId: 1, tier: 1, job: null }, { slotId: 2, tier: 1, job: null },
        ...(unlocked ? [{ slotId: 3, tier: 2, job: null }, { slotId: 4, tier: 2, job: null }] : [])],
      tiers: [{ tier: 1, unlocked: true, costGold: 0 }, { tier: 2, unlocked, costGold: 14 }],
      inventory: [{ itemId: "gold", quantity: gold }, { itemId: "seed:cloudberry", quantity: bought ? 2 : 1 }],
    }));
  });
  const dispose = mountGarden(ui.host, "sky-garden", ui.options);
  try {
    await flush();
    assert.match(ui.host.innerHTML, /Cửa hàng hạt giống.+Quả mây<\/strong><p>2 vàng.+Mở Tầng mây 2<\/h3>\s+<p>14 vàng/s);
    assertGardenButton(ui, "unlock_tier", "2", true);
    assertGardenButton(ui, "buy_seed", "cloudberry", false);
    await ui.click("buy_seed", "cloudberry");
    assert.match(ui.host.innerHTML, /Quả mây × 2/);
    gold = 14;
    ui.emit({ type: "garden-updated", gameId: "sky-garden", revision: ++version });
    await flush();
    assertGardenButton(ui, "unlock_tier", "2", false);
    await ui.click("unlock_tier", "2");
    assert.doesNotMatch(ui.host.innerHTML, /Mở Tầng mây 2/);
    assert.match(ui.host.innerHTML, /Tầng mây 2.+Chậu 3.+Chậu 4/s);
    assertGardenButton(ui, "buy_seed", "cloudberry", true);
    assert.deepEqual(ui.requests.filter(call => call.method === "POST").map(call => call.payload), [
      { action: "buy_seed", cropId: "cloudberry", quantity: 1, requestId: "request-1" },
      { action: "unlock_tier", tier: 2, requestId: "request-2" },
    ]);
  } finally {
    dispose();
  }
});

test("sky garden displays ordered tiers, pot details and weekly friend scores", async () => {
  const sky = state("sky-garden", 1, { slots: [
    { slotId: 2, tier: 2, pot: { quality: "ceramic", qualityLabel: "Hiếm", effectLabel: "Tăng tốc lớn", canUpgrade: true } },
    { slotId: 1, tier: 1, pot: { quality: "terracotta" }, job: {
      jobId: "m1", cropId: "cloudberry", startedAtMs: 0, readyAtMs: 30_000, hasBug: true,
    } },
    { slotId: 3, tier: 2, pot: { quality: "silver_cloud" }, job: {
      jobId: "m2", cropId: "cloudberry", startedAtMs: 0, readyAtMs: 9_000, wateredAtMs: 0,
    } },
  ] });
  const ui = browser(({ path }) => {
    if (path === "/api/friends") return reply({ users: [{ id: "by-name", name: "Tên danh bạ" }] });
    if (path.endsWith("leaderboard?scope=friends")) {
      return reply({ serverNowMs: 10_000, entries: [
        { rank: 1, userId: "self", name: "Vườn của Lan", score: 7 },
        { rank: 2, userId: "by-name", name: "<Vườn A>", username: "hidden-handle", score: 6 },
        { rank: 3, userId: "by-handle", name: "", username: "ten_nguoi_dung", score: 5, isMe: true },
        { rank: 4, userId: "by-id", score: 4 },
      ] });
    }
    return reply(sky);
  });
  const dispose = mountGarden(ui.host, "sky-garden", ui.options);
  try {
    await flush();
    assert.match(ui.host.innerHTML, /Tầng mây 1.+Tầng mây 2/s);
    assert.match(ui.host.innerHTML, /garden-pot-terracotta.+garden-growth-sprout.+garden-crop-cloudberry.+garden-bug/s);
    assert.match(ui.host.innerHTML, /garden-pot-ceramic.+garden-pot-silver.+garden-growth-ripe.+garden-water/s);
    assert.doesNotMatch(ui.host.innerHTML, /\sstyle\s*=|<style\b|\b2D\b/i);
    assert.match(ui.host.innerHTML, /Phẩm chất.+Hiếm.+Hiệu ứng.+Tăng tốc lớn/s);
    assert.match(ui.host.innerHTML, /Bắt bọ.+Nâng cấp chậu/s);
    assert.match(ui.host.innerHTML, /Xếp hạng tuần · Bạn bè.+Vườn của Lan<\/strong>\s+<span class="garden-rank-self">Bạn<\/span>.+7 điểm/s);
    assert.match(ui.host.innerHTML, /&lt;Vườn A&gt;<\/strong>\s+<span>6 điểm<\/span>/);
    assert.match(ui.host.innerHTML, /ten_nguoi_dung<\/strong>\s+<span class="garden-rank-self">Bạn<\/span>/);
    assert.match(ui.host.innerHTML, /<strong>by-id<\/strong>/);
    assert.doesNotMatch(ui.host.innerHTML, /hidden-handle/);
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

test("illustrations in the garden stylesheet are same-origin static SVGs", async t => {
  const css = await readFile(new URL("../public/v2-gardens.css", import.meta.url), "utf8");
  assert.match(css, /@media \(prefers-reduced-motion: reduce\)/);
  const assets = new Set(Array.from(css.matchAll(/url\("([^"]+)"\)/g), match => match[1]));
  const files = await readdir(new URL("../public/gardens-assets/", import.meta.url));
  assert.deepEqual(assets, new Set(files.map(file => "/gardens-assets/" + file)));
  const app = createApp();
  app.server.listen(0, "127.0.0.1");
  await once(app.server, "listening");
  t.after(async () => {
    const closed = new Promise(resolve => app.server.close(resolve));
    await new Promise(resolve => app.wss.close(resolve));
    await closed;
    app.social.close();
  });
  const origin = `http://127.0.0.1:${app.server.address().port}`;
  for (const asset of assets) {
    assert.match(asset, /^\/gardens-assets\/[a-z0-9-]+\.svg$/);
    assert.ok(gardenAssetPath(asset), asset);
    const [get, head] = await Promise.all([fetch(origin + asset), fetch(origin + asset, { method: "HEAD" })]);
    for (const response of [get, head]) {
      assert.equal(response.status, 200, asset);
      assert.equal(response.headers.get("Content-Type"), "image/svg+xml; charset=utf-8", asset);
    }
    assert.match(await get.text(), /^<svg\b[^>]*viewBox=/);
    assert.equal(await head.text(), "");
  }
  const localFetch = globalThis.fetch;
  t.mock.method(globalThis, "fetch", request => {
    assert.equal(new URL(request.url).origin, "https://legacy.example");
    assert.equal(request.headers.has("Cookie"), false);
    return localFetch(origin + new URL(request.url).pathname, { method: request.method });
  });
  const env = { PUBLIC_BASIC_API: "true", LEGACY_ORIGIN: "https://legacy.example" };
  for (const method of ["GET", "HEAD"]) {
    const request = new Request("https://garden.example/gardens-assets/sky-cloud.svg", {
      method, headers: { Cookie: "session=example" },
    });
    const response = await gateway.fetch(request, env);
    assert.equal(response.status, 200);
    assert.equal(response.headers.get("Content-Type"), "image/svg+xml; charset=utf-8");
    const body = await response.text();
    if (method === "HEAD") assert.equal(body, "");
    else assert.match(body, /^<svg\b/);
  }
});

test("social settings, direct and group invites, and completed milestones use their own payloads", async () => {
  const privacy = { allowFriendVisit: true, allowFriendHelpHarvest: true, gardenPushEnabled: false };
  let revision = 1;
  const ui = browser(({ path, payload }) => {
    if (path === "/api/friends") return reply({ users: [{ id: "friend", name: "Bạn" }] });
    if (path === "/api/groups") return reply({ groups: [{ id: "group", name: "<Nhóm>" }] });
    if (path.endsWith("/invite")) return reply({ messageId: "message", deepLink: "/games/farm?visit=self" }, 201);
    if (path.endsWith("/share")) return payload.milestoneId === "first_harvest"
      ? reply({ code: "GARDEN_MILESTONE_NOT_ACHIEVED", error: "Bạn chưa đạt mốc thành tích này." }, 403)
      : reply({ id: "post", milestoneId: payload.milestoneId }, 201);
    if (path.endsWith("/actions")) {
      revision++;
      privacy.allowFriendVisit = payload.allowFriendVisit;
      privacy.allowFriendHelpHarvest = payload.allowFriendHelpHarvest;
      privacy.gardenPushEnabled = payload.gardenPushEnabled;
    }
    return reply(state("farm", revision, {
      privacy: { ...privacy }, assistance: { points: 1, todayPoints: 1, dailyLimit: 5 },
      orders: [{ orderId: "market_radish", fulfilled: true }],
    }));
  });
  const dispose = mountGarden(ui.host, "farm", ui.options);
  try {
    await flush();
    assert.match(ui.host.innerHTML, /Nhận thông báo khu vườn/);
    const fields = [...ui.host.innerHTML.matchAll(/<(?:input|select)\b[^>]*>/g)].map(([tag]) => tag);
    assert.equal(fields.length, 7);
    for (const attribute of ["id", "name"]) {
      const values = fields.map(tag => new RegExp(`\\s${attribute}="([^"]+)"`).exec(tag)?.[1]);
      assert.ok(values.every(Boolean), attribute);
      assert.equal(new Set(values).size, fields.length, attribute);
    }
    assert.doesNotMatch(ui.host.innerHTML, /\sstyle\s*=|<style\b/i);
    assert.doesNotMatch(ui.host.innerHTML, new RegExp("\\b2" + "D\\b", "i"));
    assert.match(ui.host.innerHTML, /&lt;Nhóm&gt;/);
    assert.match(ui.host.innerHTML, /value="first_help"/);
    assert.match(ui.host.innerHTML, /value="first_order"/);
    assert.doesNotMatch(ui.host.innerHTML, /sky_tier_2/);
    ui.social.set("invite-user", "friend");
    ui.social.set("invite-group", "group");
    ui.social.set("share", "first_order");
    await ui.click("invite-user");
    assert.match(ui.host.innerHTML, /Đã gửi lời mời qua Chat/);
    await ui.click("invite-group");
    await ui.click("share");
    assert.match(ui.host.innerHTML, /Đã chia sẻ thành tích lên Feed/);
    ui.social.set("share", "first_harvest");
    await ui.click("share");
    assert.match(ui.host.innerHTML, /Bạn chưa đạt mốc thành tích này/);
    assert.doesNotMatch(ui.host.innerHTML, /Đã chia sẻ thành tích lên Feed/);
    for (const [field, checked] of Object.entries({
      allowFriendVisit: false, allowFriendHelpHarvest: false, gardenPushEnabled: true,
    })) ui.privacy.push({ dataset: { privacy: field }, checked });
    await ui.click("privacy");
    assert.match(ui.host.innerHTML, /Đã lưu quyền riêng tư vườn/);
    assert.match(ui.host.innerHTML, /data-garden="invite-user" data-key="" disabled/);
    assert.deepEqual(ui.requests.filter(call => call.method === "POST").map(({ path, payload }) =>
      [path.split("/").at(-1), payload]), [
      ["invite", { targetUserId: "friend" }],
      ["invite", { groupId: "group" }],
      ["share", { milestoneId: "first_order" }],
      ["share", { milestoneId: "first_harvest" }],
      ["actions", { action: "update_privacy", requestId: "request-1",
        allowFriendVisit: false, allowFriendHelpHarvest: false, gardenPushEnabled: true }],
    ]);
  } finally {
    dispose();
  }
});

test("a sky deep link supports catching bugs and harvesting for the owner until the cap", async () => {
  let helped = 0;
  const ui = browser(({ path, payload }) => {
    if (path === "/api/friends") return reply({ users: [] });
    if (path === "/api/groups") return reply({ groups: [] });
    if (path.includes("/friends/")) return reply(state("sky-garden", helped + 1, {
      userId: "pal", allowFriendHelpHarvest: true, slots: [
        { slotId: 1, job: { jobId: "buggy", cropId: "cloudberry", hasBug: !helped, readyAtMs: 12_000 } },
        { slotId: 2, job: helped === 2 ? null : {
          jobId: "ripe", cropId: "cloudberry", wateredAtMs: 8_000, readyAtMs: 9_000,
        } },
      ],
    }));
    if (path.endsWith("/actions")) helped++;
    return reply(state("sky-garden", helped + 1, {
      assistance: { points: helped, todayPoints: helped + 3, dailyCap: 5 },
      slots: [{ slotId: 3, tier: 2, job: null }],
      privacy: { allowFriendVisit: true, allowFriendHelpHarvest: true },
    }));
  });
  const previousLocation = globalThis.location;
  globalThis.location = new URL("https://kinnect.example/games/sky-garden?visit=pal");
  const dispose = await openGardenGame(ui.host, "sky-garden", ui.options);
  try {
    await flush();
    assert.match(ui.host.innerHTML, /Bắt bọ hộ/);
    assert.match(ui.host.innerHTML, /Thu hoạch hộ sẽ đưa nông sản vào kho của chủ vườn/);
    await ui.click("catch_bug_friend", "1");
    await ui.click("harvest_friend", "2");
    assert.match(ui.host.innerHTML, /Nông sản đã vào kho của chủ vườn/);
    assert.match(ui.host.innerHTML, /0\/5 \(UTC\)/);
    assert.match(ui.host.innerHTML, /data-garden="water_friend" data-key="1" disabled/);
    assert.deepEqual(ui.requests.filter(call => call.method === "POST").map(call => call.payload), [
      {},
      { action: "catch_bug_friend", slotId: 1, jobId: "buggy", targetUserId: "pal", requestId: "request-1" },
      { action: "harvest_friend", slotId: 2, jobId: "ripe", targetUserId: "pal", requestId: "request-2" },
    ]);
    await ui.click("home");
    assert.match(ui.host.innerHTML, /value="sky_tier_2"/);
    assert.doesNotMatch(ui.host.innerHTML, /data-privacy="gardenPushEnabled"/);
  } finally {
    dispose();
    if (previousLocation === undefined) delete globalThis.location;
    else globalThis.location = previousLocation;
  }
});

for (const status of [403, 404]) {
  test(`deep links show an actionable access error for ${status}`, async () => {
    const ui = browser(({ path }) => {
      if (path.includes("/friends/pal")) return reply({ error: "Unavailable" }, status);
      if (path === "/api/friends") return reply({ users: [] });
      if (path === "/api/groups") return reply({ groups: [] });
      return reply(state("farm", 1));
    });
    const dispose = mountGarden(ui.host, "farm", { ...ui.options, visit: "pal" });
    try {
      await flush();
      assert.match(ui.host.innerHTML, /role="alert".*kết bạn, chặn hoặc quyền ghé vườn/);
      assert.doesNotMatch(ui.host.innerHTML, /garden-slot/);
      await ui.click("home");
      assert.match(ui.host.innerHTML, /Vườn của bạn/);
    } finally {
      dispose();
    }
  });
}

test("friend harvest permission changes and access revocation remove stale controls", async () => {
  let status = 403;
  const ui = browser(({ path }) => {
    if (path === "/api/friends") return reply({ users: [] });
    if (path === "/api/groups") return reply({ groups: [] });
    if (path.endsWith("/actions")) return status === 403
      ? reply({ code: "GARDEN_FRIEND_HARVEST_DISABLED", error: "Chủ vườn đã tắt quyền thu hoạch hộ." }, 403)
      : reply({ code: "GARDEN_FRIEND_NOT_FOUND", error: "Unavailable" }, 404);
    if (path.includes("/friends/")) return reply(state("farm", 1, {
      userId: "pal", allowFriendHelpHarvest: true, slots: [
        { slotId: 1, job: { jobId: "ripe", cropId: "radish", wateredAtMs: 8_000, readyAtMs: 9_000 } },
        { slotId: 2, job: { jobId: "dry", cropId: "radish", readyAtMs: 12_000 } },
      ],
    }));
    return reply(state("farm", 1));
  });
  const dispose = mountGarden(ui.host, "farm", { ...ui.options, visit: "pal" });
  try {
    await flush();
    await ui.click("harvest_friend", "1");
    assert.match(ui.host.innerHTML, /Chủ vườn đã tắt quyền thu hoạch hộ/);
    assert.doesNotMatch(ui.host.innerHTML, /data-garden="harvest_friend"/);
    status = 404;
    await ui.click("water_friend", "2");
    assert.match(ui.host.innerHTML, /Không thể ghé vườn này/);
    assert.doesNotMatch(ui.host.innerHTML, /garden-slot/);
  } finally {
    dispose();
  }
});
