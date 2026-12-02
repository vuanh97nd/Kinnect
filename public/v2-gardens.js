const games = {
  farm: { name: "Nông Trại", icon: "🌾" },
  "sky-garden": { name: "Khu Vườn Trên Mây", icon: "☁️" },
};
const crops = {
  radish: "Củ cải",
  carrot: "Cà rốt",
  corn: "Bắp",
  cloudberry: "Quả mây",
};
const potArt = { terracotta: "terracotta", ceramic: "ceramic", silver_cloud: "silver" };
const esc = value => String(value ?? "").replace(/[&<>"']/g, ch => ({
  "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;",
})[ch]);
const cropName = id => Object.hasOwn(crops, id) ? crops[id] : id;
const revisionOf = state => state?.revision ?? state?.version;
const validRevision = value => Number.isSafeInteger(value) && value >= 0;
const number = value => Number(value ?? 0).toLocaleString("vi-VN");

function loadStyles(document) {
  if (document.getElementById("kn-gardens-css")) return;
  const link = document.createElement("link");
  link.id = "kn-gardens-css";
  link.rel = "stylesheet";
  link.href = "/v2-gardens.css";
  link.addEventListener("error", () => link.remove(), { once: true });
  document.head.appendChild(link);
}

function snapshot(data, previous, now, minimum = 0) {
  const revision = revisionOf(data);
  if (!validRevision(revision) || revision < minimum || !Number.isFinite(data.serverNowMs) ||
      !Array.isArray(data.slots)) return previous;
  if (previous && (revision < revisionOf(previous.data) ||
      (revision === revisionOf(previous.data) && data.serverNowMs <= previous.data.serverNowMs))) return previous;
  const lastTime = previous ? serverTime(previous, now) : 0;
  return { data, clock: now, serverNowMs: Math.max(data.serverNowMs, lastTime) };
}

function serverTime(state, now) {
  return state.serverNowMs + Math.max(0, now - state.clock);
}

function countdown(readyAtMs, now, readyLabel = "Đã chín", waitingLabel = "Đang lớn") {
  if (!Number.isFinite(readyAtMs)) return waitingLabel;
  const seconds = Math.max(0, Math.ceil((readyAtMs - now) / 1000));
  if (!seconds) return readyLabel;
  const wholeMinutes = Math.floor(seconds / 60);
  const hours = Math.floor(wholeMinutes / 60);
  const minutes = hours ? wholeMinutes % 60 : wholeMinutes;
  const time = `${minutes}:${String(seconds % 60).padStart(2, "0")}`;
  return hours ? `${hours}:${time.padStart(5, "0")}` : time;
}

function growthStage(job, now) {
  if (!job) return "empty";
  if (job.readyAtMs <= now) return "ripe";
  const start = job.startedAtMs ?? job.plantedAtMs;
  if (!Number.isFinite(start) || !(job.readyAtMs > start)) return "seed";
  const progress = (now - start) / (job.readyAtMs - start);
  if (progress < 1 / 3) return "seed";
  return progress < 2 / 3 ? "sprout" : "leaf";
}

function button(label, command, key = "", disabled = false) {
  return `<button type="button" data-garden="${command}" data-key="${esc(key)}"${disabled ? " disabled" : ""}>${esc(label)}</button>`;
}

const privacyFields = [
  ["allowFriendVisit", "Cho phép bạn bè ghé vườn"],
  ["allowFriendHelpHarvest", "Cho phép bạn bè thu hoạch hộ"],
  ["gardenPushEnabled", "Nhận thông báo khu vườn"],
];
let gardenMountCount = 0;
const visitId = /^[A-Za-z0-9_-]{1,96}$/;
const inaccessible = status => status === 403 || status === 404;
const visitError = "Không thể ghé vườn này. Kiểm tra tình trạng kết bạn, chặn hoặc quyền ghé vườn.";
const harvestNotice = "Đã thu hoạch hộ. Nông sản đã vào kho của chủ vườn.";

function helpQuota(data) {
  const cap = data?.assistance?.dailyLimit ?? data?.assistance?.dailyCap;
  const used = data?.assistance?.todayPoints;
  if (!Number.isInteger(cap) || !Number.isInteger(used)) return null;
  return { cap, remaining: Math.max(0, cap - used) };
}

