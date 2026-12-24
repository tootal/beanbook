import { el, state, t } from "../api/state.js";

function setBadge(kind, text) {
  const b = el("engine-badge");
  if (!b) return;
  b.className = `badge badge-${kind}`;
  b.textContent = text;
  b.title = text;
}

export function updateTopbar() {
  const s = state.appState;
  const select = el("ledger-select");
  if (!select) return;
  select.innerHTML = "";

  if (!s || s.config.ledgers.length === 0) {
    const opt = document.createElement("option");
    opt.value = "";
    opt.textContent = t("尚未添加账本", "No ledger yet");
    select.appendChild(opt);
  } else {
    for (const item of s.config.ledgers) {
      const opt = document.createElement("option");
      opt.value = item.path;
      opt.textContent = item.name;
      if (item.path === s.config.active_ledger) {
        opt.selected = true;
      }
      select.appendChild(opt);
    }
  }

  const homeBtn = el("btn-home");
  const reloadBtn = el("btn-reload");
  if (homeBtn) homeBtn.textContent = t("首页", "Home");
  if (reloadBtn) reloadBtn.textContent = t("重载", "Reload");

  const activeRemote = s?.config?.active_remote_id
    ? (s.config.remote_servers || []).find((r) => r.id === s.config.active_remote_id)
    : null;
  if (activeRemote) {
    setBadge("ok", t(`远程: ${activeRemote.name}`, `Remote: ${activeRemote.name}`));
  } else if (s && s.engine) {
    if (s.engine.status === "ready") {
      const ms = s.engine.total_ms ? ` ${s.engine.total_ms}ms` : "";
      setBadge("ok", t(`运行中${ms}`, `Running${ms}`));
    } else if (s.engine.status === "starting") {
      setBadge("loading", t("启动中…", "Starting…"));
    } else if (s.engine.status === "error") {
      setBadge("err", s.engine.message || t("启动失败", "Failed"));
    } else {
      setBadge("idle", t("未启动", "Idle"));
    }
  }
}
