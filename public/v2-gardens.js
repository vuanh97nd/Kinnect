import { loadGardenStyles } from "./v2-games.js";

const games = {
  farm: { name: "Nông Trại" },
  "sky-garden": { name: "Khu Vườn Trên Mây" },
};
const crops = {
  radish: "Củ cải",
  carrot: "Cà rốt",
  corn: "Bắp",
  wheat: "Lúa mì",
  tomato: "Cà chua",
  strawberry: "Dâu tây",
  pumpkin: "Bí ngô",
  watermelon: "Dưa hấu",
  cloudberry: "Quả mây",
  sunflower: "Hoa hướng dương",
  rose: "Hoa hồng mây",
  lavender: "Hoa oải hương",
  lotus: "Hoa sen ngọc",
  starflower: "Hoa sao đêm",
};
const potArt = { terracotta: "terracotta", ceramic: "ceramic", silver_cloud: "silver" };
const esc = value => String(value ?? "").replace(/[&<>"']/g, ch => ({
  "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;",
})[ch]);
const cropName = id => Object.hasOwn(crops, id) ? crops[id] : id;
const revisionOf = state => state?.revision ?? state?.version;
const validRevision = value => Number.isSafeInteger(value) && value >= 0;
const number = value => Number(value ?? 0).toLocaleString("vi-VN");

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

function renderPrivacy(data, busy, formPrefix) {
  const privacy = privacyFields.filter(([field]) => typeof data.privacy?.[field] === "boolean");
  return privacy.length ? `<section class="garden-panel garden-social"><h3>Quyền riêng tư vườn</h3>
    ${privacy.map(([field, label]) => `<label><input type="checkbox" id="${formPrefix}-privacy-${field}" name="${formPrefix}-privacy-${field}" data-privacy="${field}"
      ${data.privacy[field] ? "checked" : ""}${busy ? " disabled" : ""}> ${label}</label>`).join("")}
    ${button("Lưu quyền riêng tư", "privacy", "", busy)}</section>` : "<p>Cài đặt quyền riêng tư chưa khả dụng.</p>";
}

function renderSocial(data, people, groups, busy, formPrefix) {
  const milestones = [["first_harvest", "Vụ thu hoạch đầu tiên"]];
  if (data.assistance?.points > 0) milestones.push(["first_help", "Lần đầu giúp bạn bè"]);
  if (data.orders?.some(order => order.fulfilled)) milestones.push(["first_order", "Đơn hàng đầu tiên"]);
  if (data.gameId === "sky-garden" && data.slots.some(slot => slotTier(slot) === 2)) {
    milestones.push(["sky_tier_2", "Tầng mây thứ hai"]);
  }
  const options = entries => Array.from(entries, ([id, name]) =>
    `<option value="${esc(id)}">${esc(name)}</option>`).join("");
  const select = (label, key, entries) => `<label>${label}<select id="${formPrefix}-social-${key}" name="${formPrefix}-social-${key}" data-social="${key}"${busy ? " disabled" : ""}>
    ${options(entries)}</select></label>`;
  const invitesDisabled = busy || data.privacy?.allowFriendVisit === false;
  return `<section class="garden-panel garden-social"><h3>Mời ghé vườn qua Chat</h3>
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
  const unlocked = new Set(data.slots.map(slotTier));
  const gold = stockQuantity(data, "gold");
  return (data.tiers ?? []).filter(tier => tier.tier > 1 && !tier.unlocked && !unlocked.has(tier.tier))
    .map(tier => `<section class="garden-panel"><h3>Mở Tầng mây ${esc(tier.tier)}</h3>
      <p>${number(tier.costGold)} vàng</p>
      ${button("Mở tầng", "unlock_tier", tier.tier, busy || !(tier.canUnlock ?? (unlocked.has(tier.tier - 1) && gold >= tier.costGold)))}</section>`).join("");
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
        ${button("Giao hàng", "fulfill-order", order.orderId, busy || !order.canFulfill || order.fulfilled)}</li>`).join("")}</ul>`
    : `<p>${orders ? "Chưa có đơn hàng." : "Đơn hàng chưa mở."}</p>`}</section>`;
}

