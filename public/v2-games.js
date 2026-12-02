const games = { farm: "Nông trại", "sky-garden": "Vườn mây" };
const launchLabel = "Nông trại & Vườn mây";
const appOrigin = "https://app.kinnect.io.vn";
const gardenPath = /^\/games\/(farm|sky-garden)$/;
const webPath = /^\/(?:index\.html|v2(?:\/|\.html)?)?$/;
const authWall = ".auth-mode, .auth-wall, .auth-shell, .native-auth-shell";
const navigation = "nav.side, .top-actions, nav.bottom";
const gardenCopy = ".v2-bubble > p, .post-copy";
const sproutIcon = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 21v-8m0 3C5 16 3 12 3 8c5 0 9 2 9 8Zm0-3c0-5 4-8 9-8 0 5-3 8-9 8Z"/></svg>';

export function parseGardenDeepLink(rawUrl) {
  if (typeof rawUrl !== "string" || !rawUrl) return null;
  let url;
  try { url = new URL(rawUrl, appOrigin); } catch { return null; }
  if (!["http:", "https:"].includes(url.protocol) || url.username || url.password) return null;
  const modes = url.searchParams.getAll("garden");
  const gameId = gardenPath.exec(url.pathname)?.[1] ??
    (webPath.test(url.pathname) && modes.length === 1 ? modes[0] : null);
  const visits = url.searchParams.getAll("visit");
  if (!Object.hasOwn(games, gameId) || visits.length > 1 ||
      (visits.length === 1 && !/^[A-Za-z0-9_-]{1,96}$/.test(visits[0]))) return null;
  return { gameId, visitOwnerId: visits[0] ?? null };
}

export function loadGardenStyles(document) {
  const href = "/v2-gardens.css";
  const links = document.head.querySelectorAll?.('link[rel="stylesheet"]') ?? [];
  if (document.getElementById("kn-gardens-css") || Array.from(links).some(link =>
    link.href.split("?")[0] === new URL(href, document.baseURI).href.split("?")[0])) return;
  const link = document.createElement("link");
  link.id = "kn-gardens-css";
  link.rel = "stylesheet";
  link.href = href;
  link.addEventListener("error", () => link.remove(), { once: true });
  document.head.appendChild(link);
}

export async function openGardenGame(host, gameId, options = {}) {
  if (gameId !== "farm" && gameId !== "sky-garden") return;
  const { mountGarden } = await import("./v2-gardens.js");
  if (!options.signal?.aborted) return mountGarden(host, gameId, options);
}

function button(document, className, label) {
  const element = document.createElement("button");
  element.type = "button";
  element.className = className;
  element.textContent = label;
  return element;
}

function appGardenLink(raw, location) {
  if (!raw?.includes("/games/")) return null;
  let url;
  try { url = new URL(raw, location.href); } catch { return null; }
  return (url.origin === location.origin || url.origin === appOrigin) && gardenPath.test(url.pathname)
    ? parseGardenDeepLink(url.href) : null;
}

function linkGardenCopy(copy, location) {
  for (const paragraph of copy) {
    for (const node of Array.from(paragraph.childNodes)) {
      if (node.nodeType !== 3 || !node.data.includes("/games/")) continue;
      const parts = node.data.split(/(\s+)/);
      const links = parts.map(part => appGardenLink(part, location));
      if (!links.some(Boolean)) continue;
      const document = paragraph.ownerDocument;
      node.replaceWith(...parts.map((part, index) => {
        if (!links[index]) return document.createTextNode(part);
        const link = document.createElement("a");
        link.href = part;
        link.textContent = part;
        return link;
      }));
    }
  }
}

