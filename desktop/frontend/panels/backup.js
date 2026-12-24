import { el, escapeHtml, formatBytes, state, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";

let inspectedInfo = null;

export async function showBackupPanel(ctx, banner = "") {
  await ctx.refreshState();
  await ctx.openPanel("backup", t("备份与恢复 (.bcaz)", "Backup & Restore (.bcaz)"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");
  const activePath = state.appState?.config?.active_ledger || "";
  const activeEntry = state.appState?.config?.ledgers?.find((l) => l.path === activePath);

  const inspectHtml = inspectedInfo
    ? `
      <div class="kv">
        <div class="k">${escapeHtml(t("项目名称", "Project"))}</div><div>${escapeHtml(inspectedInfo.project_title || inspectedInfo.project_id)}</div>
        <div class="k">${escapeHtml(t("创建时间", "Created"))}</div><div>${escapeHtml(inspectedInfo.created_at)}</div>
        <div class="k">${escapeHtml(t("文件数 / 原大小", "Files / Size"))}</div><div>${inspectedInfo.file_count} / ${escapeHtml(formatBytes(inspectedInfo.total_bytes))}</div>
        <div class="k">${escapeHtml(t("归档大小", "Archive Size"))}</div><div>${escapeHtml(formatBytes(inspectedInfo.archive_bytes))}</div>
        <div class="k">${escapeHtml(t("加密状态", "Encryption"))}</div>
        <div>
          <span class="badge ${inspectedInfo.encrypted ? "badge-warn" : "badge-ok"}">${escapeHtml(inspectedInfo.encrypted ? inspectedInfo.cipher : t("明文（与 Android 完全互通）", "Plaintext (Android compatible)"))}</span>
        </div>
      </div>
      ${
        !inspectedInfo.supported_decrypt
          ? `<div class="muted" style="color:var(--err);">${escapeHtml(t("提示：此归档使用 Android 端 AES-GCM 加密，当前纯标准库解码器暂不支持解密该格式。", "Note: Android AES-GCM encrypted archives cannot yet be decrypted by the stdlib helper."))}</div>`
          : ""
      }
    `
    : `<div class="muted">${escapeHtml(t("选择一个 .bcaz 备份文件即可查看明文清单（无需口令）。", "Pick a .bcaz file to inspect its plaintext manifest without a passphrase."))}</div>`;

  body.innerHTML = `
    ${banner ? `<div class="section"><div class="badge badge-ok">${escapeHtml(banner)}</div></div>` : ""}
    <div class="section">
      <div class="section-title">${escapeHtml(t("创建账本备份", "Create Backup"))}</div>
      <div class="muted">${escapeHtml(
        activeEntry
          ? t(`当前账本：${activeEntry.name}（自动排除 .git / .venv / __pycache__）`, `Active ledger: ${activeEntry.name} (excludes .git/.venv/__pycache__)`)
          : t("请先添加并选中一个本地账本。", "Select a local ledger first.")
      )}</div>
      <div class="field">
        <label>${escapeHtml(t("保存位置 (.bcaz)", "Output file (.bcaz)"))}</label>
        <div class="row" style="flex-wrap:nowrap;">
          <input type="text" class="grow" id="bk-save-path" placeholder="C:\\path\\to\\backup.bcaz" />
          <button class="btn-ghost" id="btn-bk-browse-save">${escapeHtml(t("浏览…", "Browse…"))}</button>
        </div>
      </div>
      <div class="field">
        <label>${escapeHtml(t("加密口令（留空为明文 ZIP，推荐默认明文便于长期兼容与 Android 互通）", "Passphrase (optional; blank = plaintext ZIP compatible with Android)"))}</label>
        <input type="password" id="bk-create-pass" placeholder="${escapeHtml(t("可选：忘记口令将无法恢复", "Optional; forgotten passphrases cannot be recovered"))}" />
      </div>
      <div class="row">
        <button class="btn-primary" id="btn-bk-create" ${!activeEntry ? "disabled" : ""}>${escapeHtml(t("立即创建备份", "Create Backup"))}</button>
        <span class="muted" id="bk-create-msg"></span>
      </div>
    </div>

    <div class="section">
      <div class="section-title">${escapeHtml(t("检视与恢复备份", "Inspect & Restore"))}</div>
      <div class="field">
        <label>${escapeHtml(t("备份文件 (.bcaz)", "Archive file (.bcaz)"))}</label>
        <div class="row" style="flex-wrap:nowrap;">
          <input type="text" class="grow" id="bk-open-path" value="${escapeHtml(inspectedInfo?.archive_path || "")}" placeholder="C:\\path\\to\\backup.bcaz" />
          <button class="btn-ghost" id="btn-bk-browse-open">${escapeHtml(t("选择并检视…", "Pick & Inspect…"))}</button>
        </div>
      </div>
      <div id="bk-inspect-area">${inspectHtml}</div>
      <div class="grid-2">
        <div class="field">
          <label>${escapeHtml(t("恢复目标目录", "Restore folder"))}</label>
          <div class="row" style="flex-wrap:nowrap;">
            <input type="text" class="grow" id="bk-restore-dir" placeholder="C:\\path\\to\\restored-ledger" />
            <button class="btn-ghost" id="btn-bk-browse-dir">${escapeHtml(t("浏览…", "Browse…"))}</button>
          </div>
        </div>
        <div class="field">
          <label>${escapeHtml(t("解密口令（若备份已加密）", "Passphrase (if encrypted)"))}</label>
          <input type="password" id="bk-restore-pass" />
        </div>
      </div>
      <label class="checkbox-row">
        <input type="checkbox" id="bk-add-ledger" checked />
        <span>${escapeHtml(t("恢复完成后自动将主账本加入列表并设为当前账本", "Add restored ledger and set as active"))}</span>
      </label>
      <div class="row">
        <button class="btn-primary" id="btn-bk-restore">${escapeHtml(t("校验并恢复备份", "Verify & Restore"))}</button>
        <span class="muted" id="bk-restore-msg"></span>
      </div>
    </div>
  `;

  el("btn-bk-browse-save")?.addEventListener("click", async () => {
    const safeName = (activeEntry?.name || "beanbook").replace(/[^a-zA-Z0-9_-]+/g, "-");
    const picked = await invoke("backup_pick_save_path", { defaultName: `${safeName}.bcaz` });
    if (picked) el("bk-save-path").value = picked;
  });

  el("btn-bk-create")?.addEventListener("click", async () => {
    const outPath = el("bk-save-path").value.trim();
    const msg = el("bk-create-msg");
    if (!outPath) {
      msg.textContent = t("请先选择保存位置。", "Please pick an output file.");
      return;
    }
    const btn = el("btn-bk-create");
    btn.disabled = true;
    msg.textContent = t("正在打包…", "Creating archive…");
    try {
      const res = await invoke("backup_create", {
        outputPath: outPath,
        passphrase: el("bk-create-pass").value || null,
      });
      msg.textContent = t(
        `已完成：${res.file_count} 个文件，归档大小 ${formatBytes(res.archive_bytes)}`,
        `Done: ${res.file_count} files (${formatBytes(res.archive_bytes)})`
      );
    } catch (err) {
      msg.textContent = String(err);
    } finally {
      btn.disabled = false;
    }
  });

  el("btn-bk-browse-open")?.addEventListener("click", async () => {
    const picked = await invoke("backup_pick_open_path");
    if (!picked) return;
    el("bk-open-path").value = picked;
    try {
      inspectedInfo = await invoke("backup_inspect", { archivePath: picked });
      await showBackupPanel(ctx);
    } catch (err) {
      el("bk-inspect-area").innerHTML = `<div class="badge badge-err">${escapeHtml(String(err))}</div>`;
    }
  });

  el("btn-bk-browse-dir")?.addEventListener("click", async () => {
    const picked = await invoke("pick_directory");
    if (picked) el("bk-restore-dir").value = picked;
  });

  el("btn-bk-restore")?.addEventListener("click", async () => {
    const archivePath = el("bk-open-path").value.trim();
    const targetDir = el("bk-restore-dir").value.trim();
    const msg = el("bk-restore-msg");
    if (!archivePath || !targetDir) {
      msg.textContent = t("请选择备份文件和恢复目标目录。", "Pick archive and destination folder.");
      return;
    }
    const btn = el("btn-bk-restore");
    btn.disabled = true;
    msg.textContent = t("正在校验 SHA-256 并恢复…", "Verifying & restoring…");
    try {
      const res = await invoke("backup_restore", {
        archivePath,
        targetDir,
        passphrase: el("bk-restore-pass").value || null,
        addAsLedger: el("bk-add-ledger").checked,
      });
      await ctx.refreshState();
      await showBackupPanel(
        ctx,
        t(`已恢复 ${res.restored_count} 个文件至 ${res.target_dir}`, `Restored ${res.restored_count} files to ${res.target_dir}`)
      );
    } catch (err) {
      msg.textContent = String(err);
    } finally {
      btn.disabled = false;
    }
  });
}
