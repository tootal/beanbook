import { el, escapeHtml, state, t } from "../api/state.js";

export const ICON_GLYPHS = {
  home: "⌂",
  balance_sheet: "▤",
  income: "◩",
  journal: "≡",
  dashboard: "◈",
  bar_chart: "▥",
  trending_up: "↗",
  pie_chart: "◔",
  wallet: "▣",
  savings: "◎",
  show_chart: "∿",
  description: "☰",
  folder: "▤",
  star: "★",
};

export function iconGlyph(iconKey) {
  return ICON_GLYPHS[String(iconKey || "").toLowerCase()] || "◈";
}

export function getSidebarViewItems() {
  const items = state.appState?.navigation?.items;
  if (Array.isArray(items) && items.length > 0) return items;
  return [
    { id: "builtin.home", label: t("首页 / 默认", "Home"), icon: "home", path: "", builtin: "home" },
    { id: "builtin.balances", label: t("资产负债", "Balance Sheet"), icon: "balance_sheet", path: "balance_sheet/", builtin: "balances" },
    { id: "builtin.income", label: t("损益表", "Income"), icon: "income", path: "income_statement/", builtin: "income" },
    { id: "builtin.journal", label: t("流水明细", "Journal"), icon: "journal", path: "journal/", builtin: "journal" },
    { id: "builtin.dashboards", label: t("仪表盘", "Dashboards"), icon: "dashboard", path: "extension/FavaDashboards/", builtin: "dashboards" },
  ];
}

function localizedBuiltinLabel(item) {
  if (!item?.builtin) return item?.label || "";
  // Respect custom label if user/repo explicitly renamed a built-in item.
  const defaults = {
    home: ["首页 / 默认", "Home"],
    balances: ["资产负债", "Balance Sheet"],
    income: ["损益表", "Income"],
    journal: ["流水明细", "Journal"],
    dashboards: ["仪表盘", "Dashboards"],
  };
  const pair = defaults[item.builtin];
  if (pair && (item.label === pair[0] || item.label === pair[1])) {
    return t(pair[0], pair[1]);
  }
  return item.label || (pair ? t(pair[0], pair[1]) : "");
}

function parseSubpath(raw) {
  const str = String(raw ?? "").trim().replace(/^\/+/, "");
  const hashIdx = str.indexOf("#");
  const withoutHash = hashIdx >= 0 ? str.slice(0, hashIdx) : str;
  const qIdx = withoutHash.indexOf("?");
  const rawPath = qIdx >= 0 ? withoutHash.slice(0, qIdx) : withoutHash;
  const queryStr = qIdx >= 0 ? withoutHash.slice(qIdx + 1) : "";
  const path = rawPath.replace(/\/+$/, "").toLowerCase();
  const params = new URLSearchParams(queryStr);
  const dashboard = params.get("dashboard")?.trim() || null;
  return { path, dashboard };
}

/**
 * Matches a Fava subpath (relative to the ledger slug) against configured sidebar items.
 * Priority:
 * 1. Exact path + exact `dashboard=` parameter match
 * 2. Exact path match for items without a specific `dashboard=` parameter
 * 3. `builtin.home` matching ledger default_report (or root `""`)
 * Returns `nav:<item.id>` or `null` when the user is on a page not in the sidebar.
 */
export function matchSidebarNavId(currentSubpath, items = getSidebarViewItems(), defaultReport = "") {
  if (currentSubpath === null || currentSubpath === undefined) return null;
  const cur = parseSubpath(currentSubpath);
  const def = parseSubpath(defaultReport);

  // 1) Exact path + specific dashboard= match
  if (cur.dashboard) {
    for (const item of items) {
      if (item.builtin === "home" && !item.path) continue;
      const target = parseSubpath(item.path);
      if (target.dashboard && target.path === cur.path && target.dashboard === cur.dashboard) {
        return `nav:${item.id}`;
      }
    }
  }

  // 2) Exact path match for non-specific items (e.g. balance_sheet/, income_statement/, extension/FavaDashboards/)
  for (const item of items) {
    if (item.builtin === "home" && !item.path) continue;
    const target = parseSubpath(item.path);
    if (!target.dashboard && target.path === cur.path) {
      return `nav:${item.id}`;
    }
  }

  // 3) Builtin home matches default_report (including root "")
  const homeItem = items.find((it) => it.builtin === "home" && !it.path);
  if (homeItem) {
    const matchesRoot = cur.path === "" && !cur.dashboard;
    const matchesDefault =
      def.path === cur.path && (!def.dashboard || def.dashboard === cur.dashboard);
    if (matchesRoot || matchesDefault) {
      return `nav:${homeItem.id}`;
    }
  }

  return null;
}

