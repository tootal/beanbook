import { el, escapeHtml, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";
import { renderQrSvg } from "../components/qrcode.js";

export async function showSharingPanel(ctx, banner = "") {
  await ctx.openPanel("sharing", t("局域网 Wi-Fi 共享", "LAN Wi-Fi Sharing"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");
  body.innerHTML = `<div class="section"><div class="muted">${escapeHtml(t("正在查询共享状态…", "Checking share status…"))}</div></div>`;

  let st;
  try {
    st = await invoke("share_status");
  } catch (err) {
    body.innerHTML = `
      <div class="section">
        <div class="badge badge-warn">${escapeHtml(t("共享暂不可用", "Sharing unavailable"))}</div>
        <div class="muted">${escapeHtml(String(err))}</div>
      </div>
    `;
    return;
  }

  const active = Boolean(st.active);
  const detectedHost = st.detected_host || "";
  let qrHtml = "";
  if (active && st.url) {
    try {
      qrHtml = renderQrSvg(st.url, 148);
    } catch {
      qrHtml = "";
    }
  }

  body.innerHTML = `
    ${banner ? `<div class="section"><div class="badge badge-warn">${escapeHtml(banner)}</div></div>` : ""}
    <div class="section">
      <div class="row">
        <span class="badge ${active ? "badge-ok" : "badge-idle"}">${escapeHtml(active ? t("正在共享", "Sharing active") : t("未开启", "Stopped"))}</span>
        <span class="muted">${escapeHtml(t("复用共享 Python 引擎 sharing.py，仅限局域网私有 IP 访问，需账号密码登录。", "Powered by shared sharing.py. Restricted to private LAN addresses with sign-in."))}</span>
      </div>
      ${
        active
          ? `
        <div class="row" style="align-items:flex-start;gap:16px;">
          <div class="kv grow">
            <div class="k">${escapeHtml(t("访问地址", "URL"))}</div>
            <div>
              <div class="share-url-box">
                <span class="grow">${escapeHtml(st.url || "")}</span>
                <button class="btn-ghost" id="btn-copy-share-url">${escapeHtml(t("复制", "Copy"))}</button>
              </div>
            </div>
            <div class="k">${escapeHtml(t("用户名", "Username"))}</div><div>${escapeHtml(st.username || "")}</div>
            <div class="k">${escapeHtml(t("编辑权限", "Editing"))}</div><div>${escapeHtml(st.allow_edits ? t("允许编辑", "Read & write") : t("仅只读", "Read-only"))}</div>
            <div class="k">${escapeHtml(t("会话统计", "Stats"))}</div><div><code>${escapeHtml(st.stats || "")}</code></div>
          </div>
          ${qrHtml ? `<div style="text-align:center;flex-shrink:0;"><div style="padding:6px;background:#fff;border-radius:8px;border:1px solid var(--border);display:inline-block;">${qrHtml}</div><div class="muted" style="margin-top:4px;">${escapeHtml(t("手机扫码访问", "Scan on phone"))}</div></div>` : ""}
        </div>
        <div class="muted">${escapeHtml(t("提示：HTTP 明文传输，请仅在可信家庭/办公局域网使用。", "Warning: unencrypted HTTP. Use only on trusted local networks."))}</div>
        <div class="row">
          <button class="btn-danger" id="btn-share-stop">${escapeHtml(t("停止共享", "Stop Sharing"))}</button>
          <button class="btn-ghost" id="btn-share-refresh">${escapeHtml(t("刷新状态", "Refresh"))}</button>
        </div>`
          : `
        <div class="grid-2">
          <div class="field">
            <label>${escapeHtml(t("监听 IP（留空自动探测）", "Host IP (blank = auto)"))}</label>
            <input type="text" id="share-host" value="${escapeHtml(detectedHost)}" placeholder="${escapeHtml(t("例如 192.168.1.100", "e.g. 192.168.1.100"))}" />
          </div>
          <div class="field">
            <label>${escapeHtml(t("端口", "Port"))}</label>
            <input type="number" id="share-port" value="5001" min="1" max="65535" />
          </div>
          <div class="field">
            <label>${escapeHtml(t("登录用户名", "Username"))}</label>
            <input type="text" id="share-user" value="beanbook" />
          </div>
          <div class="field">
            <label>${escapeHtml(t("登录密码", "Password"))}</label>
            <input type="password" id="share-pass" placeholder="${escapeHtml(t("必填，不会明文保存到配置", "Required, never stored in plaintext"))}" />
          </div>
        </div>
        <label class="checkbox-row">
          <input type="checkbox" id="share-edits" />
          <span>${escapeHtml(t("允许已登录设备在 Fava 编辑器中保存修改（默认只读）", "Allow signed-in browsers to edit files (read-only by default)"))}</span>
        </label>
        <div class="row">
          <button class="btn-primary" id="btn-share-start">${escapeHtml(t("开启局域网共享", "Start Sharing"))}</button>
        </div>`
      }
    </div>
  `;

  if (active) {
    el("btn-copy-share-url")?.addEventListener("click", async () => {
      try {
        await navigator.clipboard.writeText(st.url || "");
        el("btn-copy-share-url").textContent = t("已复制", "Copied");
      } catch {
        // Ignore clipboard errors in restricted contexts.
      }
    });
    el("btn-share-stop")?.addEventListener("click", async () => {
      el("btn-share-stop").disabled = true;
      try {
        await invoke("share_stop");
        await showSharingPanel(ctx, t("已停止共享。", "Sharing stopped."));
      } catch (err) {
        await showSharingPanel(ctx, String(err));
      }
    });
    el("btn-share-refresh")?.addEventListener("click", () => showSharingPanel(ctx));
  } else {
    el("btn-share-start")?.addEventListener("click", async () => {
      const btn = el("btn-share-start");
      const host = el("share-host").value.trim() || null;
      const port = parseInt(el("share-port").value, 10) || 5001;
      const username = el("share-user").value.trim();
      const password = el("share-pass").value;
      const allowEdits = el("share-edits").checked;
      if (!username || !password) {
        await showSharingPanel(ctx, t("请填写用户名和密码。", "Username and password are required."));
        return;
      }
      btn.disabled = true;
      btn.textContent = t("正在启动…", "Starting…");
      try {
        await invoke("share_start", { host, port, username, password, allowEdits });
        await showSharingPanel(ctx, t("局域网共享已开启。", "LAN sharing started."));
      } catch (err) {
        await showSharingPanel(ctx, String(err));
      }
    });
  }
}
