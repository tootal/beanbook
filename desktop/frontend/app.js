const { invoke } = window.__TAURI__.core;
const { listen } = window.__TAURI__.event;

const state = {
  appState: null,
  activePanel: null,
  setupLogs: [],
  installing: false,
};

const el = (id) => document.getElementById(id);

function setBadge(kind, text) {
  const b = el("engine-badge");
  b.className = `badge badge-${kind}`;
  b.textContent = text;
  b.title = text;
}

function escapeHtml(s) {
  return String(s ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

function updateTopbar() {
  const s = state.appState;
  const select = el("ledger-select");
  select.innerHTML = "";
  if (!s || s.config.ledgers.length === 0) {
    const opt = document.createElement("option");
    opt.value = "";
    opt.textContent = "尚未添加账本";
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

  for (const [panel, id] of [
    ["check", "btn-check"],
    ["git", "btn-git"],
    ["ledgers", "btn-ledgers"],
    ["settings", "btn-settings"],
  ]) {
    el(id).classList.toggle("active", state.activePanel === panel);
  }

  if (s && s.engine) {
    if (s.engine.status === "ready") {
      const ms = s.engine.total_ms ? ` ${s.engine.total_ms}ms` : "";
      setBadge("ok", `运行中${ms}`);
    } else if (s.engine.status === "starting") {
      setBadge("loading", "启动中…");
    } else if (s.engine.status === "error") {
      setBadge("err", s.engine.message || "启动失败");
    } else {
      setBadge("idle", "未启动");
    }
  }
}

async function showSplash(subtitle = "正在启动 Fava 引擎并加载账本数据…") {
  const s = state.appState;
  const active = s?.config?.ledgers?.find((l) => l.path === s.config.active_ledger);
  el("splash-title").textContent = active ? active.name : "正在打开账本…";
  el("splash-sub").textContent = subtitle;
  setBadge("loading", "启动中…");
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
  el("splash").classList.add("hidden");
  el("overlay-title").textContent = title;
  el("overlay").classList.remove("hidden");
  updateTopbar();
  await invoke("set_overlay_open", { open: true });
}

async function closePanel() {
  state.activePanel = null;
  el("overlay").classList.add("hidden");
  el("splash").classList.add("hidden");
  updateTopbar();
  await invoke("set_overlay_open", { open: false });
}

async function refreshState() {
  state.appState = await invoke("get_state");
  updateTopbar();
}

async function showLedgersPanel(message = "") {
  await refreshState();
  await openPanel("ledgers", "账本管理");
  const cfg = state.appState.config;
  const body = el("overlay-body");
  const itemsHtml = cfg.ledgers.length
    ? cfg.ledgers
        .map((l) => {
          const isActive = l.path === cfg.active_ledger;
          return `
            <div class="ledger-item ${isActive ? "active" : ""}">
              <div class="ledger-meta">
                <div class="ledger-name">${escapeHtml(l.name)} ${isActive ? '<span class="badge badge-ok">当前</span>' : ""}</div>
                <div class="ledger-path">${escapeHtml(l.path)}</div>
                ${l.python_override ? `<div class="muted">指定 Python：${escapeHtml(l.python_override)}</div>` : ""}
              </div>
              <div class="row">
                ${isActive ? "" : `<button class="btn-primary" data-action="activate" data-path="${escapeHtml(l.path)}">打开</button>`}
                <button class="btn-ghost" data-action="open-folder" data-path="${escapeHtml(l.path)}">目录</button>
                <button class="btn-danger" data-action="remove" data-path="${escapeHtml(l.path)}">移除</button>
              </div>
            </div>`;
        })
        .join("")
    : `<div class="muted">还没有配置任何账本。点击上方“添加账本文件”选择你的主 <code>.bean</code> / <code>.beancount</code> 文件。</div>`;

  body.innerHTML = `
    ${message ? `<div class="section"><div class="muted">${escapeHtml(message)}</div></div>` : ""}
    <div class="section">
      <div class="row">
        <button class="btn-primary" id="btn-add-ledger">添加账本文件…</button>
        <span class="muted">会自动从账本目录向上探测 <code>.venv</code> / <code>venv</code>，复用已有环境。</span>
      </div>
    </div>
    <div class="section">
      <div class="section-title">已保存账本</div>
      ${itemsHtml}
    </div>
  `;

  el("btn-add-ledger").addEventListener("click", async () => {
    const added = await invoke("pick_and_add_ledger");
    if (added) {
      await refreshState();
      await startActiveLedgerAndClose();
    }
  });

  body.querySelectorAll("[data-action='activate']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      await invoke("switch_ledger", { path: btn.dataset.path });
      await refreshState();
      await closePanel();
    });
  });

  body.querySelectorAll("[data-action='remove']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      await invoke("remove_ledger", { path: btn.dataset.path });
      await showLedgersPanel("已从列表移除（不会删除本地账本文件）。");
    });
  });

  body.querySelectorAll("[data-action='open-folder']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      await invoke("open_ledger_folder", { path: btn.dataset.path });
    });
  });
}

