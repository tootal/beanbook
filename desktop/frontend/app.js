import { applyTheme, el, escapeHtml, state, t } from "./api/state.js";
import { invoke, listen } from "./api/tauri.js";
import {
  getSidebarViewItems,
  matchSidebarNavId,
  renderSidebar,
  syncSidebarActiveHighlight,
} from "./components/sidebar.js";
import { updateTopbar } from "./components/topbar.js";
import { showBackupPanel } from "./panels/backup.js";
import { showCheckPanel } from "./panels/check.js";
import { showDocumentsPanel } from "./panels/documents.js";
import { showGitPanel } from "./panels/git.js";
import { showLedgersPanel } from "./panels/ledgers.js";
import { showQuickAddPanel } from "./panels/quickadd.js";
import { showRemotePanel } from "./panels/remote.js";
import { showScriptsPanel } from "./panels/scripts.js";
import { showSettingsPanel } from "./panels/settings.js";
import { showSharingPanel } from "./panels/sharing.js";

function renderChrome() {
  updateTopbar();
  renderSidebar({
    onNavigate: handleNavigate,
    onToggleCollapse: async (collapsed) => {
      await invoke("set_sidebar_collapsed", { collapsed });
      if (state.appState) state.appState.config.sidebar_collapsed = collapsed;
      renderChrome();
    },
  });
  const closeBtn = el("btn-close-overlay");
  if (closeBtn) closeBtn.textContent = t("返回账本", "Back to Ledger");
}

async function showSplash(subtitle = t("正在启动 Fava 引擎并加载账本数据…", "Starting Fava engine…")) {
  const s = state.appState;
  const active = s?.config?.ledgers?.find((l) => l.path === s.config.active_ledger);
  el("splash-title").textContent = active ? active.name : t("正在打开账本…", "Opening ledger…");
  el("splash-sub").textContent = subtitle;
  const b = el("engine-badge");
  if (b) {
    b.className = "badge badge-loading";
    b.textContent = t("启动中…", "Starting…");
    b.title = b.textContent;
  }
  el("overlay").classList.add("hidden");
  el("splash").classList.remove("hidden");
  await invoke("set_overlay_open", { open: true });
}

async function hideSplash() {
  el("splash").classList.add("hidden");
  if (!state.activePanel) {
    await invoke("set_overlay_open", { open: false });
  }
}

async function openPanel(panel, title) {
  state.activePanel = panel;
  state.activeNav = `panel:${panel}`;
  el("splash").classList.add("hidden");
  el("overlay-title").textContent = title;
  el("overlay").classList.remove("hidden");
  renderChrome();
  await invoke("set_overlay_open", { open: true });
}

async function closePanel() {
  state.activePanel = null;
  if (state.activeNav && state.activeNav.startsWith("panel:")) {
    const defaultReport = state.appState?.config?.default_report || "";
    state.activeNav =
      state.currentFavaPath !== null
        ? matchSidebarNavId(state.currentFavaPath, getSidebarViewItems(), defaultReport)
        : null;
  }
  el("overlay").classList.add("hidden");
  el("splash").classList.add("hidden");
  renderChrome();
  await invoke("set_overlay_open", { open: false });
}

function applyFavaLocation(subpath) {
  if (subpath === null || subpath === undefined) return;
  const normalized = String(subpath);
  const changed = state.currentFavaPath !== normalized;
  state.currentFavaPath = normalized;
  if (state.activePanel) return;
  const defaultReport = state.appState?.config?.default_report || "";
  const matched = matchSidebarNavId(normalized, getSidebarViewItems(), defaultReport);
  if (changed || state.activeNav !== matched) {
    state.activeNav = matched;
    syncSidebarActiveHighlight();
  }
}

async function pollFavaLocationOnce() {
  if (document.visibilityState === "hidden") return;
  if (state.activePanel) return;
  if (state.appState?.engine?.status !== "ready") return;
  try {
    const subpath = await invoke("get_fava_current_target");
    if (subpath !== null && subpath !== undefined) {
      applyFavaLocation(subpath);
    }
  } catch {
    // ignore transient webview read errors
  }
}

async function refreshState() {
  state.appState = await invoke("get_state");
  applyTheme(state.appState?.config?.theme || "system");
  renderChrome();
}