/** Updates `.active` class on existing sidebar buttons without rebuilding DOM. */
export function syncSidebarActiveHighlight() {
  const sidebar = el("sidebar");
  if (!sidebar) return;
  sidebar.querySelectorAll("[data-nav]").forEach((btn) => {
    btn.classList.toggle("active", Boolean(state.activeNav && btn.dataset.nav === state.activeNav));
  });
}

function navItem(id, icon, label, titleHint = "", badgeCount = 0) {
  const active = state.activeNav === id ? "active" : "";
  const title = titleHint || label;
  const badgeHtml =
    badgeCount > 0
      ? `<span class="badge badge-warn" style="margin-left:auto;height:18px;padding:0 6px;font-size:10.5px;">${badgeCount}</span>`
      : "";
  return `
    <button class="nav-item ${active}" data-nav="${escapeHtml(id)}" title="${escapeHtml(title)}">
      <span class="nav-icon" aria-hidden="true">${escapeHtml(icon)}</span>
      <span class="nav-label">${escapeHtml(label)}</span>
      ${badgeHtml}
    </button>
  `;
}

export function renderSidebar(handlers) {
  const sidebar = el("sidebar");
  if (!sidebar) return;
  const collapsed = Boolean(state.appState?.config?.sidebar_collapsed);
  sidebar.classList.toggle("collapsed", collapsed);

  const viewItems = getSidebarViewItems();
  const viewsHtml = viewItems
    .map((item) => {
      const label = localizedBuiltinLabel(item);
      const hint = item.path ? `${label} (${item.path})` : label;
      return navItem(`nav:${item.id}`, iconGlyph(item.icon), label, hint);
    })
    .join("");

  sidebar.innerHTML = `
    <div class="nav-group">
      <div class="nav-group-label">${escapeHtml(t("视图", "Views"))}</div>
      ${viewsHtml}
    </div>
    <div class="nav-divider"></div>
    <div class="nav-group">
      <div class="nav-group-label">${escapeHtml(t("工具", "Tools"))}</div>
      ${navItem("panel:quickadd", "+", t("快速记账", "Quick Add"), "Ctrl+Shift+N", state.dueCount || 0)}
      ${navItem("panel:check", "✓", t("账本校验", "Check"), "Ctrl+Shift+C")}
      ${navItem("panel:scripts", "▷", t("脚本运行器", "Scripts"))}
      ${navItem("panel:documents", "📎", t("票据归档", "Documents"))}
      ${navItem("panel:git", "⇅", t("Git 同步", "Git Sync"))}
      ${navItem("panel:remote", "⇄", t("远程 Fava", "Remote Fava"))}
      ${navItem("panel:backup", "◪", t("备份恢复", "Backup"))}
      ${navItem("panel:sharing", "◎", t("局域网共享", "LAN Share"))}
      ${navItem("panel:ledgers", "◫", t("账本管理", "Ledgers"))}
    </div>
    <div class="sidebar-spacer"></div>
    <div class="nav-divider"></div>
    <div class="nav-group">
      ${navItem("panel:settings", "⚙", t("设置中心", "Settings"), "Ctrl+,")}
      <button class="nav-item" id="btn-toggle-sidebar" title="${escapeHtml(collapsed ? t("展开侧边栏", "Expand") : t("折叠侧边栏", "Collapse"))}">
        <span class="nav-icon" aria-hidden="true">${collapsed ? "›" : "‹"}</span>
        <span class="nav-label">${escapeHtml(t("收起导航", "Collapse"))}</span>
      </button>
    </div>
  `;

  sidebar.querySelectorAll("[data-nav]").forEach((btn) => {
    btn.addEventListener("click", () => handlers.onNavigate(btn.dataset.nav));
  });

  const toggleBtn = el("btn-toggle-sidebar");
  if (toggleBtn) {
    toggleBtn.addEventListener("click", () => handlers.onToggleCollapse(!collapsed));
  }
}