const slotLabel = (sky, id) => `${sky ? "Chậu" : "Ô đất"} ${id}`;
const picked = (context, type, key) => context.selection?.type === type && context.selection.key === String(key);

function renderSlot(slot, context) {
  const { sky, now } = context;
  const { slotId, job, pot } = slot;
  const key = esc(slotId);
  const crop = job && Object.hasOwn(crops, job.cropId) ? job.cropId : "generic";
  const material = Object.hasOwn(potArt, pot?.quality) ? potArt[pot.quality] : "terracotta";
  const label = esc(slotLabel(sky, slotId));
  const stage = growthStage(job, now);
  const bug = sky && job?.hasBug;
  return `<div class="garden-slot" data-scene-object="slot:${key}">
    <button type="button" class="garden-object garden-plot" data-garden="select-slot" data-key="${key}"
      aria-pressed="${picked(context, "slot", slotId)}">
      <span class="garden-plot-art" data-bounce aria-hidden="true">
        <span class="garden-bed${sky ? ` garden-pot-${material}` : ""}"></span>
        <span class="garden-growth garden-growth-${stage}" data-growth="${key}">
          <span class="garden-crop garden-crop-${crop}"></span><span class="garden-sparkles"></span>
        </span>
        ${job?.wateredAtMs != null ? '<span class="garden-water"></span>' : ""}
      </span>
      <span class="garden-object-label">${label}${job ? `<span data-countdown="${key}">${countdown(job.readyAtMs, now)}</span>` : ""}</span>
    </button>
    ${bug ? `<button type="button" class="garden-bug-target" data-garden="select-bug" data-key="${key}"
      aria-pressed="${picked(context, "bug", slotId)}" aria-label="Bọ trên ${label.toLowerCase()}"><span class="garden-bug" aria-hidden="true"></span></button>` : ""}
  </div>`;
}

function renderSlotControls(slot, { sky, friend, busy, seeds, now, quota, allowFriendHelpHarvest, helped, selection }) {
  const { slotId, job, pot } = slot;
  const ready = job && countdown(job.readyAtMs, now);
  let controls = "";
  if (!job && !friend && seeds.length) {
    const verb = sky ? "Trồng" : "Gieo hạt";
    controls = `<div class="garden-seed-tray" data-seeds="${esc(slotId)}" role="group" aria-label="${verb}">
      ${seeds.map(({ cropId, quantity }) => {
        const art = Object.hasOwn(crops, cropId) ? cropId : "generic";
        const name = esc(cropName(cropId));
        return `<button type="button" class="garden-seed-card" data-garden="plant" data-key="${esc(slotId)}"
          data-seed-pick="${esc(cropId)}" aria-label="${verb} · ${name} · còn ${number(quantity)} hạt"${busy ? " disabled" : ""}>
          <span class="garden-seed-art garden-crop-${art}" aria-hidden="true"></span>
          <span>${name}</span><b>×${number(quantity)}</b></button>`;
      }).join("")}</div>`;
  } else if (job && friend) {
    const disabled = busy || quota?.remaining === 0 || helped?.has(job.jobId);
    if (sky && job.hasBug) controls += button("Bắt bọ hộ", "catch_bug_friend", slotId, disabled);
    if (job.wateredAtMs == null) controls += button("Tưới hộ", "water_friend", slotId, disabled);
    if (allowFriendHelpHarvest && job.wateredAtMs != null) {
      controls += button("Thu hoạch hộ", "harvest_friend", slotId, disabled || !(job.readyAtMs <= now));
    }
  } else if (job) {
    if (sky && job.hasBug) controls += button("Bắt bọ", "catch-bug", slotId, busy);
    if (job.wateredAtMs == null) controls += button("Tưới nước", "water", slotId, busy);
    controls += button("Thu hoạch", "harvest", slotId, busy || !(job.readyAtMs <= now) || job.wateredAtMs == null);
  }
  if (sky && !friend && pot?.canUpgrade) controls += button("Nâng cấp chậu", "upgrade-pot", slotId, busy);

  const label = esc(slotLabel(sky, slotId));
  return `<div class="garden-context-info"><h3>${selection.type === "bug" ? `Bọ · ${label}` : label}</h3>
    <p>${job ? `${esc(cropName(job.cropId))} · ${job.hasBug && sky ? "Có bọ · " : ""}${job.wateredAtMs == null ? "Cần tưới nước" : "Đã tưới"} · <span data-countdown="${esc(slotId)}" role="timer">${ready}</span>` : "Đang trống"}</p>
    ${sky && pot ? `<p>Phẩm chất ${esc(pot.qualityLabel ?? pot.quality)} · Hiệu ứng ${esc(pot.effectLabel ?? "Chưa công bố")}</p>` : ""}
    ${!job && !friend && !seeds.length ? "<p>Kho đã hết hạt giống.</p>" : ""}</div>
    ${controls ? `<div class="garden-controls">${controls}</div>` : ""}`;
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
  const job = !context.friend && data.stations?.[kind]?.job;
  return `<div class="garden-station garden-station-${kind}" data-scene-object="station:${kind}">
    <button type="button" class="garden-object garden-station-target" data-garden="select-station" data-key="${kind}"
      aria-pressed="${picked(context, "station", kind)}">
      <span class="garden-building garden-${controls.art}" data-bounce aria-hidden="true">${kind === "craft" ? '<span class="garden-smoke"></span>' : ""}</span>
      <span class="garden-object-label"><span class="garden-${controls.icon}" aria-hidden="true"></span>${controls.name}
        ${job ? `<span data-station-countdown="${kind}">${stationCountdown(job, context.now)}</span>` : ""}</span>
    </button>
  </div>`;
}