function renderSocial(data, people, groups, busy, formPrefix) {
  const privacy = privacyFields.filter(([field]) => typeof data.privacy?.[field] === "boolean");
  const milestones = [["first_harvest", "Vụ thu hoạch đầu tiên"]];
  if (data.assistance?.points > 0) milestones.push(["first_help", "Lần đầu giúp bạn bè"]);
  if (data.orders?.some(order => order.fulfilled)) milestones.push(["first_order", "Đơn hàng đầu tiên"]);
  if (data.gameId === "sky-garden" && data.slots.some(slot => slot.slotId === 3)) {
    milestones.push(["sky_tier_2", "Tầng mây thứ hai"]);
  }
  const options = entries => Array.from(entries, ([id, name]) =>
    `<option value="${esc(id)}">${esc(name)}</option>`).join("");
  const select = (label, key, entries) => `<label>${label}<select id="${formPrefix}-social-${key}" name="${formPrefix}-social-${key}" data-social="${key}"${busy ? " disabled" : ""}>
    ${options(entries)}</select></label>`;
  const invitesDisabled = busy || data.privacy?.allowFriendVisit === false;
  return `${privacy.length ? `<section class="garden-panel garden-social"><h3>Quyền riêng tư vườn</h3>
    ${privacy.map(([field, label]) => `<label><input type="checkbox" id="${formPrefix}-privacy-${field}" name="${formPrefix}-privacy-${field}" data-privacy="${field}"
      ${data.privacy[field] ? "checked" : ""}${busy ? " disabled" : ""}> ${label}</label>`).join("")}
    ${button("Lưu quyền riêng tư", "privacy", "", busy)}</section>` : ""}
    <section class="garden-panel garden-social"><h3>Mời ghé vườn qua Chat</h3>
      ${people.size ? select("Bạn bè", "invite-user", people) + button("Mời bạn", "invite-user", "", invitesDisabled) : ""}
      ${groups.size ? select("Nhóm Chat", "invite-group", groups) + button("Mời nhóm", "invite-group", "", invitesDisabled) : ""}
      ${!people.size && !groups.size ? "<p>Chưa có bạn bè hoặc nhóm để mời.</p>" : ""}
      ${data.privacy?.allowFriendVisit === false ? "<p>Bật quyền ghé vườn để gửi lời mời.</p>" : ""}</section>
    <section class="garden-panel garden-social"><h3>Thành tích</h3>
      ${select("Mốc thành tích", "share", milestones)}
      ${button("Chia sẻ lên Feed", "share", "", busy)}</section>`;
}

function stockQuantity(data, itemId) {
  return data.inventory?.find(item => item.itemId === itemId)?.quantity ?? 0;
}

function itemName(itemId) {
  if (itemId.startsWith("crop:")) return cropName(itemId.slice(5));
  if (itemId === "animal:egg") return "Trứng";
  if (itemId === "product:vegetable_soup") return "Súp rau củ";
  return itemId;
}

function renderSeedShop(data, busy) {
  if (!data.seedShop?.length) return "";
  const gold = stockQuantity(data, "gold");
  return `<section class="garden-panel"><h3>Cửa hàng hạt giống</h3>
    <ul class="garden-list">${data.seedShop.map(({ cropId, name, priceGold }) => `<li>
      <div><strong>${esc(name || cropName(cropId))}</strong><p>${number(priceGold)} vàng</p></div>
      ${button("Mua hạt", "buy_seed", cropId, busy || gold < priceGold)}</li>`).join("")}</ul></section>`;
}

function renderTierUnlock(data, busy) {
  const tier = data.tiers?.find(item => item.tier === 2);
  if (!tier || tier.unlocked || data.slots.some(slot => slotTier(slot) === 2)) return "";
  return `<section class="garden-panel"><h3>Mở Tầng mây 2</h3>
    <p>${number(tier.costGold)} vàng</p>
    ${button("Mở tầng", "unlock_tier", tier.tier, busy || stockQuantity(data, "gold") < tier.costGold)}</section>`;
}

function inventory(data) {
  const items = data.inventory ?? [];
  const products = items.filter(({ itemId, quantity }) =>
    quantity > 0 && (itemId.startsWith("animal:") || itemId.startsWith("product:")));
  const list = prefix => items.filter(item => item.itemId.startsWith(prefix) && item.quantity > 0)
    .map(item => `${esc(cropName(item.itemId.slice(prefix.length)))} × ${number(item.quantity)}`).join(", ") || "Trống";
  return `<section class="garden-panel"><h3>Kho đồ</h3><dl class="garden-inventory">
    <div><dt>Hạt giống</dt><dd>${list("seed:")}</dd></div>
    <div><dt>Nông sản</dt><dd>${list("crop:")}</dd></div>
    ${products.length ? `<div><dt>Sản phẩm</dt><dd>${products.map(({ itemId, quantity }) =>
      `${esc(itemName(itemId))} × ${number(quantity)}`).join(", ")}</dd></div>` : ""}
    <div><dt>Vàng trong game</dt><dd>${number(stockQuantity(data, "gold"))}</dd></div>
  </dl></section>`;
}