async function refreshDueCount() {
  try {
    const res = await invoke("templates_due");
    state.dueCount = (res?.due || []).length;
  } catch {
    state.dueCount = 0;
  }
  renderChrome();
}

const ctx = {
  refreshState,
  refreshDueCount,
  openPanel,
  closePanel,
  renderChrome,
  startActiveLedgerAndClose,
};

async function handleNavigate(target) {
  if (target === "fava:home") {
    const items = getSidebarViewItems();
    const home = items.find((it) => it.builtin === "home" && !it.path);
    state.activeNav = home ? `nav:${home.id}` : null;
    await closePanel();
    await invoke("navigate_fava_home");
    setTimeout(pollFavaLocationOnce, 300);
    return;
  }
  if (target.startsWith("nav:")) {
    const id = target.slice("nav:".length);
    const item = getSidebarViewItems().find((it) => it.id === id);
    if (!item) return;
    state.activeNav = target;
    await closePanel();
    if (item.builtin === "home" && !item.path) {
      await invoke("navigate_fava_home");
    } else {
      await invoke("navigate_fava_path", { subpath: item.path });
    }
    setTimeout(pollFavaLocationOnce, 300);
    return;
  }
  if (target.startsWith("fava:")) {
    const subpath = target.slice("fava:".length);
    state.activeNav = target;
    await closePanel();
    await invoke("navigate_fava_path", { subpath });
    setTimeout(pollFavaLocationOnce, 300);
    return;
  }
  if (target === "panel:quickadd") return showQuickAddPanel(ctx);
  if (target === "panel:check") return showCheckPanel(ctx);
  if (target === "panel:scripts") return showScriptsPanel(ctx);
  if (target === "panel:documents") return showDocumentsPanel(ctx);
  if (target === "panel:git") return showGitPanel(ctx);
  if (target === "panel:remote") return showRemotePanel(ctx);
  if (target === "panel:backup") return showBackupPanel(ctx);
  if (target === "panel:sharing") return showSharingPanel(ctx);
  if (target === "panel:ledgers") return showLedgersPanel(ctx);
  if (target === "panel:settings") return showSettingsPanel(ctx);
}