async function showCheckPanel() {
  await openPanel("check", "bean-check 账本校验");
  const body = el("overlay-body");
  body.innerHTML = `<div class="section"><div class="muted">正在运行 <code>beancount.scripts.check</code>…</div></div>`;
  try {
    const res = await invoke("run_bean_check");
    const statusClass = res.ok ? "badge-ok" : "badge-err";
    const statusText = res.ok ? "校验通过（0 错误）" : `校验失败（退出码 ${res.exit_code}）`;
    const outText = res.output || "无输出。";
    body.innerHTML = `
      <div class="section">
        <div class="row">
          <span class="badge ${statusClass}">${escapeHtml(statusText)}</span>
          <span class="muted">耗时 ${res.duration_ms} ms · ${escapeHtml(res.python_path)}</span>
          <button class="btn-ghost" id="btn-rerun-check">重新校验</button>
        </div>
      </div>
      <div class="section">
        <div class="section-title">校验输出</div>
        <pre class="output">${escapeHtml(outText)}</pre>
      </div>
    `;
    el("btn-rerun-check").addEventListener("click", showCheckPanel);
  } catch (err) {
    body.innerHTML = `<div class="section"><div class="badge badge-err">无法执行校验</div><pre class="output">${escapeHtml(err)}</pre></div>`;
  }
}

async function showGitPanel() {
  await openPanel("git", "Git 同步");
  const body = el("overlay-body");
  body.innerHTML = `<div class="section"><div class="muted">正在读取 Git 状态…</div></div>`;

  const render = (st, actionOutput = "") => {
    body.innerHTML = `
      <div class="section">
        <div class="kv">
          <div class="k">仓库目录</div><div>${escapeHtml(st.repo_dir || "—")}</div>
          <div class="k">状态</div><div>${st.available ? escapeHtml(st.summary || "正常") : escapeHtml(st.message)}</div>
        </div>
        <div class="row">
          <button class="btn-ghost" id="btn-git-refresh" ${!st.available ? "disabled" : ""}>刷新状态</button>
          <button class="btn-primary" id="btn-git-pull" ${!st.available ? "disabled" : ""}>Pull（--ff-only）</button>
          <button class="btn-primary" id="btn-git-push" ${!st.available ? "disabled" : ""}>Push</button>
        </div>
      </div>
      ${st.status_output ? `<div class="section"><div class="section-title">git status -sb</div><pre class="output">${escapeHtml(st.status_output)}</pre></div>` : ""}
      ${actionOutput ? `<div class="section"><div class="section-title">命令输出</div><pre class="output">${escapeHtml(actionOutput)}</pre></div>` : ""}
    `;
    if (st.available) {
      el("btn-git-refresh").addEventListener("click", showGitPanel);
      el("btn-git-pull").addEventListener("click", async () => {
        el("btn-git-pull").disabled = true;
        const out = await invoke("git_pull");
        const latest = await invoke("git_status");
        render(latest, out.output || (out.ok ? "Pull 完成。" : "Pull 失败。"));
      });
      el("btn-git-push").addEventListener("click", async () => {
        el("btn-git-push").disabled = true;
        const out = await invoke("git_push");
        const latest = await invoke("git_status");
        render(latest, out.output || (out.ok ? "Push 完成。" : "Push 失败。"));
      });
    }
  };

  try {
    const st = await invoke("git_status");
    render(st);
  } catch (err) {
    body.innerHTML = `<div class="section"><pre class="output">${escapeHtml(err)}</pre></div>`;
  }
}