function renderOrders(orders, busy) {
  return `<section class="garden-panel"><h3>Đơn hàng NPC</h3>${orders?.length
    ? `<ul class="garden-list">${orders.map(order => `<li><div><strong>${esc(order.name || "Đơn hàng")}</strong>
        <p>${(order.items ?? []).map(item => `${esc(cropName(item.cropId))} × ${number(item.quantity)}`).join(", ")}
        · ${number(order.rewardGold)} vàng</p></div>
        ${button("Giao hàng", "fulfill-order", order.orderId, busy || !order.canFulfill)}</li>`).join("")}</ul>`
    : `<p>${orders ? "Chưa có đơn hàng." : "Đơn hàng chưa mở."}</p>`}</section>`;
}

function renderSlot(slot, { sky, friend, busy, seeds, now, quota, allowFriendHelpHarvest, helped, formPrefix }) {
  const { slotId, job, pot } = slot;
  const ready = job && countdown(job.readyAtMs, now);
  const crop = job && Object.hasOwn(crops, job.cropId) ? job.cropId : "generic";
  const material = Object.hasOwn(potArt, pot?.quality) ? potArt[pot.quality] : "terracotta";
  let controls = "";
  if (!job && !friend && seeds.length) {
    controls = `<div class="garden-plant"><label>Hạt giống
      <select id="${formPrefix}-seed-${esc(slotId)}" name="${formPrefix}-seed-${esc(slotId)}" data-seeds="${esc(slotId)}"${busy ? " disabled" : ""}>${seeds.map(seed =>
        `<option value="${esc(seed.cropId)}">${esc(cropName(seed.cropId))} × ${number(seed.quantity)}</option>`).join("")}</select>
      </label>${button(sky ? "Trồng" : "Gieo hạt", "plant", slotId, busy)}</div>`;
  } else if (job && friend) {
    const disabled = busy || quota?.remaining === 0 || helped?.has(job.jobId);
    if (job.wateredAtMs == null) controls += button("Tưới hộ", "water_friend", slotId, disabled);
    if (sky && job.hasBug) controls += button("Bắt bọ hộ", "catch_bug_friend", slotId, disabled);
    if (allowFriendHelpHarvest && job.wateredAtMs != null) {
      controls += button("Thu hoạch hộ", "harvest_friend", slotId, disabled || !(job.readyAtMs <= now));
    }
  } else if (job) {
    if (job.wateredAtMs == null) controls += button("Tưới nước", "water", slotId, busy);
    controls += button("Thu hoạch", "harvest", slotId, busy || !(job.readyAtMs <= now) || job.wateredAtMs == null);
    if (sky && job.hasBug) controls += button("Bắt bọ", "catch-bug", slotId, busy);
  }
  if (sky && !friend && pot?.canUpgrade) controls += button("Nâng cấp chậu", "upgrade-pot", slotId, busy);

  return `<article class="garden-slot">
    <div class="garden-plot" aria-hidden="true">
      <span class="garden-bed${sky ? ` garden-pot-${material}` : ""}"></span>
      <span class="garden-growth garden-growth-${growthStage(job, now)}" data-growth="${esc(slotId)}">
        <span class="garden-crop garden-crop-${crop}"></span>
        <span class="garden-sparkles"></span>
      </span>
      ${job?.wateredAtMs != null ? '<span class="garden-water"></span>' : ""}
      ${sky && job?.hasBug ? '<span class="garden-bug"></span>' : ""}
    </div>
    <header><div>
      <h4>${sky ? "Chậu" : "Ô đất"} ${esc(slotId)}</h4>
      <p>${job ? esc(cropName(job.cropId)) : "Đang trống"}</p></div>
    </header>
    ${sky ? `<dl class="garden-pot"><div><dt>Phẩm chất</dt><dd>${esc(pot?.qualityLabel ?? pot?.quality ?? "Chưa công bố")}</dd></div>
      <div><dt>Hiệu ứng</dt><dd>${esc(pot?.effectLabel ?? "Chưa công bố")}</dd></div></dl>` : ""}
    ${job ? `<p class="garden-progress"><span data-countdown="${esc(slotId)}">${ready}</span>
      <span>${job.hasBug && sky ? "Có bọ · " : ""}${job.wateredAtMs == null ? "Cần tưới nước" : "Đã tưới"}</span></p>` : ""}
    ${!job && !friend && !seeds.length ? "<p>Kho đã hết hạt giống.</p>" : ""}
    ${controls ? `<div class="garden-controls">${controls}</div>` : ""}
  </article>`;
}

