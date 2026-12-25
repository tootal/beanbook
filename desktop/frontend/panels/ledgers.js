import { el, escapeHtml, state, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";

export async function showLedgersPanel(ctx, message = "") {
  await ctx.refreshState();
  await ctx.openPanel("ledgers", t("账本管理", "Ledgers"));
  const cfg = state.appState.config;
  const body = el("overlay-body");
  body.classList.remove("settings-body");

  const itemsHtml = cfg.ledgers.length
    ? cfg.ledgers
        .map((l, idx) => {
          const isActive = l.path === cfg.active_ledger;
          return `
            <div class="ledger-item ${isActive ? "active" : ""}" data-idx="${idx}">
              <div class="ledger-head">
                <div class="ledger-meta">
                  <div class="ledger-name">
                    ${escapeHtml(l.name)}
                    ${isActive ? `<span class="badge badge-ok">${escapeHtml(t("当前", "Active"))}</span>` : ""}
                  </div>
                  <div class="ledger-path">${escapeHtml(l.path)}</div>
                </div>
                <div class="row">
                  ${isActive ? "" : `<button class="btn-primary" data-action="activate" data-path="${escapeHtml(l.path)}">${escapeHtml(t("打开", "Open"))}</button>`}
                  <button class="btn-ghost" data-action="toggle-edit" data-idx="${idx}">${escapeHtml(t("配置", "Config"))}</button>
                  <button class="btn-ghost" data-action="open-vscode" data-path="${escapeHtml(l.path)}">VS Code</button>
                  <button class="btn-ghost" data-action="open-default" data-path="${escapeHtml(l.path)}">${escapeHtml(t("编辑", "Edit"))}</button>
                  <button class="btn-ghost" data-action="open-folder" data-path="${escapeHtml(l.path)}">${escapeHtml(t("目录", "Folder"))}</button>
                  <button class="btn-danger" data-action="remove" data-path="${escapeHtml(l.path)}">${escapeHtml(t("移除", "Remove"))}</button>
                </div>
              </div>
              <div class="ledger-editor hidden" id="ledger-editor-${idx}">
                <div class="grid-2">
                  <div class="field">
                    <label>${escapeHtml(t("显示名称", "Display name"))}</label>
                    <input type="text" id="ledger-name-${idx}" value="${escapeHtml(l.name)}" />
                  </div>
                  <div class="field">
                    <label>${escapeHtml(t("账本专属 Python（可选）", "Python override (optional)"))}</label>
                    <div class="row" style="flex-wrap:nowrap;">
                      <input type="text" class="grow" id="ledger-py-${idx}" value="${escapeHtml(l.python_override || "")}" placeholder="${escapeHtml(t("留空使用自动探测", "Leave blank for auto"))}" />
                      <button class="btn-ghost" data-action="browse-py" data-idx="${idx}">…</button>
                    </div>
                  </div>
                </div>
                <div class="field">
                  <label>${escapeHtml(t("插件目录 plugin_dirs（多个可用逗号分隔，可选）", "Plugin directories (comma-separated, optional)"))}</label>
                  <div class="row" style="flex-wrap:nowrap;">
                    <input type="text" class="grow" id="ledger-plugins-${idx}" value="${escapeHtml(l.plugin_dirs || "")}" placeholder="${escapeHtml(t("例如 C:\\Users\\...\\ledger\\plugins", "e.g. C:\\path\\to\\plugins"))}" />
                    <button class="btn-ghost" data-action="browse-plugin" data-idx="${idx}">${escapeHtml(t("浏览…", "Browse…"))}</button>
                  </div>
                </div>
                <div class="row">
                  <button class="btn-primary" data-action="save-settings" data-idx="${idx}" data-path="${escapeHtml(l.path)}">${escapeHtml(t("保存配置", "Save"))}</button>
                  <span class="muted">${escapeHtml(t("修改插件目录或 Python 后请点击右上角“重载”生效。", "Reload engine after changing plugin dirs or Python."))}</span>
                </div>
              </div>
            </div>`;
        })
        .join("")
    : `<div class="muted">${escapeHtml(t("还没有配置任何账本。点击上方“添加账本文件”选择你的主 .bean / .beancount 文件。", "No ledgers yet. Click Add Ledger to select a .bean / .beancount file."))}</div>`;

  body.innerHTML = `
    ${message ? `<div class="section"><div class="badge badge-warn">${escapeHtml(message)}</div></div>` : ""}
    <div class="section">
      <div class="row">
        <button class="btn-primary" id="btn-add-ledger">${escapeHtml(t("添加账本文件…", "Add Ledger…"))}</button>
        <span class="muted">${escapeHtml(t("会自动从账本目录向上探测 .venv / venv，复用已有环境。", "Automatically probes .venv / venv up to 3 parent folders."))}</span>
      </div>
    </div>
    <div class="section">
      <div class="section-title">${escapeHtml(t("已保存账本", "Saved Ledgers"))}</div>
      ${itemsHtml}
    </div>
  `;

  el("btn-add-ledger").addEventListener("click", async () => {
    const added = await invoke("pick_and_add_ledger");
    if (added) {
      await ctx.refreshState();
      await ctx.startActiveLedgerAndClose();
    }
  });

  body.querySelectorAll("[data-action='activate']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      await invoke("switch_ledger", { path: btn.dataset.path });
      await ctx.refreshState();
      await ctx.closePanel();
    });
  });

  body.querySelectorAll("[data-action='toggle-edit']").forEach((btn) => {
    btn.addEventListener("click", () => {
      const editor = el(`ledger-editor-${btn.dataset.idx}`);
      if (editor) editor.classList.toggle("hidden");
    });
  });

  body.querySelectorAll("[data-action='browse-py']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const picked = await invoke("pick_python_exe");
      if (picked) el(`ledger-py-${btn.dataset.idx}`).value = picked;
    });
  });

  body.querySelectorAll("[data-action='browse-plugin']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const picked = await invoke("pick_directory");
      if (!picked) return;
      const input = el(`ledger-plugins-${btn.dataset.idx}`);
      const cur = input.value.trim();
      input.value = cur ? `${cur},${picked}` : picked;
    });
  });

  body.querySelectorAll("[data-action='save-settings']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const idx = btn.dataset.idx;
      try {
        await invoke("update_ledger_settings", {
          path: btn.dataset.path,
          name: el(`ledger-name-${idx}`).value.trim(),
          pluginDirs: el(`ledger-plugins-${idx}`).value.trim() || null,
          pythonOverride: el(`ledger-py-${idx}`).value.trim() || null,
        });
        await showLedgersPanel(ctx, t("账本配置已保存。", "Ledger settings saved."));
      } catch (err) {
        await showLedgersPanel(ctx, String(err));
      }
    });
  });

  body.querySelectorAll("[data-action='remove']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      await invoke("remove_ledger", { path: btn.dataset.path });
      await showLedgersPanel(ctx, t("已从列表移除（不会删除本地账本文件）。", "Removed from list (files on disk are untouched)."));
    });
  });

  body.querySelectorAll("[data-action='open-vscode']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      try {
        await invoke("open_in_editor", { path: btn.dataset.path, editor: "vscode" });
      } catch (err) {
        await showLedgersPanel(ctx, String(err));
      }
    });
  });

  body.querySelectorAll("[data-action='open-default']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      try {
        await invoke("open_in_editor", { path: btn.dataset.path, editor: null });
      } catch (err) {
        await showLedgersPanel(ctx, String(err));
      }
    });
  });

  body.querySelectorAll("[data-action='open-folder']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      await invoke("open_ledger_folder", { path: btn.dataset.path });
    });
  });
}
