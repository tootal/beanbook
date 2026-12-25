import { el, escapeHtml, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";

function todayIso() {
  const d = new Date();
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, "0");
  const day = String(d.getDate()).padStart(2, "0");
  return `${y}-${m}-${day}`;
}

export async function showDocumentsPanel(ctx, banner = "", lastDestDir = "") {
  await ctx.openPanel("documents", t("票据与文档归档", "Document Filing"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");

  let accounts = [];
  try {
    const meta = await invoke("entry_meta");
    accounts = meta.accounts || [];
  } catch {
    // Allow manual entry even if engine isn't ready
  }

  const accListHtml = accounts.map((a) => `<option value="${escapeHtml(a)}"></option>`).join("");

  body.innerHTML = `
    <datalist id="doc-accounts">${accListHtml}</datalist>
    ${
      banner
        ? `<div class="section"><div class="row">
            <span class="badge badge-ok">${escapeHtml(banner)}</span>
            ${lastDestDir ? `<button class="btn-ghost" id="btn-doc-open-dir">${escapeHtml(t("打开归档目录", "Open Folder"))}</button>` : ""}
          </div></div>`
        : ""
    }
    <div class="section">
      <div class="muted">${escapeHtml(t("将本地 PDF/图片票据按 Beancount 自动发现规范归档至 documents/<账户路径>/<YYYY-MM-DD>.<文件名>。", "Copies local PDFs/images into documents/<Account>/<YYYY-MM-DD>.<filename> for Beancount discovery."))}</div>
      <div class="field">
        <label>${escapeHtml(t("源文件（PDF / 图片 / CSV / TXT）", "Source file"))}</label>
        <div class="row" style="flex-wrap:nowrap;">
          <input type="text" class="grow" id="doc-src" placeholder="C:\\path\\to\\receipt.pdf" />
          <button class="btn-ghost" id="btn-doc-browse">${escapeHtml(t("选择文件…", "Browse…"))}</button>
        </div>
      </div>
      <div class="grid-2">
        <div class="field">
          <label>${escapeHtml(t("目标账户", "Account"))}</label>
          <input type="text" id="doc-account" list="doc-accounts" placeholder="Expenses:Food:Dining" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("日期", "Date"))}</label>
          <input type="text" id="doc-date" value="${escapeHtml(todayIso())}" placeholder="YYYY-MM-DD" />
        </div>
      </div>
      <div class="row">
        <button class="btn-primary" id="btn-doc-file">${escapeHtml(t("归档到账本目录", "File Document"))}</button>
        <span class="muted" id="doc-msg"></span>
      </div>
    </div>
  `;

  el("btn-doc-open-dir")?.addEventListener("click", () => {
    invoke("open_path_in_explorer", { path: lastDestDir });
  });

  el("btn-doc-browse").addEventListener("click", async () => {
    const picked = await invoke("document_pick_file");
    if (picked) el("doc-src").value = picked;
  });

  el("btn-doc-file").addEventListener("click", async () => {
    const sourcePath = el("doc-src").value.trim();
    const account = el("doc-account").value.trim();
    const date = el("doc-date").value.trim();
    const msg = el("doc-msg");
    if (!sourcePath || !account || !date) {
      msg.textContent = t("请完整填写源文件、目标账户和日期。", "Source file, account, and date are required.");
      return;
    }
    el("btn-doc-file").disabled = true;
    try {
      const res = await invoke("document_file_copy", { sourcePath, account, date });
      await showDocumentsPanel(
        ctx,
        t(`已归档至：${res.relative_path}`, `Filed: ${res.relative_path}`),
        res.dest_dir
      );
    } catch (err) {
      msg.textContent = String(err);
      el("btn-doc-file").disabled = false;
    }
  });
}