const farmStationControls = {
  animal: { name: "Chuồng gà", art: "barn", icon: "egg", start: "feed_animal", startLabel: "Cho gà ăn",
    collect: "collect_animal", collectLabel: "Thu trứng" },
  craft: { name: "Bếp nấu súp", art: "kitchen", icon: "soup", start: "start_craft", startLabel: "Nấu súp",
    collect: "collect_craft", collectLabel: "Lấy súp" },
};

const stationCountdown = (job, now) => countdown(job?.readyAtMs, now, "Đã hoàn thành", "Đang chờ");

function renderStation(kind, data, context) {
  const controls = farmStationControls[kind];
  const station = context.friend ? null : data.stations?.[kind];
  const job = station?.job;
  const inputs = station?.inputs ?? [];
  const hasInputs = inputs.every(({ itemId, quantity }) => stockQuantity(data, itemId) >= quantity);
  return `<div class="garden-station"><span class="garden-building garden-${controls.art}" aria-hidden="true"></span>
    <h3 class="garden-station-label"><span class="garden-${controls.icon}" aria-hidden="true"></span>${controls.name}</h3>
    ${station ? `<div class="garden-station-controls">
      <p>Nguyên liệu: ${inputs.map(({ itemId, quantity }) => `${esc(itemName(itemId))} × ${number(quantity)}`).join(", ")}</p>
      ${job ? `<p class="garden-progress"><span data-station-countdown="${kind}" role="timer">${stationCountdown(job, context.now)}</span></p>
        ${button(controls.collectLabel, controls.collect, kind, context.busy || !(job.readyAtMs <= context.now))}`
        : button(controls.startLabel, controls.start, kind, context.busy || !hasInputs)}
    </div>` : ""}</div>`;
}

function slotTier(slot) {
  return slot.tier ?? (slot.slotId >= 3 ? 2 : 1);
}

function renderBoard(state, context) {
  const { data } = state;
  const seeds = (data.inventory ?? []).filter(item => item.itemId.startsWith("seed:") && item.quantity > 0)
    .map(item => ({ cropId: item.itemId.slice(5), quantity: item.quantity }));
  const slot = value => renderSlot(value, { ...context, seeds });
  if (!context.sky) return `<div class="garden-stage">
    <div class="garden-stations">
      ${Object.keys(farmStationControls).map(kind => renderStation(kind, data, context)).join("")}
    </div>
    ${data.slots.length ? `<div class="garden-grid">${data.slots.map(slot).join("")}</div>`
      : '<p class="garden-empty">Khu vườn chưa có chỗ trồng.</p>'}</div>`;

  if (!data.slots.length) return '<div class="garden-stage"><p class="garden-empty">Khu vườn chưa có chỗ trồng.</p></div>';

  const tiers = new Map();
  for (const item of data.slots) {
    const tier = slotTier(item);
    if (!tiers.has(tier)) tiers.set(tier, []);
    tiers.get(tier).push(item);
  }
  return `<div class="garden-stage"><div class="garden-tiers">${Array.from(tiers).sort(([a], [b]) => a - b).map(([tier, slots]) =>
    `<section class="garden-tier"><h3>Tầng mây ${esc(tier)}</h3><div class="garden-grid">${slots.map(slot).join("")}</div></section>`).join("")}</div></div>`;
}

function renderLeaderboard(board, myId) {
  return `<section class="garden-panel"><h3>Xếp hạng tuần · Bạn bè</h3>
    ${board?.entries?.length ? `<ol class="garden-list garden-ranks">${board.entries.map(entry =>
      `<li><span class="garden-rank">${number(entry.rank)}</span>
        <strong>${esc(entry.name || entry.username || entry.userId)}</strong>
        ${entry.userId === myId || entry.isMe ? '<span class="garden-rank-self">Bạn</span>' : ""}
        <span>${number(entry.score)} điểm</span></li>`).join("")}</ol>`
      : `<p>${board ? "Chưa có điểm trong tuần này." : "Chưa tải được bảng xếp hạng."}</p>`}</section>`;
}

