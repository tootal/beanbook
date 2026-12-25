export const state = {
  appState: null,
  activePanel: null, // null | "check" | "git" | "sharing" | "ledgers" | "settings" | "error"
  activeNav: "nav:builtin.home",
  currentFavaPath: null, // relative subpath under ledger slug, e.g. "extension/FavaDashboards/?dashboard=_overview-"
  settingsTab: "general", // "general" | "navigation" | "python" | "storage" | "diagnostics" | "about"
  logFilter: "ALL",
  dueCount: 0,
  setupLogs: [],
  installing: false,
};

export const el = (id) => document.getElementById(id);

export function escapeHtml(s) {
  return String(s ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

export function formatBytes(bytes) {
  const n = Number(bytes) || 0;
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  if (n < 1024 * 1024 * 1024) return `${(n / (1024 * 1024)).toFixed(1)} MB`;
  return `${(n / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

export function applyTheme(theme) {
  const val = theme === "light" || theme === "dark" ? theme : "system";
  if (val === "system") {
    document.documentElement.removeAttribute("data-theme");
  } else {
    document.documentElement.setAttribute("data-theme", val);
  }
}

export function t(zh, en) {
  const lang = state.appState?.config?.language || "zh-CN";
  return lang === "en" ? en : zh;
}
