import { applyTheme, el, escapeHtml, formatBytes, state, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";
import { ICON_GLYPHS, iconGlyph } from "../components/sidebar.js";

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
    { id: "navigation", zh: "侧边栏导航", en: "Sidebar Nav" },
    { id: "python", zh: "Python 环境", en: "Python Env" },
    { id: "storage", zh: "存储与缓存", en: "Storage" },
    { id: "diagnostics", zh: "诊断日志", en: "Diagnostics" },
    { id: "about", zh: "关于与许可", en: "About" },
  ];
}

const NAV_ICON_OPTIONS = [
  { key: "bar_chart", zh: "柱状图 (bar_chart)", en: "Bar chart" },
  { key: "trending_up", zh: "趋势/投资 (trending_up)", en: "Trending up" },
  { key: "pie_chart", zh: "饼图 (pie_chart)", en: "Pie chart" },
  { key: "wallet", zh: "钱包/支出 (wallet)", en: "Wallet" },
  { key: "savings", zh: "储蓄/收入 (savings)", en: "Savings" },
  { key: "show_chart", zh: "折线图 (show_chart)", en: "Line chart" },
  { key: "star", zh: "收藏 (star)", en: "Star" },
  { key: "home", zh: "首页 (home)", en: "Home" },
  { key: "balance_sheet", zh: "资产负债 (balance_sheet)", en: "Balance sheet" },
  { key: "income", zh: "损益表 (income)", en: "Income" },
  { key: "journal", zh: "流水 (journal)", en: "Journal" },
  { key: "dashboard", zh: "仪表盘 (dashboard)", en: "Dashboard" },
  { key: "description", zh: "文档 (description)", en: "Document" },
  { key: "folder", zh: "文件夹 (folder)", en: "Folder" },
];

const NAV_STANDARD_REPORTS = [
  { value: "__home__", labelZh: "首页 / 默认", labelEn: "Home", icon: "home", path: "", builtin: "home" },
  { value: "balance_sheet/", labelZh: "资产负债", labelEn: "Balance Sheet", icon: "balance_sheet", path: "balance_sheet/", builtin: "balances" },
  { value: "income_statement/", labelZh: "损益表", labelEn: "Income", icon: "income", path: "income_statement/", builtin: "income" },
  { value: "journal/", labelZh: "流水明细", labelEn: "Journal", icon: "journal", path: "journal/", builtin: "journal" },
  { value: "extension/FavaDashboards/", labelZh: "仪表盘", labelEn: "Dashboards", icon: "dashboard", path: "extension/FavaDashboards/", builtin: "dashboards" },
  { value: "holdings/", labelZh: "持仓总览", labelEn: "Holdings", icon: "pie_chart", path: "holdings/", builtin: null },
  { value: "trial_balance/", labelZh: "试算表", labelEn: "Trial Balance", icon: "bar_chart", path: "trial_balance/", builtin: null },
  { value: "commodities/", labelZh: "通货行情", labelEn: "Commodities", icon: "show_chart", path: "commodities/", builtin: null },
  { value: "query/", labelZh: "BQL 查询", labelEn: "Query", icon: "description", path: "query/", builtin: null },
  { value: "editor/", labelZh: "编辑器", labelEn: "Editor", icon: "description", path: "editor/", builtin: null },
];

function extractDashboardIdInput(raw) {
  const trimmed = String(raw || "").trim();
  const idx = trimmed.indexOf("dashboard=");
  const value = idx >= 0 ? trimmed.slice(idx + "dashboard=".length).split("&")[0].split("#")[0] : trimmed;
  try {
    return decodeURIComponent(value).trim();
  } catch {
    return value.trim();
  }
}

function buildSyncJsonSnippet(items) {
  const serialized = items.map((item) => {
    if (item.builtin === "home" && !item.path) return { page: "home" };
    const p = String(item.path || "").trim();
    if (p.startsWith("extension/FavaDashboards/?dashboard=")) {
      const id = extractDashboardIdInput(p);
      return { page: "dashboard", dashboardId: id, label: item.label, icon: item.icon };
    }
    if (p === "extension/FavaDashboards/") {
      return { page: "dashboards", label: item.label, icon: item.icon };
    }
    return { page: "path", path: p, label: item.label, icon: item.icon };
  });
  return JSON.stringify(
    {
      navigation: {
        version: 2,
        desktop: {
          items: serialized,
        },
      },
    },
    null,
    2
  );
}