/** Mount one garden for the active game. The returned function releases its resources. */
export function mountGarden(host, gameId, options = {}) {
  if (!Object.hasOwn(games, gameId)) throw new RangeError("Unknown garden game");
  const game = games[gameId];
  const formPrefix = `garden-${gameId}-${++gardenMountCount}`;
  const sky = gameId === "sky-garden";
  const base = `/api/games/gardens/${gameId}`;
  const lifetime = new AbortController();
  const { signal } = lifetime;
  const now = options.now ?? (() => performance.now());
  const request = options.fetch ?? globalThis.fetch;
  const newId = options.newRequestId ?? (() => globalThis.crypto.randomUUID());
  const people = new Map(), groups = new Map(), helped = new Map();
  let own, friend, leaderboard, activeFriend, socket, reconnectTimer;
  let error = "", notice = "", busy = false, loading = true, failedMutation;
  let revision = 0, refreshTask, refreshQueued = false, reconnectDelay = 1000;
  let friendsUnavailable = false;

  if (options.signal?.aborted) return () => {};
  loadStyles(host.ownerDocument);

  async function api(path, body) {
    const response = await request(path, {
      signal, credentials: "same-origin", cache: "no-store",
      ...(body === undefined ? {} : {
        method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body),
      }),
    });
    const data = await response.json().catch(() => null);
    if (!response.ok || !data) {
      if (response.status === 401 && !signal.aborted) options.onAuthExpired?.();
      const failure = new Error(data?.error || "Không kết nối được với khu vườn.");
      failure.status = response.ok ? 0 : response.status;
      failure.code = data?.code;
      throw failure;
    }
    return data;
  }

  function render() {
    if (signal.aborted) return;
    const selected = activeFriend ? friend : own;
    const quota = helpQuota(own?.data);
    const controlsDisabled = busy || !!failedMutation;
    const privacyDraft = new Map(Array.from(host.querySelectorAll("[data-privacy]"))
      .filter(input => input.checked !== input.defaultChecked).map(input => [input.dataset.privacy, input.checked]));
    const socialDraft = new Map(Array.from(host.querySelectorAll("[data-social]"),
      input => [input.dataset.social, input.value]));
    host.innerHTML = `<section class="garden-game garden-${gameId}" aria-label="${game.name}">
      <header class="garden-banner"><div><h2>${game.name}</h2>
        <p>${activeFriend ? esc(people.get(activeFriend) ?? activeFriend) : "Vườn của bạn"}</p></div>
        <span aria-hidden="true">${game.icon}</span></header>
      ${activeFriend ? button("Về vườn của bạn", "home", "", busy) : ""}
      ${error ? `<div class="garden-error"><p role="alert">${esc(error)}</p>
        ${button(failedMutation ? "Thử lại thao tác" : "Tải lại", "retry", "", busy)}
        ${failedMutation ? button("Bỏ qua", "dismiss", "", busy) : ""}</div>` : ""}
      ${notice ? `<p class="garden-notice" role="status">${esc(notice)}</p>` : ""}
      ${quota ? `<p class="garden-notice">Lượt trợ giúp còn lại hôm nay: ${number(quota.remaining)}/${number(quota.cap)} (UTC)</p>` : ""}
      ${activeFriend && friend?.data.allowFriendHelpHarvest ? "<p>Thu hoạch hộ sẽ đưa nông sản vào kho của chủ vườn.</p>" : ""}
      ${selected ? renderBoard(selected, {
        sky, friend: !!activeFriend, busy: controlsDisabled, now: serverTime(selected, now()), quota, formPrefix,
        allowFriendHelpHarvest: friend?.data.allowFriendHelpHarvest, helped: helped.get(activeFriend),
      })
        : (loading || busy ? '<p role="status">Đang tải khu vườn…</p>' : "")}
      ${!activeFriend && own ? `<div class="garden-panels">${inventory(own.data)}
        ${renderSeedShop(own.data, controlsDisabled)}
        ${sky ? renderTierUnlock(own.data, controlsDisabled) : renderOrders(own.data.orders, controlsDisabled)}
        ${renderLeaderboard(leaderboard, options.me?.id)}
        ${renderSocial(own.data, people, groups, controlsDisabled, formPrefix)}
        <section class="garden-panel"><h3>Vườn bạn bè</h3>
          ${people.size ? `<ul class="garden-list">${Array.from(people, ([id, name]) => `<li><strong>${esc(name)}</strong>
            ${button("Ghé vườn", "visit", id, busy || !!failedMutation)}</li>`).join("")}</ul>`
            : `<p>${friendsUnavailable ? "Chưa tải được danh sách bạn bè." : "Chưa có bạn bè để ghé thăm."}</p>`}</section>
      </div>` : ""}</section>`;
    for (const input of host.querySelectorAll("[data-privacy]")) {
      if (privacyDraft.has(input.dataset.privacy)) input.checked = privacyDraft.get(input.dataset.privacy);
    }
    for (const input of host.querySelectorAll("[data-social]")) {
      const value = socialDraft.get(input.dataset.social);
      if (Array.from(input.options).some(option => option.value === value)) input.value = value;
    }
  }

  function syncTime() {
    const selected = activeFriend ? friend : own;
    if (!selected) return;
    const time = serverTime(selected, now());
    const slots = new Map(selected.data.slots.map(slot => [String(slot.slotId), slot]));
    for (const label of host.querySelectorAll("[data-countdown]")) {
      const value = countdown(slots.get(label.dataset.countdown)?.job?.readyAtMs, time);
      if (label.textContent !== value) label.textContent = value;
    }
    for (const label of host.querySelectorAll("[data-station-countdown]")) {
      const job = selected.data.stations?.[label.dataset.stationCountdown]?.job;
      const value = stationCountdown(job, time);
      if (label.textContent !== value) label.textContent = value;
    }
    for (const action of host.querySelectorAll('[data-garden="collect_animal"], [data-garden="collect_craft"]')) {
      const job = selected.data.stations?.[action.dataset.key]?.job;
      action.disabled = busy || !!failedMutation || !(job?.readyAtMs <= time);
    }
    for (const art of host.querySelectorAll("[data-growth]")) {
      const stage = growthStage(slots.get(art.dataset.growth)?.job, time);
      const classes = `garden-growth garden-growth-${stage}`;
      if (art.className !== classes) art.className = classes;
    }
    for (const action of host.querySelectorAll(activeFriend ? '[data-garden="harvest_friend"]' : '[data-garden="harvest"]')) {
      const job = slots.get(action.dataset.key)?.job;
      action.disabled = busy || !!failedMutation || job?.wateredAtMs == null || !(job.readyAtMs <= time) ||
        (!!activeFriend && (helpQuota(own?.data)?.remaining === 0 || !!helped.get(activeFriend)?.has(job?.jobId)));
    }
  }

  function updateOwn(data) {
    if (signal.aborted || data.gameId !== gameId) return false;
    own = snapshot(data, own, now(), revision);
    revision = Math.max(revision, revisionOf(own?.data) ?? 0);
    return !!own && revisionOf(data) >= revision && revisionOf(own.data) === revision;
  }

  function refresh() {
    if (signal.aborted) return;
    refreshQueued = true;
    if (refreshTask) return refreshTask;
    refreshTask = (async () => {
      while (refreshQueued && !signal.aborted) {
        refreshQueued = false;
        try {
          const current = updateOwn(await api(base + "/me"));
          if (!current && !refreshQueued && !failedMutation) error = "Dữ liệu vườn đang đồng bộ. Vui lòng tải lại.";
        } catch (failure) {
          if (!signal.aborted && !failedMutation) error = failure.message;
        }
      }
      loading = false;
      render();
    })().finally(() => { refreshTask = null; });
    return refreshTask;
  }

  async function loadPeople() {
    try {
      const data = await api("/api/friends");
      if (signal.aborted) return;
      people.clear();
      for (const user of data.users ?? []) people.set(user.id, user.name || user.username || user.id);
      friendsUnavailable = false;
    } catch {
      friendsUnavailable = true;
    }
    render();
  }

  async function loadGroups() {
    try {
      const data = await api("/api/groups");
      groups.clear();
      for (const group of data.groups ?? []) groups.set(group.id, group.name || group.id);
    } catch {
      // A Chat directory failure leaves direct invites and garden visits available.
    }
    render();
  }

  async function loadLeaderboard() {
    try {
      const data = await api(base + "/leaderboard?scope=friends");
      if (!leaderboard || data.serverNowMs >= leaderboard.serverNowMs) leaderboard = data;
    } catch {
      // Keep the last loaded standings if a refresh fails.
    }
    render();
  }

  function onMessage(event) {
    let data;
    try { data = JSON.parse(event.data); } catch { return; }
    const incoming = revisionOf(data);
    const owner = data?.ownerId ?? data?.userId;
    if (data?.type !== "garden-updated" || data.gameId !== gameId || !validRevision(incoming) ||
        signal.aborted || (owner && options.me?.id && owner !== options.me.id) ||
        incoming <= revisionOf(own?.data) || incoming < revision) return;
    if (incoming === revision && refreshTask) return;
    revision = incoming;
    void refresh();
    void loadLeaderboard();
  }

  function onOpen() {
    void refresh();
    void loadLeaderboard();
    reconnectDelay = 1000;
  }

  function connect() {
    if (!globalThis.WebSocket || !globalThis.location || signal.aborted) return;
    const url = new URL("/", location.href);
    url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
    const connection = socket = new WebSocket(url);
    connection.addEventListener("open", onOpen, { once: true });
    connection.addEventListener("message", onMessage);
    connection.addEventListener("close", event => {
      connection.removeEventListener("open", onOpen);
      connection.removeEventListener("message", onMessage);
      if (signal.aborted) return;
      if (event.code === 4401) options.onAuthExpired?.();
      if ([1008, 4401, 4403, 4429].includes(event.code)) return;
      reconnectTimer = setTimeout(connect, reconnectDelay);
      reconnectDelay = Math.min(reconnectDelay * 2, 15000);
    }, { once: true });
  }

  function friendPath(id) {
    return base + "/friends/" + encodeURIComponent(id);
  }

  async function readFriend(id, visit = false) {
    try {
      const path = friendPath(id);
      const data = visit ? await api(path + "/visit", {}) : await api(path);
      if (data.userId !== id || data.gameId !== gameId) throw new Error("Dữ liệu khu vườn chưa hợp lệ.");
      friend = snapshot(data, friend, now());
    } catch (failure) {
      if (inaccessible(failure.status)) {
        friend = null;
        failure.message = visitError;
      }
      throw failure;
    }
  }

  async function mutate(path, body, message, friendId) {
    let data;
    try {
      data = await api(path, body);
    } catch (failure) {
      if (signal.aborted) return;
      if (!failure.status || failure.status >= 500) failedMutation ??= { path, body, message, friendId };
      else failedMutation = null;
      throw failure;
    }
    if (signal.aborted) return;
    failedMutation = null;
    notice = message;
    if (friendId) {
      if (!helped.has(friendId)) helped.set(friendId, new Set());
      helped.get(friendId).add(body.jobId);
    }
    if (!updateOwn(data)) await refresh();
    if (friendId && activeFriend === friendId) await readFriend(friendId);
    void loadLeaderboard();
  }

  async function onClick(event) {
    const target = event.target.closest?.("button[data-garden]");
    if (!target || !host.contains(target) || target.disabled || signal.aborted) return;
    const { garden: command, key } = target.dataset;
    if (command === "home") {
      activeFriend = null;
      friend = null;
      error = failedMutation ? error : "";
      notice = "";
      render();
      return;
    }
    if (busy) return;
    const selected = activeFriend ? friend : own;
    const slot = selected?.data.slots.find(item => String(item.slotId) === key);
    const stationControls = Object.hasOwn(farmStationControls, key) ? farmStationControls[key] : null;
    const station = !activeFriend && stationControls && own?.data.stations?.[key];
    const seed = command === "plant"
      ? Array.from(host.querySelectorAll("[data-seeds]")).find(el => el.dataset.seeds === key)?.value
      : undefined;
    const socialValue = host.querySelector?.(`[data-social="${command}"]`)?.value;
    const privacy = command === "privacy" ? Object.fromEntries(
      Array.from(host.querySelectorAll("[data-privacy]"), input => [input.dataset.privacy, input.checked])) : null;
    const retry = failedMutation;
    error = "";
    notice = "";
    busy = true;
    render();
    try {
      if (command === "retry" && retry) {
        await mutate(retry.path, retry.body, retry.message, retry.friendId);
      } else if (command === "retry" || command === "dismiss") {
        failedMutation = null;
        if (activeFriend) await readFriend(activeFriend, !friend);
        await Promise.all([refresh(), loadPeople(), loadGroups(), loadLeaderboard()]);
      } else if (command === "visit") {
        if (visitId.test(key)) {
          activeFriend = key;
          friend = null;
          await readFriend(key, true);
          await refresh();
        }
      } else if (command === "privacy" && Object.keys(privacy).length) {
        await mutate(base + "/actions", { action: "update_privacy", ...privacy, requestId: newId() },
          "Đã lưu quyền riêng tư vườn.");
      } else if ((command === "invite-user" || command === "invite-group") && socialValue) {
        await api(base + "/invite", command === "invite-user" ? { targetUserId: socialValue } : { groupId: socialValue });
        notice = "Đã gửi lời mời qua Chat.";
      } else if (command === "share" && socialValue) {
        await api(base + "/share", { milestoneId: socialValue });
        notice = "Đã chia sẻ thành tích lên Feed.";
      } else if (command === "fulfill-order") {
        await mutate(base + "/actions", { action: "fulfill-order", orderId: key, requestId: newId() }, "Đã giao đơn hàng.");
      } else if (!activeFriend && command === "buy_seed") {
        await mutate(base + "/actions", { action: command, cropId: key, quantity: 1, requestId: newId() },
          "Đã mua hạt giống.");
      } else if (!activeFriend && sky && command === "unlock_tier") {
        await mutate(base + "/actions", { action: command, tier: Number(key), requestId: newId() },
          "Đã mở Tầng mây 2.");
      } else if (station && (command === stationControls.start || command === stationControls.collect)) {
        const body = { action: command, slotId: station.slotId, requestId: newId() };
        if (command === stationControls.collect) body.jobId = station.job.jobId;
        await mutate(base + "/actions", body, "Đã cập nhật trạm.");
      } else if (slot) {
        const help = !!activeFriend && ["water_friend", "catch_bug_friend", "harvest_friend"].includes(command);
        if (activeFriend && (!help || !slot.job)) return;
        const action = command;
        const body = { action, slotId: slot.slotId, requestId: newId() };
        if (seed) body.cropId = seed;
        else if (slot.job && action !== "upgrade-pot") body.jobId = slot.job.jobId;
        if (help) body.targetUserId = activeFriend;
        const message = action === "harvest_friend" ? harvestNotice :
          help ? "Đã giúp bạn bè." : "Đã cập nhật khu vườn.";
        await mutate(base + "/actions", body, message, help ? activeFriend : null);
      }
    } catch (failure) {
      error = failure.message;
      if (activeFriend && inaccessible(failure.status)) {
        if (failure.code === "GARDEN_FRIEND_HARVEST_DISABLED") {
          if (friend) friend.data = { ...friend.data, allowFriendHelpHarvest: false };
        } else {
          friend = null;
          error = visitError;
        }
      }
      if (activeFriend && failure.code === "GARDEN_HELP_ALREADY_RECORDED" && slot?.job) {
        if (!helped.has(activeFriend)) helped.set(activeFriend, new Set());
        helped.get(activeFriend).add(slot.job.jobId);
      }
      if (failure.status === 409 || failure.status === 429) void refresh();
    } finally {
      busy = false;
      render();
    }
  }

  const query = new URLSearchParams(globalThis.location?.search);
  const visits = query.getAll("visit");
  const initialVisit = options.visit ?? (visits.length === 1 ? visits[0] : undefined);
  if (initialVisit !== undefined || visits.length > 1) {
    if (typeof initialVisit === "string" && visitId.test(initialVisit)) {
      activeFriend = initialVisit;
      busy = true;
      void readFriend(initialVisit, true).catch(failure => { error = failure.message; }).finally(() => {
        busy = false;
        render();
      });
    } else {
      error = "Liên kết ghé vườn không hợp lệ.";
    }
  }
  render();
  const timer = setInterval(syncTime, 250);
  host.addEventListener("click", onClick, { signal });
  if (options.socket) {
    options.socket.addEventListener("message", onMessage, { signal });
    options.socket.addEventListener("open", onOpen, { signal });
  } else connect();
  void refresh();
  void loadPeople();
  void loadGroups();
  void loadLeaderboard();

  function dispose() {
    if (signal.aborted) return;
    lifetime.abort();
    options.signal?.removeEventListener("abort", dispose);
    clearInterval(timer);
    clearTimeout(reconnectTimer);
    socket?.close();
    host.innerHTML = "";
  }
  options.signal?.addEventListener("abort", dispose, { once: true });
  return dispose;
}
