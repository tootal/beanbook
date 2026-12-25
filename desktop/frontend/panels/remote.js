import { el, escapeHtml, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";

let editingId = null;

export async function showRemotePanel(ctx, banner = "") {
  await ctx.openPanel("remote", t("远程 Fava 连接", "Remote Fava"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");

  const servers = await invoke("remote_list");
  const active = servers.find((s) => s.active);
  const editing = editingId ? servers.find((s) => s.id === editingId) : null;

  const listHtml = servers.length
    ? servers
        .map(
          (s) => `
        <div class="ledger-item ${s.active ? "active" : ""}">
          <div class="ledger-head">
            <div class="ledger-meta">
              <div class="ledger-name">
                ${escapeHtml(s.name)}
                ${s.active ? `<span class="badge badge-ok">${escapeHtml(t("已连接", "Connected"))}</span>` : ""}
                ${s.has_secret ? `<span class="badge badge-idle">${escapeHtml(t("已存凭据", "Auth saved"))}</span>` : ""}
              </div>
              <div class="ledger-path">${escapeHtml(s.url)}${s.username ? ` · ${escapeHtml(s.username)}` : ""}</div>
            </div>
            <div class="row">
              ${
                s.active
                  ? `<button class="btn-ghost" data-action="disconnect">${escapeHtml(t("断开返回本地", "Disconnect"))}</button>`
                  : `<button class="btn-primary" data-action="connect" data-id="${escapeHtml(s.id)}">${escapeHtml(t("连接", "Connect"))}</button>`
              }
              <button class="btn-ghost" data-action="test" data-id="${escapeHtml(s.id)}">${escapeHtml(t("测速", "Test"))}</button>
              <button class="btn-ghost" data-action="edit" data-id="${escapeHtml(s.id)}">${escapeHtml(t("编辑", "Edit"))}</button>
              <button class="btn-danger" data-action="delete" data-id="${escapeHtml(s.id)}">${escapeHtml(t("删除", "Delete"))}</button>
            </div>
          </div>
        </div>`
        )
        .join("")
    : `<div class="muted">${escapeHtml(t("尚未保存任何远程 Fava 服务器。", "No remote Fava servers saved yet."))}</div>`;

  body.innerHTML = `
    ${banner ? `<div class="section"><div class="badge badge-ok">${escapeHtml(banner)}</div></div>` : ""}
    ${
      active
        ? `<div class="section"><div class="row">
            <span class="badge badge-ok">${escapeHtml(t(`当前正在浏览远程：${active.name}`, `Viewing remote: ${active.name}`))}</span>
            <button class="btn-ghost" id="btn-remote-disconnect-top">${escapeHtml(t("切回本地账本", "Back to Local"))}</button>
          </div></div>`
        : ""
    }
    <div class="section">
      <div class="section-title">${escapeHtml(t("已保存服务器", "Saved Servers"))}</div>
      <div id="remote-test-status" class="muted hidden"></div>
      ${listHtml}
    </div>
    <div class="section">
      <div class="section-title">${escapeHtml(editing ? t(`编辑服务器：${editing.name}`, `Edit: ${editing.name}`) : t("添加远程 Fava 服务器", "Add Remote Fava Server"))}</div>
      <div class="grid-2">
        <div class="field">
          <label>${escapeHtml(t("名称", "Name"))}</label>
          <input type="text" id="rm-name" value="${escapeHtml(editing?.name || "")}" placeholder="${escapeHtml(t("例如 家用 NAS Fava", "e.g. Home NAS"))}" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("地址 URL（公网必须 https://）", "URL (https:// required for public)"))}</label>
          <input type="text" id="rm-url" value="${escapeHtml(editing?.url || "")}" placeholder="https://fava.example.com/" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("用户名（可选，Basic Auth）", "Username (optional)"))}</label>
          <input type="text" id="rm-user" value="${escapeHtml(editing?.username || "")}" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("密码或 Bearer Token（DPAPI 加密，留空保留原值）", "Password / Token (DPAPI encrypted)"))}</label>
          <input type="password" id="rm-secret" placeholder="${escapeHtml(editing?.has_secret ? t("已保存，留空则不修改", "Saved; leave blank to keep") : t("可选", "Optional"))}" />
        </div>
      </div>
      <div class="row">
        <button class="btn-primary" id="btn-rm-save">${escapeHtml(t("保存服务器", "Save"))}</button>
        <button class="btn-ghost" id="btn-rm-test">${escapeHtml(t("测试连接", "Test Connection"))}</button>
        ${editing ? `<button class="btn-ghost" id="btn-rm-cancel">${escapeHtml(t("取消编辑", "Cancel"))}</button>` : ""}
      </div>
    </div>
  `;

  el("btn-remote-disconnect-top")?.addEventListener("click", async () => {
    await invoke("remote_disconnect");
    await ctx.refreshState();
    await ctx.closePanel();
  });

  el("btn-rm-cancel")?.addEventListener("click", () => {
    editingId = null;
    showRemotePanel(ctx);
  });

  el("btn-rm-save")?.addEventListener("click", async () => {
    try {
      await invoke("remote_save", {
        id: editingId,
        name: el("rm-name").value.trim(),
        url: el("rm-url").value.trim(),
        username: el("rm-user").value.trim() || null,
        secret: el("rm-secret").value.trim() || null,
      });
      editingId = null;
      await showRemotePanel(ctx, t("远程服务器已保存。", "Remote server saved."));
    } catch (err) {
      const st = el("remote-test-status");
      st.classList.remove("hidden");
      st.textContent = String(err);
    }
  });

  el("btn-rm-test")?.addEventListener("click", async () => {
    const st = el("remote-test-status");
    st.classList.remove("hidden");
    st.textContent = t("正在测试连接…", "Testing…");
    try {
      const res = await invoke("remote_test", {
        url: el("rm-url").value.trim(),
        username: el("rm-user").value.trim() || null,
        secret: el("rm-secret").value.trim() || null,
        id: editingId,
      });
      st.innerHTML = `<span class="badge ${res.ok ? "badge-ok" : "badge-err"}">${escapeHtml(res.message)} · ${res.latency_ms} ms</span>`;
    } catch (err) {
      st.innerHTML = `<span class="badge badge-err">${escapeHtml(String(err))}</span>`;
    }
  });

  body.querySelectorAll("[data-action='connect']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      await invoke("remote_connect", { id: btn.dataset.id });
      await ctx.refreshState();
      await ctx.closePanel();
    });
  });

  body.querySelectorAll("[data-action='disconnect']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      await invoke("remote_disconnect");
      await ctx.refreshState();
      await ctx.closePanel();
    });
  });

  body.querySelectorAll("[data-action='edit']").forEach((btn) => {
    btn.addEventListener("click", () => {
      editingId = btn.dataset.id;
      showRemotePanel(ctx);
    });
  });

  body.querySelectorAll("[data-action='delete']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      await invoke("remote_delete", { id: btn.dataset.id });
      if (editingId === btn.dataset.id) editingId = null;
      await showRemotePanel(ctx, t("已删除服务器。", "Server removed."));
    });
  });

  body.querySelectorAll("[data-action='test']").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const srv = servers.find((x) => x.id === btn.dataset.id);
      if (!srv) return;
      const st = el("remote-test-status");
      st.classList.remove("hidden");
      st.textContent = t(`正在测试 ${srv.name}…`, `Testing ${srv.name}…`);
      try {
        const res = await invoke("remote_test", {
          url: srv.url,
          username: srv.username || null,
          secret: null,
          id: srv.id,
        });
        st.innerHTML = `<span class="badge ${res.ok ? "badge-ok" : "badge-err"}">${escapeHtml(srv.name)}: ${escapeHtml(res.message)} · ${res.latency_ms} ms</span>`;
      } catch (err) {
        st.innerHTML = `<span class="badge badge-err">${escapeHtml(String(err))}</span>`;
      }
    });
  });
}