async function showSettingsPanel(banner = "") {
  await refreshState();
  await openPanel("settings", "设置与 Python 环境");
  const cfg = state.appState.config;
  const env = await invoke("detect_python_env");
  const body = el("overlay-body");

  const candidatesHtml = env.candidates
    .map((c) => {
      const ok = c.usable;
      const tags = [
        c.has_cheroot ? "cheroot" : "werkzeug兜底",
        c.has_dashboards ? "fava-dashboards" : "无dashboards",
      ].join(" / ");
      return `
        <div class="ledger-item ${c.path === env.selected?.path ? "active" : ""}">
          <div class="ledger-meta">
            <div class="ledger-name">${escapeHtml(c.source)} ${ok ? '<span class="badge badge-ok">可用</span>' : '<span class="badge badge-idle">不可用</span>'}</div>
            <div class="ledger-path">${escapeHtml(c.path)}</div>
            <div class="muted">${ok ? `Python ${escapeHtml(c.python_version || "")} · ${escapeHtml(tags)}` : escapeHtml(c.reason || "缺少 beancount/fava")}</div>
          </div>
        </div>`;
    })
    .join("");

  const startupLogs = await invoke("get_startup_logs");
  const logHtml = state.setupLogs.length
    ? `<pre class="output" id="setup-log">${escapeHtml(state.setupLogs.join("\n"))}</pre>`
    : `<pre class="output hidden" id="setup-log"></pre>`;

  body.innerHTML = `
    ${banner ? `<div class="section"><div class="badge badge-warn">${escapeHtml(banner)}</div></div>` : ""}
    <div class="section">
      <div class="section-title">当前 Python 环境策略</div>
      <div class="muted">
        优先级：账本目录向上 3 层 <code>.venv</code> / <code>venv</code> → 自定义 Python → 系统 PATH Python → Beanbook 托管环境。
      </div>
      <div class="row">
        <input type="text" id="input-custom-python" class="grow" placeholder="可选：手动指定 python.exe 路径" value="${escapeHtml(cfg.custom_python || "")}" />
        <button class="btn-ghost" id="btn-browse-python">浏览…</button>
        <button class="btn-primary" id="btn-save-python">保存</button>
      </div>
      <div class="row">
        <button class="btn-primary" id="btn-install-env" ${state.installing ? "disabled" : ""}>
          ${state.installing ? "正在部署隔离环境…" : "无可用环境时：一键通过 uv 安装独立 Python 3.13 环境"}
        </button>
        <button class="btn-ghost" id="btn-recheck-env">重新检测</button>
      </div>
      ${logHtml}
    </div>

    <div class="section">
      <div class="section-title">环境检测明细</div>
      ${candidatesHtml || '<div class="muted">未检测到任何候选 Python。</div>'}
    </div>

    <div class="section">
      <div class="section-title">窗口与引擎选项</div>
      <label class="checkbox-row">
        <input type="checkbox" id="chk-tray" ${cfg.minimize_to_tray ? "checked" : ""} />
        <span>点击关闭按钮时最小化到系统托盘（右键托盘彻底退出）</span>
      </label>
      <label class="checkbox-row">
        <input type="checkbox" id="chk-poll" ${cfg.poll_watcher ? "checked" : ""} />
        <span>使用轮询模式监听账本变化（推荐，兼容各类同步盘）</span>
      </label>
      <label class="checkbox-row">
        <input type="checkbox" id="chk-autostart" ${cfg.launch_at_startup ? "checked" : ""} />
        <span>开机自动静默启动到系统托盘（日常打开 &lt; 0.1s 秒开）</span>
      </label>
      <div class="row">
        <button class="btn-ghost" id="btn-save-prefs">保存偏好</button>
      </div>
    </div>

    <div class="section">
      <div class="row">
        <div class="section-title grow">启动性能日志</div>
        <button class="btn-ghost" id="btn-refresh-logs">刷新</button>
        <button class="btn-ghost" id="btn-clear-logs">清空</button>
      </div>
      <pre class="output" id="startup-log-view">${escapeHtml(startupLogs || "暂无启动记录。")}</pre>
    </div>
  `;

  el("btn-browse-python").addEventListener("click", async () => {
    const picked = await invoke("pick_python_exe");
    if (picked) el("input-custom-python").value = picked;
  });

  el("btn-save-python").addEventListener("click", async () => {
    await invoke("set_custom_python", {
      path: el("input-custom-python").value.trim() || null,
    });
    await showSettingsPanel("已保存自定义 Python 路径。");
  });

  el("btn-recheck-env").addEventListener("click", () => showSettingsPanel("已重新检测环境。"));

  el("btn-install-env").addEventListener("click", async () => {
    if (state.installing) return;
    state.installing = true;
    state.setupLogs = ["开始准备独立 Python 环境…"];
    el("btn-install-env").disabled = true;
    el("btn-install-env").textContent = "正在部署隔离环境…";
    const logEl = el("setup-log");
    if (logEl) {
      logEl.classList.remove("hidden");
      logEl.textContent = state.setupLogs.join("\n");
    }
    try {
      await invoke("install_managed_env");
      state.setupLogs.push("✓ 部署完成！正在重新检测环境…");
      await refreshState();
      await showSettingsPanel("独立 Python 环境安装成功！");
    } catch (err) {
      state.setupLogs.push(`✗ 安装失败：${err}`);
      if (logEl) logEl.textContent = state.setupLogs.join("\n");
    } finally {
      state.installing = false;
    }
  });

  el("btn-save-prefs").addEventListener("click", async () => {
    await invoke("update_preferences", {
      minimizeToTray: el("chk-tray").checked,
      pollWatcher: el("chk-poll").checked,
      launchAtStartup: el("chk-autostart").checked,
    });
    await showSettingsPanel("偏好设置已保存。");
  });

  el("btn-refresh-logs").addEventListener("click", async () => {
    const latest = await invoke("get_startup_logs");
    el("startup-log-view").textContent = latest || "暂无启动记录。";
  });

  el("btn-clear-logs").addEventListener("click", async () => {
    await invoke("clear_startup_logs");
    el("startup-log-view").textContent = "暂无启动记录。";
  });
}

