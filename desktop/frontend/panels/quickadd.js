import { el, escapeHtml, t } from "../api/state.js";
import { invoke } from "../api/tauri.js";

function todayIso() {
  const d = new Date();
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, "0");
  const day = String(d.getDate()).padStart(2, "0");
  return `${y}-${m}-${day}`;
}

function buildPreview(stateObj) {
  const date = stateObj.date || todayIso();
  const flag = stateObj.flag === "!" ? "!" : "*";
  const payee = stateObj.payee.trim().replace(/"/g, '\\"');
  const narr = stateObj.narration.trim().replace(/"/g, '\\"');
  const tags = stateObj.tags
    .split(/[\s,]+/)
    .map((x) => x.replace(/^#+/, "").replace(/[^A-Za-z0-9_\-./]/g, ""))
    .filter(Boolean)
    .map((x) => `#${x}`)
    .join(" ");
  let header = `${date} ${flag}`;
  if (payee) header += ` "${payee}"`;
  header += ` "${narr}"`;
  if (tags) header += ` ${tags}`;
  const lines = [header];
  for (const p of stateObj.postings) {
    const acc = p.account.trim();
    const amt = p.amount.trim();
    const cur = p.currency.trim().toUpperCase();
    if (!acc) continue;
    lines.push(amt ? `  ${acc}  ${amt} ${cur}` : `  ${acc}`);
  }
  return lines.join("\n");
}

function applyTemplateToForm(tpl, formState, defaultCur, overrideDate = null) {
  if (overrideDate) formState.date = overrideDate;
  formState.flag = tpl.flag === "!" ? "!" : "*";
  formState.payee = tpl.payee || "";
  formState.narration = tpl.narration || "";
  formState.tags = (tpl.tags || []).join(" ");
  const posts = (tpl.postings || []).map((p) => ({
    account: p.account || "",
    amount: p.amount || "",
    currency: p.currency || tpl.currency || defaultCur,
  }));
  while (posts.length < 2) {
    posts.push({ account: "", amount: "", currency: tpl.currency || defaultCur });
  }
  formState.postings = posts;
}

export async function showQuickAddPanel(ctx, banner = "", pendingTpl = null, pendingDate = null) {
  await ctx.openPanel("quickadd", t("快速记账 (Ctrl+Shift+N)", "Quick Add (Ctrl+Shift+N)"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");
  body.innerHTML = `<div class="section"><div class="muted">${escapeHtml(t("正在读取账户与模板元数据…", "Loading accounts and templates…"))}</div></div>`;

  let meta;
  try {
    meta = await invoke("entry_meta");
  } catch (err) {
    body.innerHTML = `<div class="section"><div class="badge badge-err">${escapeHtml(t("快速记账暂不可用", "Quick Add unavailable"))}</div><div class="muted">${escapeHtml(String(err))}</div></div>`;
    return;
  }

  let templates = [];
  let dueList = [];
  try {
    const [tplRes, dueRes] = await Promise.all([invoke("templates_list"), invoke("templates_due")]);
    templates = tplRes.templates || [];
    dueList = dueRes.due || [];
  } catch {
    // Non-fatal: quick add still works without templates helper
  }

  const defaultCur = (meta.currencies && meta.currencies[0]) || "CNY";
  const formState = {
    date: todayIso(),
    flag: "*",
    payee: "",
    narration: "",
    tags: "",
    target_file: meta.default_file || "",
    postings: [
      { account: "", amount: "", currency: defaultCur },
      { account: "", amount: "", currency: defaultCur },
    ],
  };

  if (pendingTpl) {
    applyTemplateToForm(pendingTpl, formState, defaultCur, pendingDate);
  }

  const accountsListHtml = (meta.accounts || []).map((a) => `<option value="${escapeHtml(a)}"></option>`).join("");
  const payeesListHtml = (meta.payees || []).map((p) => `<option value="${escapeHtml(p)}"></option>`).join("");
  const curListHtml = (meta.currencies || ["CNY", "USD"]).map((c) => `<option value="${escapeHtml(c)}"></option>`).join("");
  const fileOptionsHtml = (meta.files || []).map((f) => {
    const label = f.startsWith(meta.ledger_dir || "") ? f.slice((meta.ledger_dir || "").length + 1) : f;
    return `<option value="${escapeHtml(f)}" ${f === formState.target_file ? "selected" : ""}>${escapeHtml(label)}</option>`;
  }).join("");

  const dueHtml = dueList.length
    ? `<div class="section" style="border-color:var(--warn);">
        <div class="section-title">${escapeHtml(t(`到期提醒（${dueList.length} 项）`, `Due Reminders (${dueList.length})`))}</div>
        ${dueList
          .map((item, i) => {
            const firstDate = item.dates[0];
            return `
              <div class="row" style="justify-content:space-between;">
                <span><strong>${escapeHtml(item.template.name)}</strong> · <span class="badge badge-warn">${escapeHtml(firstDate)}</span> ${item.dates.length > 1 ? `<span class="muted">(${escapeHtml(t(`共 ${item.dates.length} 期`, `${item.dates.length} due`))})</span>` : ""}</span>
                <div class="row">
                  <button class="btn-primary" data-due-apply="${i}">${escapeHtml(t("套用记账", "Use"))}</button>
                  <button class="btn-ghost" data-due-done="${i}">${escapeHtml(t("标记已处理", "Mark Done"))}</button>
                </div>
              </div>`;
          })
          .join("")}
      </div>`
    : "";

  const tplOptionsHtml = templates
    .map((tpl, i) => `<option value="${i}">${escapeHtml(tpl.name)}${tpl.repeat ? " ↻" : ""}</option>`)
    .join("");

  const renderPostings = () => {
    const wrap = el("qa-postings");
    wrap.innerHTML = formState.postings
      .map(
        (p, idx) => `
        <div class="row" style="flex-wrap:nowrap;" data-pidx="${idx}">
          <input type="text" class="grow" list="qa-accounts" data-field="account" data-idx="${idx}" value="${escapeHtml(p.account)}" placeholder="${escapeHtml(idx === 0 ? "Expenses:Food:Dining" : "Assets:Cash")}" />
          <input type="text" style="width:120px;" data-field="amount" data-idx="${idx}" value="${escapeHtml(p.amount)}" placeholder="${escapeHtml(idx === 1 ? t("留空自动配平", "Auto") : "0.00")}" />
          <input type="text" style="width:82px;" list="qa-currencies" data-field="currency" data-idx="${idx}" value="${escapeHtml(p.currency)}" />
          <button class="btn-ghost" data-remove-posting="${idx}" ${formState.postings.length <= 2 ? "disabled" : ""}>×</button>
        </div>`
      )
      .join("");

    wrap.querySelectorAll("[data-field]").forEach((input) => {
      input.addEventListener("input", (e) => {
        const idx = Number(e.target.dataset.idx);
        formState.postings[idx][e.target.dataset.field] = e.target.value;
        el("qa-preview").textContent = buildPreview(formState);
      });
    });
    wrap.querySelectorAll("[data-remove-posting]").forEach((btn) => {
      btn.addEventListener("click", () => {
        formState.postings.splice(Number(btn.dataset.removePosting), 1);
        renderPostings();
        el("qa-preview").textContent = buildPreview(formState);
      });
    });
  };

  body.innerHTML = `
    <datalist id="qa-accounts">${accountsListHtml}</datalist>
    <datalist id="qa-payees">${payeesListHtml}</datalist>
    <datalist id="qa-currencies">${curListHtml}</datalist>
    ${banner ? `<div class="section"><div class="badge badge-ok">${escapeHtml(banner)}</div></div>` : ""}
    ${dueHtml}

    <div class="section">
      <div class="row">
        <span class="section-title">${escapeHtml(t("常用模板", "Templates"))}</span>
        <select class="control grow" id="qa-tpl-select">
          <option value="">${escapeHtml(templates.length ? t("选择模板填充…", "Select a template…") : t("暂无已保存模板", "No templates yet"))}</option>
          ${tplOptionsHtml}
        </select>
        <button class="btn-ghost" id="btn-qa-apply-tpl" ${!templates.length ? "disabled" : ""}>${escapeHtml(t("套用", "Apply"))}</button>
        <button class="btn-danger" id="btn-qa-del-tpl" ${!templates.length ? "disabled" : ""}>${escapeHtml(t("删除", "Delete"))}</button>
      </div>
    </div>

    <div class="section" id="qa-form">
      <div class="grid-2">
        <div class="field">
          <label>${escapeHtml(t("日期", "Date"))}</label>
          <input type="text" id="qa-date" value="${escapeHtml(formState.date)}" placeholder="YYYY-MM-DD" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("目标文件", "Target file"))}</label>
          <select class="control" id="qa-file">${fileOptionsHtml}</select>
        </div>
        <div class="field">
          <label>${escapeHtml(t("收款方 / 商户（可选）", "Payee (optional)"))}</label>
          <input type="text" id="qa-payee" list="qa-payees" value="${escapeHtml(formState.payee)}" placeholder="${escapeHtml(t("自动补全历史商户", "Autocomplete"))}" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("摘要", "Narration"))}</label>
          <input type="text" id="qa-narration" value="${escapeHtml(formState.narration)}" placeholder="${escapeHtml(t("例如 午餐", "e.g. Lunch"))}" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("标签（空格分隔，可选）", "Tags (space-separated)"))}</label>
          <input type="text" id="qa-tags" value="${escapeHtml(formState.tags)}" placeholder="#daily" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("标记", "Flag"))}</label>
          <select class="control" id="qa-flag">
            <option value="*" ${formState.flag === "*" ? "selected" : ""}>* ${escapeHtml(t("已确认", "Cleared"))}</option>
            <option value="!" ${formState.flag === "!" ? "selected" : ""}>! ${escapeHtml(t("待核对", "Pending"))}</option>
          </select>
        </div>
      </div>

      <div class="row" style="margin-top:4px;">
        <div class="section-title grow">${escapeHtml(t("分录（Postings）", "Postings"))}</div>
        <button class="btn-ghost" id="btn-qa-add-posting">${escapeHtml(t("+ 添加分录行", "+ Add Posting"))}</button>
      </div>
      <div id="qa-postings" style="display:flex;flex-direction:column;gap:8px;"></div>
    </div>

    <div class="section">
      <div class="section-title">${escapeHtml(t("Beancount 预览", "Preview"))}</div>
      <pre class="output" id="qa-preview"></pre>
      <div class="row">
        <button class="btn-primary" id="btn-qa-submit">${escapeHtml(t("校验并写入账本 (Ctrl+Enter)", "Validate & Save (Ctrl+Enter)"))}</button>
        <button class="btn-ghost" id="btn-qa-toggle-save-tpl">${escapeHtml(t("保存为模板 / 提醒…", "Save as Template…"))}</button>
        <span class="muted" id="qa-msg"></span>
      </div>
      <div id="qa-save-tpl-box" class="hidden" style="border-top:1px solid var(--border);padding-top:10px;display:flex;flex-direction:column;gap:8px;">
        <div class="grid-2">
          <div class="field">
            <label>${escapeHtml(t("模板名称", "Template name"))}</label>
            <input type="text" id="tpl-name" value="${escapeHtml(pendingTpl?.name || formState.narration || "")}" placeholder="${escapeHtml(t("例如 房租", "e.g. Rent"))}" />
          </div>
          <div class="field">
            <label>${escapeHtml(t("周期提醒", "Repeat reminder"))}</label>
            <select class="control" id="tpl-unit">
              <option value="">${escapeHtml(t("不重复", "No repeat"))}</option>
              <option value="days">${escapeHtml(t("按天", "Days"))}</option>
              <option value="weeks">${escapeHtml(t("按周", "Weeks"))}</option>
              <option value="months">${escapeHtml(t("按月", "Months"))}</option>
              <option value="years">${escapeHtml(t("按年", "Years"))}</option>
            </select>
          </div>
          <div class="field">
            <label>${escapeHtml(t("间隔数量", "Every"))}</label>
            <input type="number" id="tpl-every" value="1" min="1" max="366" />
          </div>
          <div class="field">
            <label>${escapeHtml(t("起始日期", "First due date"))}</label>
            <input type="text" id="tpl-first" value="${escapeHtml(formState.date)}" placeholder="YYYY-MM-DD" />
          </div>
        </div>
        <div class="row">
          <button class="btn-primary" id="btn-tpl-save">${escapeHtml(t("保存模板", "Save Template"))}</button>
        </div>
      </div>
    </div>
  `;

  renderPostings();
  el("qa-preview").textContent = buildPreview(formState);

  for (const [id, key] of [
    ["qa-date", "date"],
    ["qa-payee", "payee"],
    ["qa-narration", "narration"],
    ["qa-tags", "tags"],
    ["qa-flag", "flag"],
    ["qa-file", "target_file"],
  ]) {
    el(id).addEventListener("input", (e) => {
      formState[key] = e.target.value;
      el("qa-preview").textContent = buildPreview(formState);
    });
  }

  el("btn-qa-add-posting").addEventListener("click", () => {
    formState.postings.push({ account: "", amount: "", currency: defaultCur });
    renderPostings();
  });

  el("btn-qa-apply-tpl")?.addEventListener("click", () => {
    const idx = el("qa-tpl-select").value;
    if (idx === "") return;
    const tpl = templates[Number(idx)];
    if (!tpl) return;
    showQuickAddPanel(ctx, t(`已套用模板：${tpl.name}`, `Applied: ${tpl.name}`), tpl, formState.date);
  });

  el("btn-qa-del-tpl")?.addEventListener("click", async () => {
    const idx = el("qa-tpl-select").value;
    if (idx === "") return;
    const tpl = templates[Number(idx)];
    if (!tpl) return;
    await invoke("templates_delete", { name: tpl.name });
    await ctx.refreshDueCount?.();
    await showQuickAddPanel(ctx, t(`已删除模板：${tpl.name}`, `Deleted: ${tpl.name}`));
  });

  body.querySelectorAll("[data-due-apply]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const item = dueList[Number(btn.dataset.dueApply)];
      if (!item) return;
      showQuickAddPanel(ctx, t(`正在补记到期项：${item.template.name}`, `Filling due: ${item.template.name}`), item.template, item.dates[0]);
    });
  });

  body.querySelectorAll("[data-due-done]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const item = dueList[Number(btn.dataset.dueDone)];
      if (!item) return;
      await invoke("templates_mark_handled", {
        name: item.template.name,
        handledThrough: item.dates[0],
      });
      await ctx.refreshDueCount?.();
      await showQuickAddPanel(ctx, t(`已标记处理至 ${item.dates[0]}`, `Marked handled through ${item.dates[0]}`));
    });
  });

  el("btn-qa-toggle-save-tpl").addEventListener("click", () => {
    el("qa-save-tpl-box").classList.toggle("hidden");
  });

  el("btn-tpl-save").addEventListener("click", async () => {
    const name = el("tpl-name").value.trim();
    if (!name) return;
    const unit = el("tpl-unit").value;
    const every = parseInt(el("tpl-every").value, 10) || 1;
    const first = el("tpl-first").value.trim() || formState.date;
    const repeat = unit ? { unit, every, first, handled_through: null } : null;
    const tpl = {
      name,
      currency: defaultCur,
      flag: formState.flag,
      payee: formState.payee,
      narration: formState.narration,
      tags: formState.tags.split(/[\s,]+/).map((s) => s.replace(/^#+/, "").trim()).filter(Boolean),
      links: [],
      repeat,
      postings: formState.postings.filter((p) => p.account.trim()),
    };
    try {
      await invoke("templates_save", { template: tpl });
      await ctx.refreshDueCount?.();
      await showQuickAddPanel(ctx, t(`已保存模板：${name}`, `Template saved: ${name}`));
    } catch (err) {
      el("qa-msg").textContent = String(err);
    }
  });

  const submit = async () => {
    const btn = el("btn-qa-submit");
    const msg = el("qa-msg");
    btn.disabled = true;
    msg.textContent = t("正在校验语法并原子写入…", "Validating and saving…");
    try {
      const res = await invoke("entry_append", { payload: formState });
      if (pendingTpl && pendingDate && pendingTpl.repeat) {
        await invoke("templates_mark_handled", {
          name: pendingTpl.name,
          handledThrough: pendingDate,
        }).catch(() => {});
        await ctx.refreshDueCount?.();
      }
      await showQuickAddPanel(
        ctx,
        t(`已写入至 ${res.target_file}（Fava 将自动检测刷新）。`, `Saved to ${res.target_file}.`)
      );
    } catch (err) {
      msg.textContent = String(err);
      btn.disabled = false;
    }
  };

  el("btn-qa-submit").addEventListener("click", submit);
  el("qa-form").addEventListener("keydown", (e) => {
    if (e.ctrlKey && e.key === "Enter") {
      e.preventDefault();
      submit();
    }
  });
}