async function showErrorPanel(err) {
  await openPanel("error", t("引擎启动失败", "Engine Failed to Start"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");
  body.innerHTML = `
    <div class="section">
      <div class="badge badge-err">${escapeHtml(t("启动失败", "Failed"))}</div>
      <pre class="output">${escapeHtml(err)}</pre>
      <div class="row">
        <button class="btn-primary" id="btn-retry-start">${escapeHtml(t("重试", "Retry"))}</button>
        <button class="btn-ghost" id="btn-open-settings-err">${escapeHtml(t("打开设置", "Open Settings"))}</button>
      </div>
    </div>
  `;
  el("btn-retry-start").addEventListener("click", startActiveLedgerAndClose);
  el("btn-open-settings-err").addEventListener("click", () => showSettingsPanel(ctx, "python"));
}

async function startActiveLedgerAndClose() {
  await refreshState();
  const s = state.appState;
  if (!s.config.active_ledger) {
    await showLedgersPanel(ctx, t("请先添加一个主账本文件（.bean / .beancount）。", "Please add a main ledger file (.bean / .beancount) first."));
    return;
  }
  const env = await invoke("detect_python_env");
  if (!env.selected) {
    await showSettingsPanel(ctx, "python", t("未找到可用的 Python（需含 beancount 与 fava）。可手动指定或点击一键安装。", "No usable Python found (needs beancount and fava)."));
    return;
  }
  state.activePanel = null;
  await showSplash();
  try {
    await invoke("start_engine");
  } catch (err) {
    await showErrorPanel(err);
  }
}

function wireEvents() {
  el("btn-close-overlay").addEventListener("click", closePanel);
  el("btn-home").addEventListener("click", () => handleNavigate("fava:home"));
  el("btn-reload").addEventListener("click", async () => {
    state.activePanel = null;
    await showSplash(t("正在重新加载账本…", "Reloading ledger…"));
    await invoke("reload_engine");
  });

  el("ledger-select").addEventListener("change", async (e) => {
    const val = e.target.value;
    if (!val) return;
    state.activePanel = null;
    await showSplash(t("正在切换并加载账本…", "Switching ledger…"));
    await invoke("switch_ledger", { path: val });
    await refreshState();
  });

  document.addEventListener("keydown", async (e) => {
    if (e.ctrlKey && e.key === ",") {
      e.preventDefault();
      if (state.activePanel === "settings") {
        await closePanel();
      } else {
        await showSettingsPanel(ctx);
      }
      return;
    }
    if (e.ctrlKey && !e.shiftKey && e.key.toLowerCase() === "r") {
      e.preventDefault();
      state.activePanel = null;
      await showSplash(t("正在重新加载账本…", "Reloading ledger…"));
      await invoke("reload_engine");
      return;
    }
    if (e.ctrlKey && e.shiftKey && e.key.toLowerCase() === "n") {
      e.preventDefault();
      await showQuickAddPanel(ctx);
      return;
    }
    if (e.ctrlKey && e.shiftKey && e.key.toLowerCase() === "c") {
      e.preventDefault();
      await showCheckPanel(ctx);
      return;
    }
    if (e.key === "Escape" && state.activePanel) {
      e.preventDefault();
      await closePanel();
    }
  });

  listen("engine-status", async (event) => {
    if (!state.appState) await refreshState();
    state.appState.engine = event.payload;
    renderChrome();
    if (event.payload.status === "starting" && !state.activePanel) {
      await showSplash();
    } else if (event.payload.status === "ready" && !state.activePanel) {
      const ms = event.payload.total_ms ? `（${event.payload.total_ms} ms）` : "";
      el("splash-sub").textContent = t(`引擎已就绪${ms}，正在呈现看板…`, `Engine ready${ms}…`);
      invoke("get_sidebar_navigation")
        .then((nav) => {
          if (state.appState) {
            state.appState.navigation = nav;
            renderChrome();
          }
        })
        .catch(() => {});
      setTimeout(() => {
        if (!state.activePanel && state.appState?.engine?.status === "ready") {
          hideSplash();
          invoke("sync_fava_theme").catch(() => {});
          refreshDueCount();
          pollFavaLocationOnce();
        }
      }, 250);
    } else if (event.payload.status === "error" && !state.activePanel) {
      await showErrorPanel(event.payload.message || t("未知错误", "Unknown error"));
    }
  });

  listen("fava-location-changed", (event) => {
    applyFavaLocation(event.payload);
  });

  setInterval(pollFavaLocationOnce, 700);

  listen("setup-log", (event) => {
    const line = String(event.payload ?? "");
    state.setupLogs.push(line);
    if (state.setupLogs.length > 400) state.setupLogs.shift();
    const logEl = el("setup-log");
    if (logEl) {
      logEl.classList.remove("hidden");
      logEl.textContent = state.setupLogs.join("\n");
      logEl.scrollTop = logEl.scrollHeight;
    }
  });

  listen("open-panel", (event) => {
    if (event.payload === "quickadd") showQuickAddPanel(ctx);
    if (event.payload === "scripts") showScriptsPanel(ctx);
    if (event.payload === "documents") showDocumentsPanel(ctx);
    if (event.payload === "ledgers") showLedgersPanel(ctx);
    if (event.payload === "settings") showSettingsPanel(ctx);
    if (event.payload === "check") showCheckPanel(ctx);
    if (event.payload === "git") showGitPanel(ctx);
    if (event.payload === "remote") showRemotePanel(ctx);
    if (event.payload === "backup") showBackupPanel(ctx);
    if (event.payload === "sharing") showSharingPanel(ctx);
  });
}

async function init() {
  wireEvents();
  await refreshState();
  const s = state.appState;
  if (!s || !s.config.active_ledger) {
    await showLedgersPanel(ctx, t("请先添加一个主账本文件（.bean / .beancount）。", "Please add a main ledger file (.bean / .beancount) first."));
    return;
  }
  const st = s.engine?.status;
  if (st === "starting") {
    await showSplash();
    return;
  }
  if (st === "ready") {
    await closePanel();
    invoke("sync_fava_theme").catch(() => {});
    refreshDueCount();
    pollFavaLocationOnce();
    return;
  }
  await startActiveLedgerAndClose();
}

init();