function renderStationControls(kind, data, context) {
  const controls = farmStationControls[kind];
  const station = context.friend ? null : data.stations?.[kind];
  const job = station?.job;
  const inputs = station?.inputs ?? [];
  const hasInputs = inputs.every(({ itemId, quantity }) => stockQuantity(data, itemId) >= quantity);
  return `<div class="garden-context-info"><h3>${controls.name}</h3>
    ${station ? `<p>${job ? `<span data-station-countdown="${kind}" role="timer">${stationCountdown(job, context.now)}</span>`
      : `Nguyên liệu: ${inputs.map(({ itemId, quantity }) => `${esc(itemName(itemId))} × ${number(quantity)}`).join(", ")}`}</p>`
      : "<p>Trạm hiện chưa khả dụng.</p>"}</div>
    ${station ? `<div class="garden-controls">${job
      ? button(controls.collectLabel, controls.collect, kind, context.busy || !(job.readyAtMs <= context.now))
      : button(controls.startLabel, controls.start, kind, context.busy || !hasInputs)}</div>` : ""}`;
}

function slotTier(slot) {
  return slot.tier ?? (slot.slotId >= 3 ? 2 : 1);
}

function renderBoard(state, context) {
  const { data } = state;
  const slot = value => renderSlot(value, context);
  const empty = '<p class="garden-empty">Khu vườn chưa có chỗ trồng.</p>';
  if (!context.sky) return `<div class="garden-stage" data-garden-stage>
    <div class="garden-stations">
      ${Object.keys(farmStationControls).map(kind => renderStation(kind, data, context)).join("")}
    </div>
    ${data.slots.length ? `<div class="garden-grid">${data.slots.map(slot).join("")}</div>` : empty}</div>`;

  const tiers = new Map();
  for (const item of data.slots) {
    const tier = slotTier(item);
    if (!tiers.has(tier)) tiers.set(tier, []);
    tiers.get(tier).push(item);
  }
  return `<div class="garden-stage" data-garden-stage>${tiers.size ? `<div class="garden-tiers">${Array.from(tiers).sort(([a], [b]) => a - b).map(([tier, slots]) =>
    `<section class="garden-tier" data-scene-object="tier:${esc(tier)}"><h3>Tầng mây ${esc(tier)}</h3><div class="garden-grid">${slots.map(slot).join("")}</div></section>`).join("")}</div>` : empty}</div>`;
}

