import { el, escapeHtml, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";

let activeTab = "github"; // "github" | "local"
let pollTimer = null;

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

function formatTime(ms) {
  if (!ms) return "—";
  try {
    return new Date(ms).toLocaleString();
  } catch {
    return String(ms);
  }
}

async function renderGitHubTab(container, ctx, banner = "") {
  stopPolling();
  const st = await invoke("github_get_state");
  const cfg = st.config;
  const authLabel = st.has_oauth
    ? `OAuth${cfg.oauth_login ? ` (${cfg.oauth_login})` : ""}`
    : st.has_pat
      ? "PAT"
      : t("未登录", "Not signed in");

  container.innerHTML = `
    ${banner ? `<div><span class="badge badge-ok">${escapeHtml(banner)}</span></div>` : ""}
    <div class="section">
      <div class="row">
        <div class="section-title grow">${escapeHtml(t("GitHub 凭据（Windows DPAPI 加密存储）", "GitHub Auth (DPAPI Encrypted)"))}</div>
        <span class="badge ${st.has_token ? "badge-ok" : "badge-idle"}">${escapeHtml(authLabel)}</span>
      </div>
      <div class="row">
        <button class="btn-primary" id="btn-gh-oauth">${escapeHtml(t("浏览器一键授权 (Device Flow)", "Sign in with Device Flow"))}</button>
        <a class="ext-link" href="${escapeHtml(st.install_app_url)}" target="_blank" rel="noreferrer">${escapeHtml(t("去 GitHub 安装/授权仓库", "Install App / Authorize Repos"))}</a>
        ${st.has_token ? `<button class="btn-danger" id="btn-gh-logout">${escapeHtml(t("清除凭据", "Sign out"))}</button>` : ""}
      </div>
      <div id="gh-device-box" class="hidden section" style="background:var(--surface);"></div>
      <div class="row">
        <input type="password" id="gh-pat-input" class="grow" placeholder="${escapeHtml(t("或粘贴 GitHub PAT（Fine-grained / Classic）", "Or paste a GitHub PAT"))}" />
        <button class="btn-ghost" id="btn-gh-save-pat">${escapeHtml(t("保存 PAT", "Save PAT"))}</button>
      </div>
      <div class="muted">${escapeHtml(t("与 Android 端共用纯标准库 github_sync.py 核心及 manifest 格式；Token 仅经 DPAPI 加密写入本地，绝不进入 config.json。", "Uses shared stdlib github_sync.py core with Android-compatible manifest. Tokens are encrypted via Windows DPAPI."))}</div>
    </div>

    <div class="section">
      <div class="row">
        <div class="section-title grow">${escapeHtml(t("仓库与同步目录", "Repository & Local Folder"))}</div>
        <button class="btn-ghost" id="btn-gh-load-repos" ${!st.has_token ? "disabled" : ""}>${escapeHtml(t("拉取授权仓库列表", "Load Repos"))}</button>
      </div>
      <div id="gh-repo-picker" class="hidden row"></div>
      <div class="grid-2">
        <div class="field">
          <label>${escapeHtml(t("仓库（owner/repo）", "Repository (owner/repo)"))}</label>
          <input type="text" id="gh-repo" value="${escapeHtml(cfg.repo)}" placeholder="owner/ledger" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("分支", "Branch"))}</label>
          <input type="text" id="gh-branch" value="${escapeHtml(cfg.branch || "main")}" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("主账本根文件", "Root file"))}</label>
          <input type="text" id="gh-root" value="${escapeHtml(cfg.root_file || "index.bean")}" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("本地托管目录", "Local folder"))}</label>
          <div class="row" style="flex-wrap:nowrap;">
            <input type="text" class="grow" id="gh-target" value="${escapeHtml(cfg.target_dir || st.default_target_dir)}" />
            <button class="btn-ghost" id="btn-gh-browse-dir">${escapeHtml(t("浏览…", "Browse…"))}</button>
          </div>
        </div>
      </div>
      <div class="row">
        <button class="btn-ghost" id="btn-gh-save-cfg">${escapeHtml(t("保存仓库配置", "Save Config"))}</button>
        <button class="btn-ghost" id="btn-gh-status" ${!cfg.repo ? "disabled" : ""}>${escapeHtml(t("检查云端状态", "Check Cloud"))}</button>
        <button class="btn-primary" id="btn-gh-sync" ${!cfg.repo ? "disabled" : ""}>${escapeHtml(t("立即增量同步", "Sync Now"))}</button>
      </div>
    </div>

    <div class="section">
      <div class="section-title">${escapeHtml(t("同步状态", "Sync Status"))}</div>
      <div class="kv">
        <div class="k">${escapeHtml(t("本地 Tree SHA", "Local Tree"))}</div><div><code>${escapeHtml(cfg.last_synced_tree ? cfg.last_synced_tree.slice(0, 12) : "—")}</code></div>
        <div class="k">${escapeHtml(t("上次同步时间", "Last Synced"))}</div><div>${escapeHtml(formatTime(cfg.last_synced_at_ms))}</div>
      </div>
      <div id="gh-cloud-result" class="muted">${escapeHtml(t("点击“检查云端状态”查看最新提交对比。", "Click Check Cloud to compare with latest remote commits."))}</div>
    </div>
  `;

  el("btn-gh-save-pat")?.addEventListener("click", async () => {
    const token = el("gh-pat-input").value.trim();
    if (!token) return;
    try {
      await invoke("github_save_pat", { token });
      await renderGitHubTab(container, ctx, t("PAT 已加密保存。", "PAT saved securely."));
    } catch (err) {
      el("gh-cloud-result").textContent = String(err);
    }
  });

  el("btn-gh-logout")?.addEventListener("click", async () => {
    await invoke("github_clear_auth");
    await renderGitHubTab(container, ctx, t("已清除 GitHub 凭据。", "GitHub credentials cleared."));
  });

  el("btn-gh-oauth")?.addEventListener("click", async () => {
    const box = el("gh-device-box");
    box.classList.remove("hidden");
    box.innerHTML = `<div class="muted">${escapeHtml(t("正在向 GitHub 申请设备授权码…", "Requesting device code…"))}</div>`;
    try {
      const start = await invoke("github_device_start", {
        customClientId: cfg.custom_client_id || null,
      });
      box.innerHTML = `
        <div class="row">
          <span>${escapeHtml(t("请在浏览器打开并输入授权码：", "Open GitHub and enter code:"))}</span>
          <code style="font-size:15px;font-weight:700;padding:4px 10px;">${escapeHtml(start.user_code)}</code>
          <button class="btn-ghost" id="btn-gh-copy-code">${escapeHtml(t("复制", "Copy"))}</button>
          <a class="ext-link" href="${escapeHtml(start.verification_uri)}" target="_blank" rel="noreferrer">${escapeHtml(start.verification_uri)}</a>
        </div>
        <div class="muted" id="gh-poll-status">${escapeHtml(t("等待你在浏览器确认授权…", "Waiting for authorization in browser…"))}</div>
      `;
      el("btn-gh-copy-code")?.addEventListener("click", () => {
        navigator.clipboard?.writeText(start.user_code).catch(() => {});
        el("btn-gh-copy-code").textContent = t("已复制", "Copied");
      });
      const intervalMs = Math.max(5, Number(start.interval || 5)) * 1000;
      pollTimer = setInterval(async () => {
        try {
          const poll = await invoke("github_device_poll", {
            deviceCode: start.device_code,
            customClientId: cfg.custom_client_id || null,
          });
          if (poll.status === "authorized") {
            stopPolling();
            await renderGitHubTab(
              container,
              ctx,
              t(`授权成功：${poll.login || "GitHub"}`, `Authorized: ${poll.login || "GitHub"}`)
            );
          } else if (poll.status === "expired" || poll.status === "denied") {
            stopPolling();
            const ps = el("gh-poll-status");
            if (ps) ps.textContent = t(`授权已结束：${poll.status}`, `Authorization ended: ${poll.status}`);
          } else if (poll.status === "error") {
            stopPolling();
            const ps = el("gh-poll-status");
            if (ps) ps.textContent = poll.message || poll.code;
          }
        } catch (err) {
          stopPolling();
          const ps = el("gh-poll-status");
          if (ps) ps.textContent = String(err);
        }
      }, intervalMs);
    } catch (err) {
      box.innerHTML = `<div class="badge badge-err">${escapeHtml(String(err))}</div>`;
    }
  });

  el("btn-gh-browse-dir")?.addEventListener("click", async () => {
    const picked = await invoke("pick_directory");
    if (picked) el("gh-target").value = picked;
  });

  const saveCfg = async () => {
    await invoke("github_save_config", {
      input: {
        repo: el("gh-repo").value.trim(),
        branch: el("gh-branch").value.trim() || "main",
        root_file: el("gh-root").value.trim() || "index.bean",
        target_dir: el("gh-target").value.trim(),
        custom_client_id: cfg.custom_client_id || "",
      },
    });
  };

  el("btn-gh-save-cfg")?.addEventListener("click", async () => {
    await saveCfg();
    await renderGitHubTab(container, ctx, t("仓库配置已保存。", "Repository config saved."));
  });

  el("btn-gh-load-repos")?.addEventListener("click", async () => {
    const btn = el("btn-gh-load-repos");
    btn.disabled = true;
    try {
      const data = await invoke("github_list_repos");
      const repos = data.repos || [];
      const picker = el("gh-repo-picker");
      picker.classList.remove("hidden");
      if (!repos.length) {
        picker.innerHTML = `<span class="muted">${escapeHtml(t("未找到已授权仓库，请先安装/授权 GitHub App。", "No authorized repositories found."))}</span>`;
      } else {
        picker.innerHTML = `
          <select class="control grow" id="gh-repo-select">
            <option value="">${escapeHtml(t("选择一个仓库…", "Select a repository…"))}</option>
            ${repos
              .map(
                (r) =>
                  `<option value="${escapeHtml(r.full_name)}" data-branch="${escapeHtml(r.default_branch)}">${escapeHtml(r.full_name)}${r.is_private ? " (private)" : ""}</option>`
              )
              .join("")}
          </select>
        `;
        el("gh-repo-select").addEventListener("change", (e) => {
          const opt = e.target.selectedOptions[0];
          if (!opt || !opt.value) return;
          el("gh-repo").value = opt.value;
          if (opt.dataset.branch) el("gh-branch").value = opt.dataset.branch;
        });
      }
    } catch (err) {
      el("gh-cloud-result").textContent = String(err);
    } finally {
      btn.disabled = false;
    }
  });

  el("btn-gh-status")?.addEventListener("click", async () => {
    const out = el("gh-cloud-result");
    out.textContent = t("正在查询云端状态…", "Checking cloud status…");
    try {
      await saveCfg();
      const data = await invoke("github_cloud_status");
      const head = data.head_tree_sha || "";
      const upToDate = cfg.last_synced_tree && cfg.last_synced_tree === head;
      const commitsHtml = (data.commits || [])
        .map(
          (c) =>
            `<div class="muted"><code>${escapeHtml((c.sha || "").slice(0, 7))}</code> ${escapeHtml(c.title)} · ${escapeHtml(c.author)}</div>`
        )
        .join("");
      out.innerHTML = `
        <div class="row">
          <span class="badge ${upToDate ? "badge-ok" : "badge-warn"}">${escapeHtml(upToDate ? t("已是最新", "Up to date") : t("有更新可同步", "Updates available"))}</span>
          <span class="muted">${escapeHtml(t("云端 Tree SHA：", "Remote Tree: "))}<code>${escapeHtml(head.slice(0, 12))}</code></span>
        </div>
        ${commitsHtml}
      `;
    } catch (err) {
      out.textContent = String(err);
    }
  });

  el("btn-gh-sync")?.addEventListener("click", async () => {
    const btn = el("btn-gh-sync");
    btn.disabled = true;
    btn.textContent = t("正在同步…", "Syncing…");
    try {
      await saveCfg();
      const res = await invoke("github_sync_now");
      await ctx.refreshState();
      const summary = t(
        `同步完成：下载 ${res.downloaded}、跳过 ${res.skipped}、删除 ${res.deleted}（共 ${res.total_files} 个文件）。已设为当前账本。`,
        `Synced: ${res.downloaded} downloaded, ${res.skipped} skipped, ${res.deleted} deleted (${res.total_files} total).`
      );
      await renderGitHubTab(container, ctx, summary);
    } catch (err) {
      el("gh-cloud-result").textContent = String(err);
      btn.disabled = false;
      btn.textContent = t("立即增量同步", "Sync Now");
    }
  });
}

async function renderLocalGitTab(container, ctx, actionOutput = "") {
  stopPolling();
  container.innerHTML = `<div class="section"><div class="muted">${escapeHtml(t("正在读取本地 Git 状态…", "Reading local Git status…"))}</div></div>`;
  try {
    const st = await invoke("git_status");
    container.innerHTML = `
      <div class="section">
        <div class="kv">
          <div class="k">${escapeHtml(t("仓库目录", "Repository"))}</div><div>${escapeHtml(st.repo_dir || "—")}</div>
          <div class="k">${escapeHtml(t("状态", "Status"))}</div><div>${st.available ? escapeHtml(st.summary || t("正常", "OK")) : escapeHtml(st.message)}</div>
        </div>
        <div class="row">
          <button class="btn-ghost" id="btn-git-refresh" ${!st.available ? "disabled" : ""}>${escapeHtml(t("刷新状态", "Refresh"))}</button>
          <button class="btn-primary" id="btn-git-pull" ${!st.available ? "disabled" : ""}>Pull（--ff-only）</button>
          <button class="btn-primary" id="btn-git-push" ${!st.available ? "disabled" : ""}>Push</button>
        </div>
        ${
          st.available
            ? `
          <div class="row">
            <input type="text" id="git-commit-msg" class="grow" placeholder="${escapeHtml(t("输入提交信息（将执行 git add -A && git commit -m ...）", "Commit message"))}" />
            <button class="btn-ghost" id="btn-git-commit">${escapeHtml(t("提交更改 (Commit)", "Commit"))}</button>
          </div>`
            : ""
        }
      </div>
      ${st.status_output ? `<div class="section"><div class="section-title">git status -sb</div><pre class="output">${escapeHtml(st.status_output)}</pre></div>` : ""}
      ${actionOutput ? `<div class="section"><div class="section-title">${escapeHtml(t("命令输出", "Output"))}</div><pre class="output">${escapeHtml(actionOutput)}</pre></div>` : ""}
    `;
    if (st.available) {
      el("btn-git-refresh")?.addEventListener("click", () => renderLocalGitTab(container, ctx));
      el("btn-git-pull")?.addEventListener("click", async () => {
        el("btn-git-pull").disabled = true;
        const out = await invoke("git_pull");
        await renderLocalGitTab(container, ctx, out.output || (out.ok ? "Pull 完成。" : "Pull 失败。"));
      });
      el("btn-git-push")?.addEventListener("click", async () => {
        el("btn-git-push").disabled = true;
        const out = await invoke("git_push");
        await renderLocalGitTab(container, ctx, out.output || (out.ok ? "Push 完成。" : "Push 失败。"));
      });
      el("btn-git-commit")?.addEventListener("click", async () => {
        const msg = el("git-commit-msg").value.trim();
        if (!msg) return;
        el("btn-git-commit").disabled = true;
        try {
          const out = await invoke("git_commit", { message: msg });
          await renderLocalGitTab(container, ctx, out.output || (out.ok ? "Commit 完成。" : "Commit 失败。"));
        } catch (err) {
          await renderLocalGitTab(container, ctx, String(err));
        }
      });
    }
  } catch (err) {
    container.innerHTML = `<div class="section"><pre class="output">${escapeHtml(err)}</pre></div>`;
  }
}

export async function showGitPanel(ctx, tab = null) {
  if (tab) activeTab = tab;
  await ctx.openPanel("git", t("同步（GitHub / 本地 Git）", "Sync (GitHub / Local Git)"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");
  body.innerHTML = `
    <div class="filter-pills">
      <button class="pill ${activeTab === "github" ? "active" : ""}" data-git-tab="github">${escapeHtml(t("GitHub 云端同步", "GitHub Sync"))}</button>
      <button class="pill ${activeTab === "local" ? "active" : ""}" data-git-tab="local">${escapeHtml(t("本地 Git 仓库", "Local Git Repo"))}</button>
    </div>
    <div id="git-tab-body" style="display:flex;flex-direction:column;gap:14px;"></div>
  `;

  body.querySelectorAll("[data-git-tab]").forEach((btn) => {
    btn.addEventListener("click", () => showGitPanel(ctx, btn.dataset.gitTab));
  });

  const container = el("git-tab-body");
  if (activeTab === "local") {
    await renderLocalGitTab(container, ctx);
  } else {
    await renderGitHubTab(container, ctx);
  }
}
