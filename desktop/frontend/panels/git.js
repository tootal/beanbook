import { el, escapeHtml, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";

export async function showGitPanel(ctx) {
  await ctx.openPanel("git", t("Git 同步（本地仓库模式）", "Git Sync (Local Repo)"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");
  body.innerHTML = `<div class="section"><div class="muted">${escapeHtml(t("正在读取 Git 状态…", "Reading Git status…"))}</div></div>`;

  const render = (st, actionOutput = "") => {
    body.innerHTML = `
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
        <div class="muted">${escapeHtml(t("提示：GitHub OAuth / PAT 免 clone 托管同步将在 Phase 2 接入共享 Python 引擎。", "Note: GitHub OAuth / PAT managed sync is planned for Phase 2."))}</div>
      </div>
      ${st.status_output ? `<div class="section"><div class="section-title">git status -sb</div><pre class="output">${escapeHtml(st.status_output)}</pre></div>` : ""}
      ${actionOutput ? `<div class="section"><div class="section-title">${escapeHtml(t("命令输出", "Output"))}</div><pre class="output">${escapeHtml(actionOutput)}</pre></div>` : ""}
    `;
    if (st.available) {
      el("btn-git-refresh").addEventListener("click", () => showGitPanel(ctx));
      el("btn-git-pull").addEventListener("click", async () => {
        el("btn-git-pull").disabled = true;
        const out = await invoke("git_pull");
        const latest = await invoke("git_status");
        render(latest, out.output || (out.ok ? t("Pull 完成。", "Pull completed.") : t("Pull 失败。", "Pull failed.")));
      });
      el("btn-git-push").addEventListener("click", async () => {
        el("btn-git-push").disabled = true;
        const out = await invoke("git_push");
        const latest = await invoke("git_status");
        render(latest, out.output || (out.ok ? t("Push 完成。", "Push completed.") : t("Push 失败。", "Push failed.")));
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
