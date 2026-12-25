import { el, escapeHtml, state, t } from "../api/state.js";

function navItem(id, icon, zh, en, titleHint = "", badgeCount = 0) {
  const label = t(zh, en);
  const active = state.activeNav === id ? "active" : "";
  const title = titleHint || label;
  const badgeHtml = badgeCount > 0 ? `<span class="badge badge-warn" style="margin-left:auto;height:18px;padding:0 6px;font-size:10.5px;">${badgeCount}</span>` : "";
  return `
    <button class="nav-item ${active}" data-nav="${escapeHtml(id)}" title="${escapeHtml(title)}">
      <span class="nav-icon" aria-hidden="true">${icon}</span>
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

  sidebar.innerHTML = `
    <div class="nav-group">
      <div class="nav-group-label">${escapeHtml(t("视图", "Views"))}</div>
      ${navItem("fava:home", "⌂", "首页 / 默认", "Home")}
      ${navItem("fava:balance_sheet/", "▤", "资产负债", "Balance Sheet")}
      ${navItem("fava:income_statement/", "◩", "损益表", "Income")}
      ${navItem("fava:journal/", "≡", "流水明细", "Journal")}
      ${navItem("fava:extension/FavaDashboards/", "◈", "仪表盘", "Dashboards")}
    </div>
    <div class="nav-divider"></div>
    <div class="nav-group">
      <div class="nav-group-label">${escapeHtml(t("工具", "Tools"))}</div>
      ${navItem("panel:quickadd", "+", "快速记账", "Quick Add", "Ctrl+Shift+N", state.dueCount || 0)}
      ${navItem("panel:check", "✓", "账本校验", "Check", "Ctrl+Shift+C")}
      ${navItem("panel:scripts", "▷", "脚本运行器", "Scripts")}
      ${navItem("panel:documents", "📎", "票据归档", "Documents")}
      ${navItem("panel:git", "⇅", "Git 同步", "Git Sync")}
      ${navItem("panel:remote", "⇄", "远程 Fava", "Remote Fava")}
      ${navItem("panel:backup", "◪", "备份恢复", "Backup")}
      ${navItem("panel:sharing", "◎", "局域网共享", "LAN Share")}
      ${navItem("panel:ledgers", "◫", "账本管理", "Ledgers")}
    </div>
    <div class="sidebar-spacer"></div>
    <div class="nav-divider"></div>
    <div class="nav-group">
      ${navItem("panel:settings", "⚙", "设置中心", "Settings", "Ctrl+,")}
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
