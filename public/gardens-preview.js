import { openGardenGame } from "/v2-games.js";

const host = document.getElementById("garden-host");
const authStatus = document.getElementById("auth-status");
const quickBtn = document.getElementById("btn-quick-register");
const errorBox = document.getElementById("preview-error");
const tabFarm = document.getElementById("tab-farm");
const tabSky = document.getElementById("tab-sky-garden");

let activeMode = new URLSearchParams(location.search).get("game") === "sky-garden" ? "sky-garden" : "farm";
let controller = null;
let currentUser = null;

function showError(msg) {
  errorBox.textContent = msg || "";
  errorBox.hidden = !msg;
}

function updateTabs() {
  tabFarm.classList.toggle("active", activeMode === "farm");
  tabSky.classList.toggle("active", activeMode === "sky-garden");
}

async function mountCurrent() {
  updateTabs();
  if (controller) {
    controller.abort();
    controller = null;
  }
  if (!currentUser) {
    host.innerHTML = "<p>Bấm <strong>Tạo tài khoản thử nhanh</strong> ở góc trên để vào chơi.</p>";
    return;
  }
  controller = new AbortController();
  showError("");
  try {
    await openGardenGame(host, activeMode, { signal: controller.signal });
  } catch (err) {
    showError(err?.message || "Không thể tải trò chơi.");
  }
}

async function checkSession() {
  try {
    const res = await fetch("/api/me", { credentials: "same-origin" });
    if (res.ok) {
      const data = await res.json();
      currentUser = data?.user || data;
      authStatus.textContent = `Đang đăng nhập: ${currentUser.name || currentUser.username || "Thành viên"}`;
      quickBtn.textContent = "Tạo tài khoản khác";
    } else {
      currentUser = null;
      authStatus.textContent = "Chưa đăng nhập";
      quickBtn.textContent = "Tạo tài khoản thử nhanh";
    }
  } catch {
    currentUser = null;
    authStatus.textContent = "Chưa đăng nhập";
  }
  await mountCurrent();
}

quickBtn.addEventListener("click", async () => {
  quickBtn.disabled = true;
  showError("");
  try {
    const suffix = Date.now().toString(36).slice(-6);
    const username = `nongdan_${suffix}`;
    const res = await fetch("/api/register", {
      method: "POST",
      credentials: "same-origin",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        username,
        name: `Nông dân ${suffix}`,
        password: "password123",
        agree18: true,
        acceptPrivacyNotice: true,
      }),
    });
    const body = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(body.error || "Không tạo được tài khoản thử.");
    await checkSession();
  } catch (err) {
    showError(err?.message || "Lỗi đăng ký tài khoản thử.");
  } finally {
    quickBtn.disabled = false;
  }
});

tabFarm.addEventListener("click", () => {
  activeMode = "farm";
  void mountCurrent();
});
tabSky.addEventListener("click", () => {
  activeMode = "sky-garden";
  void mountCurrent();
});

void checkSession();