export function bootstrapGardens(root, { openGame = openGardenGame } = {}) {
  const document = root.ownerDocument;
  const view = document.defaultView;
  let initialLink = parseGardenDeepLink(view.location.href);
  let session, shell;

  const loggedIn = () => !root.querySelector(authWall) && root.querySelector(navigation);

  function closeShell(restore = true) {
    if (!shell) return;
    const { overlay, opener, controller, dispose } = shell;
    shell = undefined;
    if (restore && session) session.attempt++;
    dispose?.();
    controller.abort();
    overlay.remove();
    root.inert = false;
    if (restore) {
      const fallback = root.querySelector(".garden-top-launch") ?? root.querySelector(".garden-nav-launch");
      (opener?.isConnected ? opener : fallback)?.focus({ preventScroll: true });
    }
  }

  function availability(current, gameId) {
    if (!current.probes.has(gameId)) {
      const request = view.fetch(`/api/games/gardens/${gameId}/me`, {
        credentials: "same-origin", cache: "no-store", signal: current.signal,
      }).then(response => response.status).catch(() => 0);
      current.probes.set(gameId, request);
    }
    return current.probes.get(gameId);
  }

  async function showGarden({ gameId, visitOwnerId = null }, opener) {
    const current = session;
    if (!current?.gameId) return;
    const attempt = ++current.attempt;
    if (await availability(current, gameId) !== 200 || current !== session ||
        attempt !== current.attempt || !loggedIn()) return;
    const returnFocus = shell?.opener ?? opener ?? document.activeElement;
    closeShell(false);
    loadGardenStyles(document);
    const overlay = document.createElement("div");
    overlay.className = "garden-shell-overlay";
    overlay.setAttribute("role", "dialog");
    overlay.setAttribute("aria-modal", "true");
    overlay.setAttribute("aria-label", "Nông trại và Khu vườn trên mây");
    const bar = document.createElement("div");
    bar.className = "garden-shell-bar";
    const back = button(document, "garden-shell-back", "← Quay lại Kinnect");
    const host = document.createElement("div");
    host.className = "garden-shell-host";
    bar.append(back);
    overlay.append(bar, host);
    const controller = new AbortController();
    const { signal } = controller;
    const activeShell = { overlay, opener: returnFocus, controller };
    shell = activeShell;
    back.addEventListener("click", () => closeShell());
    document.addEventListener("keydown", event => {
      if (event.key !== "Escape") return;
      event.preventDefault();
      event.stopPropagation();
      closeShell();
    }, { capture: true, signal });
    document.body.append(overlay);
    root.inert = true;
    back.focus();

    const otherGame = gameId === "farm" ? "sky-garden" : "farm";
    void availability(current, otherGame).then(status => {
      if (status !== 200 || signal.aborted) return;
      const switcher = button(document, "garden-shell-back", games[otherGame]);
      switcher.addEventListener("click", () => void showGarden({ gameId: otherGame }));
      bar.append(switcher);
    });
    try {
      const cleanup = await openGame(host, gameId, { visitOwnerId, signal });
      const dispose = typeof cleanup === "function" ? cleanup : cleanup?.dispose?.bind(cleanup);
      if (signal.aborted) dispose?.();
      else activeShell.dispose = dispose;
    } catch {
      if (!signal.aborted) {
        host.textContent = "Không mở được khu vườn. Vui lòng thử lại.";
        host.setAttribute("role", "alert");
      }
    }
  }

  function inject(target, before, className, compact = false) {
    if (!target || target.querySelector("." + className)) return;
    const launch = button(document, "cursor-interaction " + className + (compact ? " icon" : ""), launchLabel);
    launch.setAttribute("aria-haspopup", "dialog");
    launch.setAttribute("aria-label", launchLabel);
    launch.title = launchLabel;
    launch.innerHTML = compact ? sproutIcon : sproutIcon + `<span>${launchLabel}</span>`;
    launch.addEventListener("click", () => {
      if (session?.gameId) void showGarden({ gameId: session.gameId }, launch);
    });
    target.insertBefore(launch, target.querySelector(before));
  }

  function sync() {
    if (!loggedIn()) {
      session?.abort();
      session = undefined;
      closeShell(false);
      return;
    }
    if (!session) {
      const controller = new AbortController();
      const current = { signal: controller.signal, abort: () => controller.abort(), probes: new Map(), attempt: 0 };
      session = current;
      void (async () => {
        const farm = await availability(current, "farm");
        if (current.signal.aborted) return;
        if (farm === 200) current.gameId = "farm";
        else if (farm === 404 && await availability(current, "sky-garden") === 200) current.gameId = "sky-garden";
        if (current !== session || !current.gameId || !loggedIn()) return;
        loadGardenStyles(document);
        sync();
        linkGardenCopy(root.querySelectorAll(gardenCopy), view.location);
        const link = initialLink;
        initialLink = null;
        if (link) void showGarden(link);
      })();
    }
    if (!session.gameId) return;
    inject(root.querySelector("nav.side"), 'button.primary[data-value="studio"]', "garden-nav-launch");
    inject(root.querySelector(".top-actions"), ".account-button, .pc-account-menu", "garden-top-launch", true);
  }

  new view.MutationObserver(records => {
    sync();
    if (!session?.gameId) return;
    const copy = new Set();
    for (const { target, addedNodes } of records) {
      const paragraph = target.closest?.(gardenCopy);
      if (paragraph) copy.add(paragraph);
      for (const node of addedNodes) {
        if (node.matches?.(gardenCopy)) copy.add(node);
        node.querySelectorAll?.(gardenCopy).forEach(paragraph => copy.add(paragraph));
      }
    }
    linkGardenCopy(copy, view.location);
  }).observe(root, { childList: true, subtree: true });

  document.addEventListener("click", event => {
    if (!session?.gameId || !loggedIn() || event.defaultPrevented ||
        event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    const origin = event.target.closest?.("[data-garden-link], a[href]");
    if (!origin || !root.contains(origin) || origin.hasAttribute("download")) return;
    const link = appGardenLink(origin.dataset.gardenLink || origin.getAttribute("href"), view.location);
    if (!link) return;
    event.preventDefault();
    void showGarden(link, origin);
  }, { capture: true });
  sync();
}

if (typeof window !== "undefined" && typeof document !== "undefined" && document.getElementById("kn")) {
  bootstrapGardens(document.getElementById("kn"));
}
