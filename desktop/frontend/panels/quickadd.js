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

export async function showQuickAddPanel(ctx, banner = "") {
  await ctx.openPanel("quickadd", t("快速记账 (Ctrl+Shift+N)", "Quick Add (Ctrl+Shift+N)"));
  const body = el("overlay-body");
  body.classList.remove("settings-body");
  body.innerHTML = `<div class="section"><div class="muted">${escapeHtml(t("正在读取账户与币种元数据…", "Loading accounts and currencies…"))}</div></div>`;

  let meta;
  try {
    meta = await invoke("entry_meta");
  } catch (err) {
    body.innerHTML = `<div class="section"><div class="badge badge-err">${escapeHtml(t("快速记账暂不可用", "Quick Add unavailable"))}</div><div class="muted">${escapeHtml(String(err))}</div></div>`;
    return;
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

  const accountsListHtml = (meta.accounts || []).map((a) => `<option value="${escapeHtml(a)}"></option>`).join("");
  const payeesListHtml = (meta.payees || []).map((p) => `<option value="${escapeHtml(p)}"></option>`).join("");
  const curListHtml = (meta.currencies || ["CNY", "USD"]).map((c) => `<option value="${escapeHtml(c)}"></option>`).join("");
  const fileOptionsHtml = (meta.files || []).map((f) => {
    const label = f.startsWith(meta.ledger_dir || "") ? f.slice((meta.ledger_dir || "").length + 1) : f;
    return `<option value="${escapeHtml(f)}" ${f === formState.target_file ? "selected" : ""}>${escapeHtml(label)}</option>`;
  }).join("");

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
          <input type="text" id="qa-payee" list="qa-payees" placeholder="${escapeHtml(t("自动补全历史商户", "Autocomplete"))}" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("摘要", "Narration"))}</label>
          <input type="text" id="qa-narration" placeholder="${escapeHtml(t("例如 午餐", "e.g. Lunch"))}" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("标签（空格分隔，可选）", "Tags (space-separated)"))}</label>
          <input type="text" id="qa-tags" placeholder="#daily" />
        </div>
        <div class="field">
          <label>${escapeHtml(t("标记", "Flag"))}</label>
          <select class="control" id="qa-flag">
            <option value="*">* ${escapeHtml(t("已确认", "Cleared"))}</option>
            <option value="!">! ${escapeHtml(t("待核对", "Pending"))}</option>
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
        <span class="muted" id="qa-msg"></span>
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

  const submit = async () => {
    const btn = el("btn-qa-submit");
    const msg = el("qa-msg");
    btn.disabled = true;
    msg.textContent = t("正在校验语法并原子写入…", "Validating and saving…");
    try {
      const res = await invoke("entry_append", { payload: formState });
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
