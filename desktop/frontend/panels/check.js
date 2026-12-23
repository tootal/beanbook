import { el, escapeHtml, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";

export async function showCheckPanel(ctx) {
  await ctx.openPanel("check", t("bean-check 账本校验", "bean-check"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");
  body.innerHTML = `<div class="section"><div class="muted">${escapeHtml(t("正在运行 beancount.scripts.check…", "Running beancount.scripts.check…"))}</div></div>`;
  try {
    const res = await invoke("run_bean_check");
    const statusClass = res.ok ? "badge-ok" : "badge-err";
    const statusText = res.ok
      ? t("校验通过（0 错误）", "Passed (0 errors)")
      : t(`校验失败（退出码 ${res.exit_code}）`, `Failed (exit ${res.exit_code})`);
    const outText = res.output || t("无输出。", "No output.");
    body.innerHTML = `
      <div class="section">
        <div class="row">
          <span class="badge ${statusClass}">${escapeHtml(statusText)}</span>
          <span class="muted">${escapeHtml(t(`耗时 ${res.duration_ms} ms`, `${res.duration_ms} ms`))} · ${escapeHtml(res.python_path)}</span>
          <button class="btn-ghost" id="btn-rerun-check">${escapeHtml(t("重新校验", "Re-run"))}</button>
        </div>
      </div>
      <div class="section">
        <div class="section-title">${escapeHtml(t("校验输出", "Output"))}</div>
        <pre class="output">${escapeHtml(outText)}</pre>
      </div>
    `;
    el("btn-rerun-check").addEventListener("click", () => showCheckPanel(ctx));
  } catch (err) {
    body.innerHTML = `<div class="section"><div class="badge badge-err">${escapeHtml(t("无法执行校验", "Check failed"))}</div><pre class="output">${escapeHtml(err)}</pre></div>`;
  }
}
