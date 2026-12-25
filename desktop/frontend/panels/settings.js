import { applyTheme, el, escapeHtml, formatBytes, state, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";

const REPORT_OPTIONS = [
  { value: "", zh: "Fava 默认首页", en: "Default Fava home" },
  { value: "balance_sheet/", zh: "资产负债表", en: "Balance sheet" },
  { value: "income_statement/", zh: "损益表", en: "Income statement" },
  { value: "journal/", zh: "流水明细", en: "Journal" },
  { value: "holdings/", zh: "持仓总览", en: "Holdings" },
  { value: "extension/FavaDashboards/", zh: "仪表盘 (FavaDashboards)", en: "Dashboards (FavaDashboards)" },
];

function settingsTabs() {
  return [
    { id: "general", zh: "常规与外观", en: "General" },
    { id: "python", zh: "Python 环境", en: "Python Env" },
    { id: "storage", zh: "存储与缓存", en: "Storage" },
    { id: "diagnostics", zh: "诊断日志", en: "Diagnostics" },
    { id: "about", zh: "关于与许可", en: "About" },
  ];
}

function filterLogLines(text, level) {
  if (!text) return "";
  if (level === "ALL") return text;
  const tag = `[${level}]`;
  return text
    .split("\n")
    .filter((line) => line.includes(tag))
    .join("\n");
}

async function renderGeneralPane(pane, ctx, banner) {
  const cfg = state.appState.config;
  const reportOptionsHtml = REPORT_OPTIONS.map(
    (opt) =>
      `<option value="${escapeHtml(opt.value)}" ${cfg.default_report === opt.value ? "selected" : ""}>${escapeHtml(t(opt.zh, opt.en))}</option>`
  ).join("");
  const isCustomReport = cfg.default_report && !REPORT_OPTIONS.some((o) => o.value === cfg.default_report);

  pane.innerHTML = `
    ${banner ? `<div><span class="badge badge-ok">${escapeHtml(banner)}</span></div>` : ""}
    <div class="section">
      <div class="section-title">${escapeHtml(t("外观与语言", "Appearance & Language"))}</div>
      <div class="grid-2">
        <div class="field">
          <label>${escapeHtml(t("界面主题", "Theme"))}</label>
          <select class="control" id="pref-theme">
            <option value="system" ${cfg.theme === "system" ? "selected" : ""}>${escapeHtml(t("跟随系统", "System"))}</option>
            <option value="light" ${cfg.theme === "light" ? "selected" : ""}>${escapeHtml(t("浅色", "Light"))}</option>
            <option value="dark" ${cfg.theme === "dark" ? "selected" : ""}>${escapeHtml(t("深色", "Dark"))}</option>
          </select>
        </div>
        <div class="field">
          <label>${escapeHtml(t("界面语言", "Language"))}</label>
          <select class="control" id="pref-lang">
            <option value="zh-CN" ${cfg.language !== "en" ? "selected" : ""}>简体中文</option>
            <option value="en" ${cfg.language === "en" ? "selected" : ""}>English</option>
          </select>
        </div>
      </div>
    </div>

    <div class="section">
      <div class="section-title">${escapeHtml(t("默认报表", "Default Report"))}</div>
      <div class="field">
        <label>${escapeHtml(t("打开账本或点击“首页”时默认跳转的 Fava 页面", "Initial Fava page when opening a ledger"))}</label>
        <select class="control" id="pref-report-select">
          ${reportOptionsHtml}
          <option value="__custom__" ${isCustomReport ? "selected" : ""}>${escapeHtml(t("自定义子路径…", "Custom subpath…"))}</option>
        </select>
      </div>
      <div class="field ${isCustomReport ? "" : "hidden"}" id="pref-report-custom-wrap">
        <label>${escapeHtml(t("自定义路径（如 extension/MyPlugin/）", "Custom subpath"))}</label>
        <input type="text" id="pref-report-custom" value="${escapeHtml(isCustomReport ? cfg.default_report : "")}" />
      </div>
    </div>

    <div class="section">
      <div class="section-title">${escapeHtml(t("窗口与引擎行为", "Window & Engine"))}</div>
      <label class="checkbox-row">
        <input type="checkbox" id="chk-tray" ${cfg.minimize_to_tray ? "checked" : ""} />
        <span>${escapeHtml(t("点击关闭按钮时最小化到系统托盘（右键托盘彻底退出）", "Minimize to system tray on close"))}</span>
      </label>
      <label class="checkbox-row">
        <input type="checkbox" id="chk-poll" ${cfg.poll_watcher ? "checked" : ""} />
        <span>${escapeHtml(t("使用轮询模式监听账本变化（推荐，兼容各类同步盘）", "Use polling file watcher (recommended for synced folders)"))}</span>
      </label>
      <label class="checkbox-row">
        <input type="checkbox" id="chk-fixed-port" ${cfg.fixed_port !== false ? "checked" : ""} />
        <span>${escapeHtml(t("优先使用固定本地端口 18500（复用 WebView2 缓存，加快启动）", "Prefer fixed loopback port 18500 (faster cached reloads)"))}</span>
      </label>
      <label class="checkbox-row">
        <input type="checkbox" id="chk-autostart" ${cfg.launch_at_startup ? "checked" : ""} />
        <span>${escapeHtml(t("开机自动静默启动到系统托盘（日常打开可实现秒开）", "Launch silently to tray at Windows startup"))}</span>
      </label>
    </div>

    <div class="section">
      <div class="section-title">${escapeHtml(t("键盘快捷键", "Keyboard Shortcuts"))}</div>
      <div class="kv">
        <div class="k"><code>Ctrl+,</code></div><div>${escapeHtml(t("打开 / 关闭设置中心", "Open / close Settings"))}</div>
        <div class="k"><code>Ctrl+R</code></div><div>${escapeHtml(t("重新加载当前账本引擎", "Reload ledger engine"))}</div>
        <div class="k"><code>Ctrl+Shift+N</code></div><div>${escapeHtml(t("打开快速记账", "Open Quick Add"))}</div>
        <div class="k"><code>Ctrl+Shift+C</code></div><div>${escapeHtml(t("运行 bean-check 校验", "Run bean-check"))}</div>
        <div class="k"><code>Esc</code></div><div>${escapeHtml(t("关闭当前面板并返回账本", "Close panel and return to ledger"))}</div>
      </div>
    </div>

    <div class="row">
      <button class="btn-primary" id="btn-save-prefs">${escapeHtml(t("保存偏好设置", "Save Preferences"))}</button>
    </div>
  `;

  el("pref-report-select").addEventListener("change", (e) => {
    el("pref-report-custom-wrap").classList.toggle("hidden", e.target.value !== "__custom__");
  });

  el("pref-theme").addEventListener("change", (e) => {
    applyTheme(e.target.value);
  });

  el("btn-save-prefs").addEventListener("click", async () => {
    const sel = el("pref-report-select").value;
    const defaultReport = sel === "__custom__" ? el("pref-report-custom").value.trim() : sel;
    const prefs = {
      minimize_to_tray: el("chk-tray").checked,
      poll_watcher: el("chk-poll").checked,
      launch_at_startup: el("chk-autostart").checked,
      fixed_port: el("chk-fixed-port").checked,
      theme: el("pref-theme").value,
      language: el("pref-lang").value,
      default_report: defaultReport,
    };
    await invoke("update_preferences", { prefs });
    await ctx.refreshState();
    applyTheme(prefs.theme);
    ctx.renderChrome();
    await showSettingsPanel(ctx, "general", t("偏好设置已保存。", "Preferences saved."));
  });
}

async function renderPythonPane(pane, ctx, banner) {
  const cfg = state.appState.config;
  pane.innerHTML = `<div class="muted">${escapeHtml(t("正在检测 Python 环境…", "Detecting Python environments…"))}</div>`;
  const env = await invoke("detect_python_env");

  const candidatesHtml = env.candidates
    .map((c) => {
      const ok = c.usable;
      const tags = [
        c.has_cheroot ? "cheroot" : t("werkzeug兜底", "werkzeug fallback"),
        c.has_dashboards ? "fava-dashboards" : t("无dashboards", "no dashboards"),
      ].join(" / ");
      return `
        <div class="ledger-item ${c.path === env.selected?.path ? "active" : ""}">
          <div class="ledger-head">
            <div class="ledger-meta">
              <div class="ledger-name">${escapeHtml(c.source)} <span class="badge ${ok ? "badge-ok" : "badge-idle"}">${escapeHtml(ok ? t("可用", "Usable") : t("不可用", "Unavailable"))}</span></div>
              <div class="ledger-path">${escapeHtml(c.path)}</div>
              <div class="muted">${ok ? `Python ${escapeHtml(c.python_version || "")} · ${escapeHtml(tags)}` : escapeHtml(c.reason || t("缺少 beancount/fava", "Missing beancount/fava"))}</div>
            </div>
          </div>
        </div>`;
    })
    .join("");

  const logHtml = state.setupLogs.length
    ? `<pre class="output" id="setup-log">${escapeHtml(state.setupLogs.join("\n"))}</pre>`
    : `<pre class="output hidden" id="setup-log"></pre>`;

  pane.innerHTML = `
    ${banner ? `<div><span class="badge badge-warn">${escapeHtml(banner)}</span></div>` : ""}
    <div class="section">
      <div class="section-title">${escapeHtml(t("Python 环境策略", "Python Resolution"))}</div>
      <div class="muted">
        ${escapeHtml(t("优先级：账本目录向上 3 层 .venv / venv → 账本专属 / 全局自定义 Python → 系统 PATH Python → Beanbook 托管环境。", "Priority: ledger .venv/venv (up to 3 levels) → override/custom Python → PATH → managed env."))}
      </div>
      <div class="row">
        <input type="text" id="input-custom-python" class="grow" placeholder="${escapeHtml(t("可选：手动指定 python.exe 路径", "Optional: custom python.exe path"))}" value="${escapeHtml(cfg.custom_python || "")}" />
        <button class="btn-ghost" id="btn-browse-python">${escapeHtml(t("浏览…", "Browse…"))}</button>
        <button class="btn-primary" id="btn-save-python">${escapeHtml(t("保存", "Save"))}</button>
      </div>
      <div class="row">
        <button class="btn-primary" id="btn-install-env" ${state.installing ? "disabled" : ""}>
          ${escapeHtml(state.installing ? t("正在部署隔离环境…", "Installing…") : t("无可用环境时：一键通过 uv 安装 Python 3.13 环境", "Install isolated Python 3.13 via uv"))}
        </button>
        <button class="btn-ghost" id="btn-recheck-env">${escapeHtml(t("重新检测", "Re-detect"))}</button>
      </div>
      ${logHtml}
    </div>
    <div class="section">
      <div class="section-title">${escapeHtml(t("检测明细", "Detected Candidates"))}</div>
      ${candidatesHtml || `<div class="muted">${escapeHtml(t("未检测到任何候选 Python。", "No Python candidates found."))}</div>`}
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
    await ctx.refreshState();
    await showSettingsPanel(ctx, "python", t("已保存自定义 Python 路径。", "Custom Python path saved."));
  });

  el("btn-recheck-env").addEventListener("click", () =>
    showSettingsPanel(ctx, "python", t("已重新检测环境。", "Environment refreshed."))
  );

  el("btn-install-env").addEventListener("click", async () => {
    if (state.installing) return;
    state.installing = true;
    state.setupLogs = [t("开始准备独立 Python 环境…", "Preparing isolated Python environment…")];
    const btn = el("btn-install-env");
    btn.disabled = true;
    btn.textContent = t("正在部署隔离环境…", "Installing…");
    const logEl = el("setup-log");
    if (logEl) {
      logEl.classList.remove("hidden");
      logEl.textContent = state.setupLogs.join("\n");
    }
    try {
      await invoke("install_managed_env");
      state.setupLogs.push(t("✓ 部署完成！正在重新检测环境…", "✓ Done! Re-detecting…"));
      await ctx.refreshState();
      await showSettingsPanel(ctx, "python", t("独立 Python 环境安装成功！", "Managed environment installed."));
    } catch (err) {
      state.setupLogs.push(`✗ ${err}`);
      if (logEl) logEl.textContent = state.setupLogs.join("\n");
    } finally {
      state.installing = false;
    }
  });
}

async function renderStoragePane(pane, ctx, banner) {
  pane.innerHTML = `<div class="muted">${escapeHtml(t("正在统计磁盘占用…", "Calculating disk usage…"))}</div>`;
  const info = await invoke("get_storage_info");

  const rowsHtml = info.entries
    .map(
      (e) => `
      <div class="ledger-item">
        <div class="ledger-head">
          <div class="ledger-meta">
            <div class="ledger-name">${escapeHtml(e.label)} <span class="badge badge-idle">${escapeHtml(formatBytes(e.bytes))}</span></div>
            <div class="ledger-path">${escapeHtml(e.path)}</div>
          </div>
          <div class="row">
            <button class="btn-ghost" data-open="${escapeHtml(e.path)}" ${!e.exists ? "disabled" : ""}>${escapeHtml(t("打开目录", "Open"))}</button>
            ${e.clearable ? `<button class="btn-danger" data-clear="${escapeHtml(e.key)}" ${!e.exists ? "disabled" : ""}>${escapeHtml(t("清理", "Clear"))}</button>` : ""}
          </div>
        </div>
      </div>`
    )
    .join("");

  pane.innerHTML = `
    ${banner ? `<div><span class="badge badge-ok">${escapeHtml(banner)}</span></div>` : ""}
    <div class="section">
      <div class="row">
        <div class="section-title grow">${escapeHtml(t(`桌面端总占用：${formatBytes(info.total_bytes)}`, `Total usage: ${formatBytes(info.total_bytes)}`))}</div>
        <button class="btn-ghost" id="btn-refresh-storage">${escapeHtml(t("刷新", "Refresh"))}</button>
      </div>
      ${rowsHtml}
      <div class="muted">${escapeHtml(t("说明：清理“释放的共享引擎”不影响配置或账本，下次启动会自动重新释放。", "Note: clearing extracted engine files is safe; they are restored on next launch."))}</div>
    </div>
  `;

  el("btn-refresh-storage").addEventListener("click", () => showSettingsPanel(ctx, "storage"));
  pane.querySelectorAll("[data-open]").forEach((btn) => {
    btn.addEventListener("click", () => invoke("open_path_in_explorer", { path: btn.dataset.open }));
  });
  pane.querySelectorAll("[data-clear]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      try {
        await invoke("clear_storage_cache", { target: btn.dataset.clear });
        await showSettingsPanel(ctx, "storage", t("清理完成。", "Cache cleared."));
      } catch (err) {
        await showSettingsPanel(ctx, "storage", String(err));
      }
    });
  });
}

async function renderDiagnosticsPane(pane, ctx, banner) {
  const logs = await invoke("get_diagnostics_logs");
  const levels = ["ALL", "INFO", "WARN", "ERROR"];
  const filteredAppLog = filterLogLines(logs.app_log, state.logFilter);

  pane.innerHTML = `
    ${banner ? `<div><span class="badge badge-ok">${escapeHtml(banner)}</span></div>` : ""}
    <div class="section">
      <div class="row">
        <div class="section-title grow">${escapeHtml(t("运行诊断报告", "Diagnostic Report"))}</div>
        <button class="btn-ghost" id="btn-diag-refresh">${escapeHtml(t("刷新", "Refresh"))}</button>
        <button class="btn-ghost" id="btn-diag-copy">${escapeHtml(t("复制脱敏报告", "Copy Redacted Report"))}</button>
        <button class="btn-primary" id="btn-diag-export">${escapeHtml(t("导出 .txt…", "Export .txt…"))}</button>
        <button class="btn-danger" id="btn-diag-clear">${escapeHtml(t("清空日志", "Clear"))}</button>
      </div>
      <div class="muted">${escapeHtml(t("导出或复制前会自动脱敏会话令牌、Bearer/Basic 请求头、GitHub Token 与 Windows 用户名路径。", "Tokens, auth headers, GitHub PATs, and Windows usernames are automatically redacted."))}</div>
    </div>

    <div class="section">
      <div class="row">
        <div class="section-title grow">${escapeHtml(t("应用与引擎日志 (app.log)", "App & Engine Log (app.log)"))}</div>
        <div class="filter-pills">
          ${levels
            .map(
              (lv) =>
                `<button class="pill ${state.logFilter === lv ? "active" : ""}" data-filter="${lv}">${lv}</button>`
            )
            .join("")}
        </div>
      </div>
      <pre class="output">${escapeHtml(filteredAppLog || t("暂无匹配日志。", "No matching log entries."))}</pre>
    </div>

    <div class="section">
      <div class="section-title">${escapeHtml(t("启动性能日志 (startup.log)", "Startup Timings (startup.log)"))}</div>
      <pre class="output">${escapeHtml(logs.startup_log || t("暂无启动记录。", "No startup logs yet."))}</pre>
    </div>
  `;

  pane.querySelectorAll("[data-filter]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.logFilter = btn.dataset.filter;
      renderDiagnosticsPane(pane, ctx, "");
    });
  });

  el("btn-diag-refresh").addEventListener("click", () => showSettingsPanel(ctx, "diagnostics"));

  el("btn-diag-copy").addEventListener("click", async () => {
    const report = await invoke("build_diagnostics_report");
    try {
      await navigator.clipboard.writeText(report);
      await showSettingsPanel(ctx, "diagnostics", t("脱敏诊断报告已复制到剪贴板。", "Redacted report copied."));
    } catch {
      await showSettingsPanel(ctx, "diagnostics", t("剪贴板不可用，请使用“导出 .txt…”。", "Clipboard unavailable; use Export .txt."));
    }
  });

  el("btn-diag-export").addEventListener("click", async () => {
    try {
      const saved = await invoke("export_diagnostics_report");
      if (saved) {
        await showSettingsPanel(ctx, "diagnostics", t(`已导出至：${saved}`, `Exported to: ${saved}`));
      }
    } catch (err) {
      await showSettingsPanel(ctx, "diagnostics", String(err));
    }
  });

  el("btn-diag-clear").addEventListener("click", async () => {
    await invoke("clear_diagnostics_logs");
    await showSettingsPanel(ctx, "diagnostics", t("日志已清空。", "Logs cleared."));
  });
}

async function renderAboutPane(pane) {
  const info = await invoke("get_about_info");
  const licencesHtml = info.licences
    .map(
      (item) => `
      <div class="licence-row">
        <div>
          <strong>${escapeHtml(item.name)}</strong>
          <div class="muted">${escapeHtml(item.licence)}</div>
        </div>
        <a class="ext-link" href="${escapeHtml(item.url)}" target="_blank" rel="noreferrer">${escapeHtml(t("项目主页", "Homepage"))}</a>
      </div>`
    )
    .join("");

  pane.innerHTML = `
    <div class="section">
      <div class="section-title">Beanbook Desktop</div>
      <div class="kv">
        <div class="k">${escapeHtml(t("客户端版本", "Version"))}</div><div><code>v${escapeHtml(info.version)}</code> (${escapeHtml(info.build_mode)})</div>
        <div class="k">${escapeHtml(t("运行平台", "Platform"))}</div><div>${escapeHtml(info.os)} / ${escapeHtml(info.arch)}</div>
        <div class="k">${escapeHtml(t("引擎运行时", "Engine runtime"))}</div><div><code>${escapeHtml(info.engine_versions || t("引擎未启动", "Engine not started"))}</code></div>
        <div class="k">${escapeHtml(t("开源仓库", "Repository"))}</div><div><a class="ext-link" href="${escapeHtml(info.repo_url)}" target="_blank" rel="noreferrer">${escapeHtml(info.repo_url)}</a></div>
      </div>
      <div class="muted">${escapeHtml(t("基于 Tauri 2 + WebView2 轻壳与 Android 共享 Python 引擎构建，单文件绿色便携。", "Built on Tauri 2 + WebView2 and the shared Beanbook Python engine."))}</div>
    </div>

    <div class="section">
      <div class="section-title">${escapeHtml(t("开源许可清单", "Open-source Licences"))}</div>
      <div class="licence-list">${licencesHtml}</div>
    </div>
  `;
}

export async function showSettingsPanel(ctx, tab = null, banner = "") {
  if (tab) state.settingsTab = tab;
  await ctx.refreshState();
  await ctx.openPanel("settings", t("设置中心", "Settings"));

  const body = el("overlay-body");
  body.classList.add("settings-body");

  const tabsHtml = settingsTabs()
    .map(
      (item) =>
        `<button class="settings-tab ${state.settingsTab === item.id ? "active" : ""}" data-tab="${item.id}">${escapeHtml(t(item.zh, item.en))}</button>`
    )
    .join("");

  body.innerHTML = `
    <nav class="settings-nav">${tabsHtml}</nav>
    <div class="settings-pane" id="settings-pane"></div>
  `;

  body.querySelectorAll("[data-tab]").forEach((btn) => {
    btn.addEventListener("click", () => showSettingsPanel(ctx, btn.dataset.tab, ""));
  });

  const pane = el("settings-pane");
  switch (state.settingsTab) {
    case "python":
      await renderPythonPane(pane, ctx, banner);
      break;
    case "storage":
      await renderStoragePane(pane, ctx, banner);
      break;
    case "diagnostics":
      await renderDiagnosticsPane(pane, ctx, banner);
      break;
    case "about":
      await renderAboutPane(pane);
      break;
    default:
      await renderGeneralPane(pane, ctx, banner);
      break;
  }
}
