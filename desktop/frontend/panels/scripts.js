import { el, escapeHtml, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";

const RECENT_KEY = "beanbook_desktop_recent_scripts";
let activeHandle = null;

function loadRecent() {
  try {
    const raw = JSON.parse(localStorage.getItem(RECENT_KEY) || "[]");
    return Array.isArray(raw) ? raw.slice(0, 8) : [];
  } catch {
    return [];
  }
}

function saveRecent(path) {
  const clean = path.trim();
  if (!clean) return;
  const list = [clean, ...loadRecent().filter((p) => p !== clean)].slice(0, 8);
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(list));
  } catch {
    // ignore
  }
}

export async function showScriptsPanel(ctx) {
  await ctx.openPanel("scripts", t("脚本运行器", "Script Runner"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");
  const recent = loadRecent();

  body.innerHTML = `
    <div class="section">
      <div class="muted">${escapeHtml(t("复用共享 plugins.py 在当前账本环境中运行自定义 Python 脚本（sys.argv[1] 为当前主账本路径），支持超时保护与取消。", "Runs Python scripts via shared plugins.py with ledger path as sys.argv[1], timeout guard, and cancel."))}</div>
      <div class="grid-2">
        <div class="field">
          <label>${escapeHtml(t("Python 脚本路径 (.py)", "Python script path (.py)"))}</label>
          <div class="row" style="flex-wrap:nowrap;">
            <input type="text" class="grow" id="sc-path" value="${escapeHtml(recent[0] || "")}" placeholder="C:\\path\\to\\script.py" />
            <button class="btn-ghost" id="btn-sc-browse">${escapeHtml(t("浏览…", "Browse…"))}</button>
          </div>
        </div>
        <div class="field">
          <label>${escapeHtml(t("超时时间（秒，0 表示不限）", "Timeout (seconds, 0 = unlimited)"))}</label>
          <input type="number" id="sc-timeout" value="30" min="0" max="600" />
        </div>
      </div>
      ${
        recent.length
          ? `<div class="filter-pills">
              ${recent
                .map((p) => {
                  const short = p.split(/[\\/]/).pop();
                  return `<button class="pill" data-recent="${escapeHtml(p)}" title="${escapeHtml(p)}">${escapeHtml(short)}</button>`;
                })
                .join("")}
            </div>`
          : ""
      }
      <div class="row">
        <button class="btn-primary" id="btn-sc-run">${escapeHtml(t("运行脚本", "Run Script"))}</button>
        <button class="btn-danger" id="btn-sc-cancel" disabled>${escapeHtml(t("取消运行", "Cancel"))}</button>
        <span class="badge badge-idle" id="sc-badge">${escapeHtml(t("就绪", "Ready"))}</span>
      </div>
    </div>

    <div class="section">
      <div class="section-title">${escapeHtml(t("脚本输出", "Output"))}</div>
      <pre class="output" id="sc-output">${escapeHtml(t("尚未运行脚本。", "No script output yet."))}</pre>
    </div>
  `;

  el("btn-sc-browse").addEventListener("click", async () => {
    const picked = await invoke("pick_python_script");
    if (picked) el("sc-path").value = picked;
  });

  body.querySelectorAll("[data-recent]").forEach((btn) => {
    btn.addEventListener("click", () => {
      el("sc-path").value = btn.dataset.recent;
    });
  });

  el("btn-sc-cancel").addEventListener("click", async () => {
    if (!activeHandle) return;
    el("btn-sc-cancel").disabled = true;
    await invoke("script_cancel", { handle: activeHandle }).catch(() => {});
  });

  el("btn-sc-run").addEventListener("click", async () => {
    const scriptPath = el("sc-path").value.trim();
    if (!scriptPath) return;
    const timeoutSeconds = Number(el("sc-timeout").value) || 0;
    activeHandle = `desktop-${Date.now()}`;
    saveRecent(scriptPath);

    el("btn-sc-run").disabled = true;
    el("btn-sc-cancel").disabled = false;
    el("sc-badge").className = "badge badge-loading";
    el("sc-badge").textContent = t("运行中…", "Running…");
    el("sc-output").textContent = t("正在执行脚本…", "Executing…");

    try {
      const resp = await invoke("script_run", {
        scriptPath,
        timeoutSeconds,
        handle: activeHandle,
      });
      const r = resp.result || {};
      const ms = Math.round(r.duration_ms || 0);
      if (r.ok) {
        el("sc-badge").className = "badge badge-ok";
        el("sc-badge").textContent = t(`完成 (${ms} ms)`, `OK (${ms} ms)`);
        el("sc-output").textContent = r.output || t("（无标准输出）", "(no output)");
      } else if (r.cancelled) {
        el("sc-badge").className = "badge badge-warn";
        el("sc-badge").textContent = t("已取消", "Cancelled");
        el("sc-output").textContent = (r.output || "") + "\n[cancelled]";
      } else if (r.timed_out) {
        el("sc-badge").className = "badge badge-warn";
        el("sc-badge").textContent = t(`超时 (${ms} ms)`, `Timed out (${ms} ms)`);
        el("sc-output").textContent = (r.output || "") + "\n" + (r.error || "");
      } else {
        el("sc-badge").className = "badge badge-err";
        el("sc-badge").textContent = t(`出错 (${r.error_type || "Error"})`, `Error`);
        el("sc-output").textContent = ((r.output || "") + "\n" + (r.error || "")).trim();
      }
    } catch (err) {
      el("sc-badge").className = "badge badge-err";
      el("sc-badge").textContent = t("执行失败", "Failed");
      el("sc-output").textContent = String(err);
    } finally {
      activeHandle = null;
      el("btn-sc-run").disabled = false;
      el("btn-sc-cancel").disabled = true;
    }
  });
}