async function startActiveLedgerAndClose() {
  await refreshState();
  const s = state.appState;
  if (!s.config.active_ledger) {
    await showLedgersPanel("请先添加一个主账本文件（.bean / .beancount）。");
    return;
  }
  const env = await invoke("detect_python_env");
  if (!env.selected) {
    await showSettingsPanel("未找到可用的 Python（需含 beancount 与 fava）。可手动指定或点击一键安装。");
    return;
  }
  await showSplash("正在启动 Fava 引擎并加载账本数据…");
  try {
    await invoke("start_engine");
  } catch (err) {
    await openPanel("error", "引擎启动失败");
    el("overlay-body").innerHTML = `
      <div class="section">
        <div class="badge badge-err">启动失败</div>
        <pre class="output">${escapeHtml(err)}</pre>
        <div class="row">
          <button class="btn-primary" id="btn-retry-start">重试</button>
          <button class="btn-ghost" id="btn-open-settings-err">打开设置</button>
        </div>
      </div>
    `;
    el("btn-retry-start").addEventListener("click", startActiveLedgerAndClose);
    el("btn-open-settings-err").addEventListener("click", () => showSettingsPanel());
  }
}

function wireEvents() {
  el("btn-close-overlay").addEventListener("click", closePanel);
  el("btn-home").addEventListener("click", async () => {
    await closePanel();
    await invoke("navigate_fava_home");
  });
  el("btn-reload").addEventListener("click", async () => {
    state.activePanel = null;
    await showSplash("正在重新加载账本…");
    await invoke("reload_engine");
  });
  el("btn-check").addEventListener("click", showCheckPanel);
  el("btn-git").addEventListener("click", showGitPanel);
  el("btn-ledgers").addEventListener("click", () => showLedgersPanel());
  el("btn-settings").addEventListener("click", () => showSettingsPanel());

  el("ledger-select").addEventListener("change", async (e) => {
    const val = e.target.value;
    if (!val) return;
    state.activePanel = null;
    await showSplash("正在切换并加载账本…");
    await invoke("switch_ledger", { path: val });
    await refreshState();
  });

  listen("engine-status", async (event) => {
    if (!state.appState) await refreshState();
    state.appState.engine = event.payload;
    updateTopbar();
    if (event.payload.status === "starting" && !state.activePanel) {
      await showSplash("正在启动 Fava 引擎并加载账本数据…");
    } else if (event.payload.status === "ready" && !state.activePanel) {
      const ms = event.payload.total_ms ? `（${event.payload.total_ms} ms）` : "";
      el("splash-sub").textContent = `引擎已就绪${ms}，正在呈现看板…`;
      setTimeout(() => {
        if (!state.activePanel && state.appState?.engine?.status === "ready") {
          hideSplash();
        }
      }, 250);
    } else if (event.payload.status === "error" && !state.activePanel) {
      await openPanel("error", "引擎启动失败");
      el("overlay-body").innerHTML = `
        <div class="section">
          <div class="badge badge-err">启动失败</div>
          <pre class="output">${escapeHtml(event.payload.message || "未知错误")}</pre>
          <div class="row">
            <button class="btn-primary" id="btn-retry-ev">重试</button>
            <button class="btn-ghost" id="btn-settings-ev">打开设置</button>
          </div>
        </div>`;
      el("btn-retry-ev").addEventListener("click", startActiveLedgerAndClose);
      el("btn-settings-ev").addEventListener("click", () => showSettingsPanel());
    }
  });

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
    if (event.payload === "ledgers") showLedgersPanel();
    if (event.payload === "settings") showSettingsPanel();
    if (event.payload === "check") showCheckPanel();
    if (event.payload === "git") showGitPanel();
  });
}

async function init() {
  wireEvents();
  await refreshState();
  const s = state.appState;
  if (!s || !s.config.active_ledger) {
    await showLedgersPanel("请先添加一个主账本文件（.bean / .beancount）。");
    return;
  }
  const st = s.engine?.status;
  if (st === "starting") {
    // Rust already launched the engine in parallel with WebView2.
    await showSplash("正在启动 Fava 引擎并加载账本数据…");
    return;
  }
  if (st === "ready") {
    await closePanel();
    return;
  }
  await startActiveLedgerAndClose();
}

init();