function renderContext(data, context) {
  const { selection } = context;
  const seeds = (data.inventory ?? []).filter(item => item.itemId.startsWith("seed:") && item.quantity > 0)
    .map(item => ({ cropId: item.itemId.slice(5), quantity: item.quantity }));
  const slot = data.slots.find(item => String(item.slotId) === selection?.key);
  const content = selection?.type === "station" ? renderStationControls(selection.key, data, context)
    : slot ? renderSlotControls(slot, { ...context, seeds }) : "<p>Chọn một đối tượng trong vườn.</p>";
  return `<section class="garden-context" aria-label="Thao tác trong vườn">${content}</section>`;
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

const drawers = {
  shop: ["Cửa hàng", "store"],
  inventory: ["Kho đồ", "basket"],
  orders: ["Đơn NPC", "order"],
  friends: ["Bạn bè & BXH", "friends"],
  settings: ["Cài đặt", "settings"],
};

const sounds = {
  plant: ["seed", "Đã gieo hạt", [[270, 175, .08], [390, 320, .07, .055]]],
  water: ["water", "Đã tưới", [[730, 420, .12], [560, 380, .12, .055]]],
  harvest: ["gold", "Đã thu hoạch", [[523, 523, .21], [659, 659, .24, .06], [784, 784, .32, .12]]],
  "catch-bug": ["bug", "Bắt được bọ!", [[340, 88, .13]]],
  "upgrade-pot": ["gold", "Chậu đã nâng cấp", [[415, 415, .14], [622, 622, .23, .08]]],
  feed_animal: ["seed", "Đã cho gà ăn", [[375, 450, .08], [445, 540, .10, .09]]],
  start_craft: ["seed", "Đang nấu súp", [[290, 400, .10], [350, 455, .13, .08]]],
  collect_animal: ["gold", "Đã thu trứng", [[520, 775, .18]]],
  collect_craft: ["gold", "Đã lấy súp", [[440, 440, .14], [587, 587, .23, .08]]],
  "fulfill-order": ["gold", "Đã giao đơn", [[440, 440, .22], [554, 554, .23, .07], [660, 660, .29, .14]]],
  unlock_tier: ["gold", "Đã mở tầng mây", [[392, 392, .24], [587, 587, .24, .08], [784, 784, .36, .16]]],
};
const soundFor = action => sounds[action?.replace(/_friend$/, "").replace("catch_bug", "catch-bug")];
const audioPreference = "kinnect.gardens.sfx";

function createGardenAudio(view) {
  let context, bus, waterNoise;
  const Constructor = view?.AudioContext ?? view?.webkitAudioContext;
  let enabled = false;
  try { enabled = !!Constructor && view.localStorage.getItem(audioPreference) === "on"; } catch {}

  function unlock() {
    if (!enabled) return;
    try {
      if (!context) {
        context = new Constructor();
        bus = context.createGain();
        bus.connect(context.destination);
      }
      bus.gain.value = .26;
      if (context.state === "suspended") void context.resume().catch(() => {});
    } catch {
      // Audio is optional on devices with a blocked or unavailable output.
    }
  }

  function play(sound) {
    if (!enabled || context?.state !== "running" || !bus) return;
    try {
      const start = context.currentTime;
      const pitch = .96 + Math.random() * .08;
      const [, , notes] = sound;
      for (const [from, to, duration, delay = 0] of notes) {
        const oscillator = context.createOscillator();
        oscillator.type = from === to ? "sine" : "triangle";
        oscillator.frequency.setValueAtTime(from * pitch, start + delay);
        oscillator.frequency.exponentialRampToValueAtTime(to * pitch, start + delay + duration);
        envelope(oscillator, oscillator, start + delay, duration, .24);
      }
      if (sound === sounds.water && context.createBuffer) {
        if (!waterNoise) {
          waterNoise = context.createBuffer(1, Math.ceil(context.sampleRate * .18), context.sampleRate);
          const samples = waterNoise.getChannelData(0);
          for (let i = 0; i < samples.length; i++) samples[i] = Math.random() * 2 - 1;
        }
        const source = context.createBufferSource();
        const filter = context.createBiquadFilter();
        source.buffer = waterNoise;
        filter.type = "bandpass";
        filter.frequency.value = 1650 * pitch;
        source.connect(filter);
        envelope(source, filter, start, .17, .38);
      }
    } catch {
      // Gameplay feedback remains visible if the audio device changes mid-action.
    }
  }

  function envelope(source, output, start, duration, volume) {
    const gain = context.createGain();
    gain.gain.setValueAtTime(.001, start);
    gain.gain.linearRampToValueAtTime(volume, start + .012);
    gain.gain.exponentialRampToValueAtTime(.001, start + duration);
    output.connect(gain).connect(bus);
    source.onended = () => {
      source.disconnect();
      if (output !== source) output.disconnect();
      gain.disconnect();
    };
    source.start(start);
    source.stop(start + duration);
  }

  return {
    get enabled() { return enabled; },
    available: !!Constructor,
    unlock,
    play,
    toggle() {
      if (!Constructor) return;
      enabled = !enabled;
      try { view.localStorage.setItem(audioPreference, enabled ? "on" : "off"); } catch {}
      if (enabled) unlock();
      else if (bus) bus.gain.value = 0;
    },
    dispose() { if (context && context.state !== "closed") void context.close().catch(() => {}); },
  };
}

function createGardenEffects(host) {
  const pool = [];
  const active = new Map();

  function release(effect) {
    clearTimeout(effect.timer);
    effect.anchor?.querySelector("[data-bounce]")?.classList.remove("garden-bounce");
    effect.node.remove();
    active.delete(effect.key);
    pool.push(effect.node);
  }

  function attach(effect) {
    const anchor = Array.from(host.querySelectorAll("[data-scene-object]"))
      .find(node => node.dataset.sceneObject === effect.key) ??
      host.querySelector(`[data-drawer="${effect.key === "order" ? "orders" : "none"}"] .garden-drawer-header`) ??
      host.querySelector("[data-garden-stage]");
    if (!anchor || anchor === effect.anchor) return;
    effect.anchor = anchor;
    anchor.querySelector("[data-bounce]")?.classList.add("garden-bounce");
    anchor.appendChild(effect.node);
  }

  return {
    restore() { for (const effect of active.values()) attach(effect); },
    play({ key, tone, label }) {
      if (active.has(key)) release(active.get(key));
      if (active.size === 3) release(active.values().next().value);
      const node = pool.pop() ?? host.ownerDocument.createElement("span");
      // One reusable cluster per action, with six fixed CSS trajectories.
      if (!node.firstChild) {
        node.setAttribute("aria-hidden", "true");
        node.innerHTML = '<span class="garden-float"></span>' + '<i class="garden-particle"></i>'.repeat(6);
      }
      node.className = `garden-juice garden-juice-${tone}`;
      node.firstChild.textContent = label;
      const effect = { key, node, timer: setTimeout(() => release(effect), 850) };
      active.set(key, effect);
      attach(effect);
    },
    dispose() { for (const effect of active.values()) release(effect); },
  };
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
  const privacyDraft = new Map(), socialDraft = new Map();
  const audio = createGardenAudio(host.ownerDocument.defaultView);
  const effects = createGardenEffects(host);
  let own, friend, leaderboard, activeFriend, socket, reconnectTimer;
  let error = "", notice = "", busy = false, loading = true, failedMutation;
  let revision = 0, refreshTask, refreshQueued = false, reconnectDelay = 1000;
  let friendsUnavailable = false;
  let selection, drawer, focusDrawer = false, restoreFocus, pendingEffect;
  let myId = options.me?.id;

  if (options.signal?.aborted) return () => {};
  loadGardenStyles(host.ownerDocument);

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

  function renderDrawer(disabled, status) {
    if (!drawer || !own || activeFriend) return "";
    const data = own.data;
    const content = {
      shop: () => renderSeedShop(data, disabled) + (sky ? renderTierUnlock(data, disabled) : ""),
      inventory: () => inventory(data),
      orders: () => renderOrders(data.orders, disabled),
      friends: () => renderLeaderboard(leaderboard, myId) + `<section class="garden-panel"><h3>Vườn bạn bè</h3>
        ${people.size ? `<ul class="garden-list">${Array.from(people, ([id, name]) => `<li><strong>${esc(name)}</strong>
          ${button("Ghé vườn", "visit", id, disabled)}</li>`).join("")}</ul>`
          : `<p>${friendsUnavailable ? "Chưa tải được danh sách bạn bè." : "Chưa có bạn bè để ghé thăm."}</p>`}</section>` +
        renderSocial(data, people, groups, disabled, formPrefix),
      settings: () => renderPrivacy(data, disabled, formPrefix),
    }[drawer]();
    return `<dialog class="garden-drawer" data-drawer="${drawer}" aria-labelledby="${formPrefix}-drawer-title">
      <header class="garden-drawer-header"><h2 id="${formPrefix}-drawer-title">${drawers[drawer][0]}</h2>
        <button type="button" data-garden="close-drawer" aria-label="Đóng ngăn kéo" autofocus>×</button></header>
      <div class="garden-drawer-body">${status}${content || "<p>Cửa hàng chưa có mặt hàng.</p>"}</div></dialog>`;
  }

  function render() {
    if (signal.aborted) return;
    const selected = activeFriend ? friend : own;
    const quota = helpQuota(own?.data);
    const controlsDisabled = busy || !!failedMutation;
    const drawerScroll = host.querySelector(".garden-drawer-body")?.scrollTop;
    const focused = host.ownerDocument.activeElement;
    const focus = restoreFocus ?? (focused && host.contains(focused) ? focused : null);
    restoreFocus = null;
    const status = notice && !error ? `<p class="garden-notice" role="status">${esc(notice)}</p>` : "";
    const alert = error ? `<div class="garden-error"><p role="alert">${esc(error)}</p>
      ${button(failedMutation ? "Thử lại thao tác" : "Tải lại", "retry", "", busy)}
      ${failedMutation ? button("Bỏ qua", "dismiss", "", busy) : ""}</div>` : "";
    const selectedSlot = selected?.data.slots.find(slot => String(slot.slotId) === selection?.key);
    if (selection?.type === "bug" && !selectedSlot?.job?.hasBug) selection = { ...selection, type: "slot" };
    if (selection?.type !== "station" && !selectedSlot) {
      const first = selected?.data.slots[0];
      selection = first ? { type: "slot", key: String(first.slotId) } : null;
    }
    const context = selected && {
      sky, friend: !!activeFriend, busy: controlsDisabled, now: serverTime(selected, now()), quota, selection,
      allowFriendHelpHarvest: friend?.data.allowFriendHelpHarvest, helped: helped.get(activeFriend),
    };
    const score = leaderboard?.entries?.find(entry => entry.isMe || entry.userId === myId)?.score ?? 0;
    const deliverableOrders = own?.data.orders?.filter(order => order.canFulfill && !order.fulfilled).length ?? 0;
    const audioLabel = audio.available ? (audio.enabled ? "Tắt âm thanh" : "Bật âm thanh") : "Âm thanh không khả dụng";
    host.innerHTML = `<section class="garden-game garden-${gameId}" aria-label="${game.name}">
      <header class="garden-hud" data-garden-hud>
        <div class="garden-hud-identity"><div class="garden-nameplate"><h2>${game.name}</h2>
          <p>${activeFriend ? esc(people.get(activeFriend) ?? activeFriend) : "Vườn của bạn"}</p></div>
          <dl class="garden-stats">
            <div><dt>Vàng</dt><dd data-garden-gold>${own ? number(stockQuantity(own.data, "gold")) : "–"}</dd></div>
            <div><dt>Điểm tuần</dt><dd data-garden-score>${leaderboard && (myId || score) ? number(score) : "–"}</dd></div>
            <div title="Lượt trợ giúp làm mới theo UTC"><dt>Lượt giúp</dt><dd data-garden-quota>${quota ? `${number(quota.remaining)}/${number(quota.cap)}` : "–"}</dd></div>
          </dl>
        </div>
        <nav class="garden-tools" aria-label="Tiện ích khu vườn">
          <button type="button" class="garden-audio" data-garden="toggle-sfx" aria-label="${audioLabel}" aria-pressed="${audio.enabled}"${audio.available ? "" : " disabled"}>
            <span aria-hidden="true">${audio.enabled ? "♪" : "♫"}</span><span>${audio.enabled ? "Âm bật" : "Âm tắt"}</span></button>
          ${activeFriend ? button("Về vườn của bạn", "home", "", busy) : Object.entries(drawers).map(([key, [label, icon]]) => {
            const badge = key === "orders" && deliverableOrders ? number(deliverableOrders) : "";
            return `<button type="button" data-garden="open-drawer" data-key="${key}" aria-haspopup="dialog"${own ? "" : " disabled"}
              ${badge ? `aria-label="${label} · ${badge} đơn có thể giao"` : ""}>
              <span class="garden-tool-icon garden-icon-${icon}" aria-hidden="true"></span>${label}${badge
                ? `<span class="garden-order-badge" aria-hidden="true">${badge}</span>` : ""}</button>`;
          }).join("")}
        </nav>
      </header>
      ${selected ? renderBoard(selected, context) + renderContext(selected.data, context)
        : (loading || busy ? '<p class="garden-loading" role="status">Đang tải khu vườn…</p>' : "")}
      ${drawer ? "" : alert + status}
      ${activeFriend && friend?.data.allowFriendHelpHarvest ? '<p class="garden-help-note">Thu hoạch hộ sẽ đưa nông sản vào kho của chủ vườn.</p>' : ""}
      ${renderDrawer(controlsDisabled, alert + status)}
    </section>`;
    for (const input of host.querySelectorAll("[data-privacy]")) {
      if (privacyDraft.has(input.dataset.privacy)) input.checked = privacyDraft.get(input.dataset.privacy);
    }
    for (const input of host.querySelectorAll("[data-social]")) {
      const value = socialDraft.get(input.dataset.social);
      if (Array.from(input.options).some(option => option.value === value)) input.value = value;
    }
    const dialog = host.querySelector("dialog[data-drawer]");
    if (dialog) {
      dialog.showModal();
      if (drawerScroll && !focusDrawer) dialog.querySelector(".garden-drawer-body").scrollTop = drawerScroll;
    }
    const elements = dialog ?? host;
    if (focus && !focusDrawer) {
      const candidate = Array.from(elements.querySelectorAll("button[data-garden], input, select")).find(node =>
        !node.disabled && (focus.id ? node.id === focus.id : node.dataset.garden === focus.dataset?.garden &&
          (node.dataset.key ?? "") === (focus.dataset?.key ?? "") && node.dataset.seedPick === focus.dataset?.seedPick));
      const fallback = dialog?.querySelector("[data-garden=close-drawer]") ??
        host.querySelector('.garden-object[aria-pressed="true"], [data-garden="home"]:enabled');
      (candidate ?? fallback)?.focus({ preventScroll: true });
    }
    focusDrawer = false;
    effects.restore();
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
        signal.aborted || (owner && myId && owner !== myId) ||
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
    const before = failedMutation?.body === body ? failedMutation.before : own?.data;
    const crop = failedMutation?.body === body ? failedMutation.crop
      : (friendId ? friend?.data : before)?.slots.find(slot => slot.slotId === body.slotId)?.job?.cropId;
    let data;
    try {
      data = await api(path, body);
    } catch (failure) {
      if (signal.aborted) return;
      if (!failure.status || failure.status >= 500) failedMutation ??= { path, body, message, friendId, before, crop };
      else failedMutation = null;
      throw failure;
    }
    if (signal.aborted) return;
    const sound = soundFor(body.action);
    if (sound) {
      const [tone, label] = sound;
      const key = body.action === "unlock_tier" ? `tier:${body.tier}` : body.action === "fulfill-order" ? "order"
        : /animal|craft/.test(body.action) ? `station:${body.action.split("_").at(-1)}` : `slot:${body.slotId}`;
      const gold = stockQuantity(data, "gold") - stockQuantity(before ?? {}, "gold");
      const rewardId = body.action === "harvest" && crop ? `crop:${crop}`
        : body.action === "collect_animal" ? "animal:egg" : body.action === "collect_craft" ? "product:vegetable_soup" : null;
      const quantity = rewardId && stockQuantity(data, rewardId) - stockQuantity(before ?? {}, rewardId);
      const rewards = [gold > 0 ? `+${number(gold)} vàng` : "", quantity > 0 ? `+${number(quantity)} ${itemName(rewardId)}` : ""].filter(Boolean);
      pendingEffect = { key, tone, label: rewards.join(" · ") || label, sound };
    }
    if (body.action === "update_privacy") privacyDraft.clear();
    failedMutation = null;
    notice = message;
    if (friendId) {
      if (!helped.has(friendId)) helped.set(friendId, new Set());
      helped.get(friendId).add(body.jobId);
    }
    if (!updateOwn(data)) await refresh();
    if (friendId && activeFriend === friendId) await readFriend(friendId);
    if (body.action === "unlock_tier" && drawer === "shop") {
      restoreFocus = { dataset: { garden: "open-drawer", key: drawer } };
      drawer = null;
    }
    void loadLeaderboard();
  }

  function closeDrawer() {
    if (!drawer) return;
    restoreFocus = { dataset: { garden: "open-drawer", key: drawer } };
    drawer = null;
    render();
  }

  async function onClick(event) {
    if (event.target.matches?.("dialog[data-drawer]")) {
      closeDrawer();
      return;
    }
    const target = event.target.closest?.("button[data-garden]");
    if (!target || !host.contains(target) || target.disabled || signal.aborted) return;
    const { garden: command, key } = target.dataset;
    if (command === "toggle-sfx") {
      audio.toggle();
      render();
      return;
    }
    audio.unlock();
    if (command === "open-drawer" && own && !activeFriend && Object.hasOwn(drawers, key)) {
      drawer = key;
      focusDrawer = true;
      render();
      return;
    }
    if (command === "close-drawer") {
      closeDrawer();
      return;
    }
    if (command === "select-slot" || command === "select-station" || command === "select-bug") {
      selection = { type: command.slice(7), key };
      render();
      return;
    }
    if (command === "home") {
      activeFriend = null;
      friend = null;
      selection = null;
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
    const seed = target.dataset.seedPick;
    if (command === "plant" && (!seed || !slot || slot.job || activeFriend ||
        stockQuantity(own.data, `seed:${seed}`) < 1)) return;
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
          drawer = null;
          selection = null;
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
        if (action === "plant") body.cropId = seed;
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
      if (!signal.aborted && pendingEffect) {
        effects.play(pendingEffect);
        audio.play(pendingEffect.sound);
        pendingEffect = null;
      }
    }
  }

  const query = new URLSearchParams(globalThis.location?.search);
  const visits = Object.hasOwn(options, "visitOwnerId") ? [] : query.getAll("visit");
  const initialVisit = options.visitOwnerId ?? options.visit ?? (visits.length === 1 ? visits[0] : undefined);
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
  host.addEventListener("cancel", event => {
    if (!event.target.matches?.("dialog[data-drawer]")) return;
    event.preventDefault();
    closeDrawer();
  }, { signal, capture: true });
  host.addEventListener("change", ({ target }) => {
    const { privacy, social } = target.dataset ?? {};
    if (privacy) privacyDraft.set(privacy, target.checked);
    if (social) socialDraft.set(social, target.value);
  }, { signal });
  if (options.socket) {
    options.socket.addEventListener("message", onMessage, { signal });
    options.socket.addEventListener("open", onOpen, { signal });
  } else connect();
  void refresh();
  void loadPeople();
  void loadGroups();
  void loadLeaderboard();
  if (!myId) void api("/api/me").then(data => {
    myId = data.user?.id ?? data.id;
    render();
  }).catch(() => {});

  function dispose() {
    if (signal.aborted) return;
    lifetime.abort();
    options.signal?.removeEventListener("abort", dispose);
    clearInterval(timer);
    clearTimeout(reconnectTimer);
    socket?.close();
    effects.dispose();
    audio.dispose();
    host.innerHTML = "";
  }
  options.signal?.addEventListener("abort", dispose, { once: true });
  return dispose;
}