function describeNavSource(nav) {
  if (!nav) return "";
  const src = nav.active_source || "";
  if (src.startsWith("ledger:")) {
    const sec = src.slice("ledger:".length);
    return t(
      `当前生效：账本仓库 .beanbook-sync.json（${sec}，共 ${nav.items.length} 项）`,
      `Active: .beanbook-sync.json (${sec}, ${nav.items.length} items)`
    );
  }
  if (src === "ledger_fallback_default") {
    return t(
      "当前生效：账本仓库未配置导航项，已自动回退到内置默认视图",
      "Active: No navigation config in .beanbook-sync.json; using built-in default"
    );
  }
  if (src === "custom") return t(`当前生效：当前账本本机自定义（共 ${nav.items.length} 项）`, `Active: Per-ledger custom (${nav.items.length} items)`);
  if (src === "global") return t(`当前生效：本机全局统一（共 ${nav.items.length} 项）`, `Active: Global unified (${nav.items.length} items)`);
  if (src === "default") return t("当前生效：内置默认 5 项视图", "Active: Built-in default views");
  return t("当前生效：内置默认（本机自定义列表为空）", "Active: Fallback to built-in default");
}

async function renderNavigationPane(pane, ctx, banner) {
  const nav = await invoke("get_sidebar_navigation");
  if (state.appState) state.appState.navigation = nav;
  const mode = nav.mode || "ledger";
  const editable = mode === "custom" || mode === "global";
  let draftItems = (
    mode === "custom"
      ? (nav.custom_items.length ? nav.custom_items : nav.items)
      : mode === "global"
        ? (nav.global_items.length ? nav.global_items : nav.items)
        : nav.items
  ).map((it) => ({ ...it }));

  const iconOptionsHtml = NAV_ICON_OPTIONS.map(
    (opt) => `<option value="${opt.key}">${escapeHtml(`${ICON_GLYPHS[opt.key] || "◈"} ${t(opt.zh, opt.en)}`)}</option>`
  ).join("");
  const reportOptionsHtml = NAV_STANDARD_REPORTS.map(
    (opt) => `<option value="${escapeHtml(opt.value)}">${escapeHtml(t(opt.labelZh, opt.labelEn))}</option>`
  ).join("");

  const renderDraftList = () => {
    const listEl = el("nav-items-list");
    if (!listEl) return;
    if (!draftItems.length) {
      listEl.innerHTML = `<div class="muted">${escapeHtml(t("暂无视图项，请添加或恢复默认。", "No items yet."))}</div>`;
      return;
    }
    listEl.innerHTML = draftItems
      .map((item, idx) => {
        const pathLabel = item.builtin === "home" && !item.path ? t("默认首页", "Default home") : item.path;
        const controls = editable
          ? `<div class="row" style="gap:4px;">
               <button class="btn-ghost" data-nav-act="up" data-idx="${idx}" ${idx === 0 ? "disabled" : ""} title="${escapeHtml(t("上移", "Move up"))}">↑</button>
               <button class="btn-ghost" data-nav-act="down" data-idx="${idx}" ${idx === draftItems.length - 1 ? "disabled" : ""} title="${escapeHtml(t("下移", "Move down"))}">↓</button>
               <button class="btn-ghost" data-nav-act="del" data-idx="${idx}" title="${escapeHtml(t("删除", "Remove"))}">✕</button>
             </div>`
          : "";
        return `
          <div class="ledger-item">
            <div class="ledger-head">
              <div class="ledger-meta">
                <div class="ledger-name">${escapeHtml(iconGlyph(item.icon))} ${escapeHtml(item.label)}</div>
                <div class="ledger-path">${escapeHtml(pathLabel)}</div>
              </div>
              ${controls}
            </div>
          </div>`;
      })
      .join("");

    if (editable) {
      listEl.querySelectorAll("[data-nav-act]").forEach((btn) => {
        btn.addEventListener("click", () => {
          const act = btn.dataset.navAct;
          const idx = Number(btn.dataset.idx);
          if (act === "up" && idx > 0) {
            [draftItems[idx - 1], draftItems[idx]] = [draftItems[idx], draftItems[idx - 1]];
          } else if (act === "down" && idx < draftItems.length - 1) {
            [draftItems[idx + 1], draftItems[idx]] = [draftItems[idx], draftItems[idx + 1]];
          } else if (act === "del") {
            draftItems.splice(idx, 1);
          }
          renderDraftList();
        });
      });
    }
  };

  const ledgerHint = nav.ledger_error
    ? `<div class="badge badge-err">${escapeHtml(t(`.beanbook-sync.json 解析失败：${nav.ledger_error}`, `.beanbook-sync.json error: ${nav.ledger_error}`))}</div>`
    : nav.has_ledger_config
      ? `<div class="muted">${escapeHtml(t(`已检测到仓库配置：${nav.sync_file_path || ".beanbook-sync.json"}（读取自 ${nav.ledger_source_section}，兼容 Android bottomTabs 与通用 navigation 格式）`, `Detected repo config: ${nav.sync_file_path || ".beanbook-sync.json"} (${nav.ledger_source_section})`))}</div>`
      : `<div class="muted">${escapeHtml(t("当前账本目录未配置 .beanbook-sync.json 导航项（支持 bottomTabs 或通用 navigation / navigation.desktop）。", "No navigation section found in .beanbook-sync.json."))}</div>`;

  pane.innerHTML = `
    ${banner ? `<div><span class="badge badge-ok">${escapeHtml(banner)}</span></div>` : ""}
    <div class="section">
      <div class="section-title">${escapeHtml(t("侧边栏配置来源", "Sidebar Navigation Source"))}</div>
      <div class="field">
        <label>${escapeHtml(t("与移动端 Beanbook 保持一致，支持跟随账本仓库 .beanbook-sync.json 或本机自定义", "Follow repository .beanbook-sync.json (shared with Android) or customize locally"))}</label>
        <select class="control" id="nav-mode-select">
          <option value="ledger" ${mode === "ledger" ? "selected" : ""}>${escapeHtml(t("跟随账本 .beanbook-sync.json（推荐，跨端共享）", "Follow ledger .beanbook-sync.json (recommended)"))}</option>
          <option value="custom" ${mode === "custom" ? "selected" : ""}>${escapeHtml(t("当前账本自定义（仅保存本机）", "Custom for this ledger (local only)"))}</option>
          <option value="global" ${mode === "global" ? "selected" : ""}>${escapeHtml(t("全局统一（本机多账本共用）", "Global unified (local)"))}</option>
          <option value="default" ${mode === "default" ? "selected" : ""}>${escapeHtml(t("内置默认（首页 / 资产负债 / 损益 / 流水 / 仪表盘）", "Built-in default"))}</option>
        </select>
      </div>
      <div class="muted"><strong>${escapeHtml(describeNavSource(nav))}</strong></div>
      ${ledgerHint}
    </div>

    <div class="section">
      <div class="section-title">${escapeHtml(editable ? t("编辑视图项（最多 20 项）", "Edit Views (up to 20)") : t("当前生效视图预览", "Active Views Preview"))}</div>
      <div id="nav-items-list" style="display:flex;flex-direction:column;gap:6px;"></div>
      ${
        editable
          ? `
        <div class="section" style="margin-top:10px;padding-top:10px;border-top:1px solid var(--border);">
          <div class="section-title">${escapeHtml(t("添加视图快捷项", "Add Shortcut"))}</div>
          <div class="grid-2">
            <div class="field">
              <label>${escapeHtml(t("目标类型", "Target Type"))}</label>
              <select class="control" id="nav-add-kind">
                <option value="dashboard">${escapeHtml(t("指定看板 (FavaDashboards)", "Specific Dashboard"))}</option>
                <option value="report">${escapeHtml(t("标准 Fava 报表", "Standard Report"))}</option>
                <option value="path">${escapeHtml(t("自定义子路径", "Custom Subpath"))}</option>
              </select>
            </div>
            <div class="field">
              <label>${escapeHtml(t("图标", "Icon"))}</label>
              <select class="control" id="nav-add-icon">${iconOptionsHtml}</select>
            </div>
          </div>
          <div class="grid-2">
            <div class="field">
              <label>${escapeHtml(t("显示名称", "Label"))}</label>
              <input type="text" id="nav-add-label" placeholder="${escapeHtml(t("例如：STRC、投资、总览", "e.g. STRC, Investments"))}" />
            </div>
            <div class="field" id="nav-add-target-wrap">
              <label id="nav-add-target-label">${escapeHtml(t("看板 ID 或链接（含 dashboard=）", "Dashboard ID or URL"))}</label>
              <input type="text" id="nav-add-target" placeholder="${escapeHtml(t("例如：_strc_investment-strc-", "e.g. _strc_investment-strc-"))}" />
              <select class="control hidden" id="nav-add-report-select">${reportOptionsHtml}</select>
            </div>
          </div>
          <div class="row" style="flex-wrap:wrap;">
            <button class="btn-ghost" id="btn-nav-add-item">${escapeHtml(t("+ 添加到列表", "+ Add Item"))}</button>
            <button class="btn-ghost" id="btn-nav-capture-current">${escapeHtml(t("+ 收藏当前 Fava 页面", "+ Add Current Page"))}</button>
            ${nav.has_ledger_config ? `<button class="btn-ghost" id="btn-nav-import-ledger">${escapeHtml(t("从 .beanbook-sync.json 导入", "Import from .beanbook-sync.json"))}</button>` : ""}
            <button class="btn-ghost" id="btn-nav-reset-default">${escapeHtml(t("恢复默认 5 项", "Reset to Default"))}</button>
          </div>
        </div>`
          : `<div class="muted" style="margin-top:6px;">${escapeHtml(
              mode === "ledger"
                ? t("“跟随账本”模式在设置内只读：可直接编辑账本仓库的 .beanbook-sync.json（支持通用的 navigation / navigation.desktop 或旧版 bottomTabs），改完点右上角「重载」即刻生效；或切换为“当前账本自定义”。", "Read-only in ledger mode: edit .beanbook-sync.json and click Reload, or switch to Custom.")
                : t("切换为“当前账本自定义”或“全局统一”后即可增删改排序。", "Switch to Custom or Global mode to edit items.")
            )}</div>`
      }
    </div>

    <div class="row" style="flex-wrap:wrap;">
      ${editable ? `<button class="btn-primary" id="btn-nav-save">${escapeHtml(t("保存侧边栏配置", "Save Sidebar Config"))}</button>` : ""}
      <button class="btn-ghost" id="btn-nav-copy-json">${escapeHtml(t("复制 .beanbook-sync.json 通用配置", "Copy .beanbook-sync.json Snippet"))}</button>
    </div>
  `;

  renderDraftList();

  el("nav-mode-select").addEventListener("change", async (e) => {
    const nextMode = e.target.value;
    const seedItems =
      nextMode === "custom" && !nav.custom_items.length
        ? nav.items
        : nextMode === "global" && !nav.global_items.length
          ? nav.items
          : null;
    await invoke("save_sidebar_navigation", { mode: nextMode, items: seedItems });
    await ctx.refreshState();
    await showSettingsPanel(ctx, "navigation", t("已切换侧边栏配置来源。", "Sidebar source updated."));
  });

  if (editable) {
    const kindEl = el("nav-add-kind");
    const targetInput = el("nav-add-target");
    const targetLabel = el("nav-add-target-label");
    const reportSel = el("nav-add-report-select");
    const labelInput = el("nav-add-label");
    const iconSel = el("nav-add-icon");

    const syncAddKindUi = () => {
      const k = kindEl.value;
      const isReport = k === "report";
      targetInput.classList.toggle("hidden", isReport);
      reportSel.classList.toggle("hidden", !isReport);
      if (k === "dashboard") {
        targetLabel.textContent = t("看板 ID 或链接（含 dashboard=）", "Dashboard ID or URL");
        targetInput.placeholder = t("例如：_strc_investment-strc-", "e.g. _strc_investment-strc-");
      } else if (k === "path") {
        targetLabel.textContent = t("Fava 子路径（相对账本根路径）", "Fava Subpath");
        targetInput.placeholder = t("例如：holdings/ 或 extension/MyPlugin/", "e.g. holdings/");
      } else {
        targetLabel.textContent = t("选择标准报表", "Standard Report");
      }
    };
    kindEl.addEventListener("change", syncAddKindUi);
    syncAddKindUi();

    el("btn-nav-add-item").addEventListener("click", () => {
      const k = kindEl.value;
      let label = labelInput.value.trim();
      let icon = iconSel.value || "bar_chart";
      let path = "";
      let builtin = null;
      if (k === "report") {
        const picked = NAV_STANDARD_REPORTS.find((r) => r.value === reportSel.value);
        if (!picked) return;
        path = picked.path;
        builtin = picked.builtin;
        if (!label) label = t(picked.labelZh, picked.labelEn);
        if (!icon) icon = picked.icon;
      } else if (k === "dashboard") {
        const did = extractDashboardIdInput(targetInput.value);
        if (!did || !label) return;
        path = `extension/FavaDashboards/?dashboard=${encodeURIComponent(did)}`;
      } else {
        path = targetInput.value.trim().replace(/^\/+/, "");
        if (!path || !label) return;
      }
      draftItems.push({
        id: builtin ? `builtin.${builtin}.${Date.now()}` : `custom.${Date.now()}.${Math.floor(Math.random() * 1000)}`,
        label,
        icon,
        path,
        builtin,
      });
      labelInput.value = "";
      targetInput.value = "";
      renderDraftList();
    });

    el("btn-nav-capture-current").addEventListener("click", async () => {
      const current = (await invoke("get_fava_current_target").catch(() => null)) ?? state.currentFavaPath;
      if (current === null || current === undefined) return;
      const clean = String(current).replace(/^\/+/, "");
      const qIdx = clean.indexOf("?");
      const basePath = qIdx >= 0 ? clean.slice(0, qIdx) : clean;
      const params = new URLSearchParams(qIdx >= 0 ? clean.slice(qIdx + 1) : "");
      const dashId = params.get("dashboard");
      if (dashId && basePath.replace(/\/+$/, "") === "extension/FavaDashboards") {
        kindEl.value = "dashboard";
        syncAddKindUi();
        targetInput.value = dashId;
        if (!labelInput.value.trim()) labelInput.value = dashId.replace(/^_+|_+$/g, "");
        iconSel.value = "star";
      } else {
        kindEl.value = "path";
        syncAddKindUi();
        targetInput.value = clean;
        if (!labelInput.value.trim()) labelInput.value = clean || t("首页", "Home");
      }
    });

    const importBtn = el("btn-nav-import-ledger");
    if (importBtn) {
      importBtn.addEventListener("click", () => {
        draftItems = nav.ledger_items.map((it) => ({ ...it }));
        renderDraftList();
      });
    }

    el("btn-nav-reset-default").addEventListener("click", () => {
      draftItems = nav.default_items.map((it) => ({ ...it }));
      renderDraftList();
    });

    el("btn-nav-save").addEventListener("click", async () => {
      await invoke("save_sidebar_navigation", { mode, items: draftItems });
      await ctx.refreshState();
      await showSettingsPanel(ctx, "navigation", t("侧边栏配置已保存并生效。", "Sidebar navigation saved."));
    });
  }

  el("btn-nav-copy-json").addEventListener("click", async () => {
    const snippet = buildSyncJsonSnippet(draftItems);
    try {
      await navigator.clipboard.writeText(snippet);
      await showSettingsPanel(ctx, "navigation", t("已复制 .beanbook-sync.json 通用导航配置到剪贴板。", "Copied .beanbook-sync.json snippet."));
    } catch {
      await showSettingsPanel(ctx, "navigation", t("复制失败，请检查剪贴板权限。", "Failed to copy to clipboard."));
    }
  });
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
    case "navigation":
      await renderNavigationPane(pane, ctx, banner);
      break;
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
