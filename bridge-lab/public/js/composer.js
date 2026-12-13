// The activities composer (public/activities.html): testers create activities of the 8 types, choose who gets them,
// make rule-breaking cards, move status cards, close or delete, and watch answers and feed calls live (polled every 2 s).
(function () {
  "use strict";
  const AC = window.ActivityCards;
  const AP = window.ActivityPresets;
  const $ = (s, el) => (el || document).querySelector(s);
  const $$ = (s, el) => [...(el || document).querySelectorAll(s)];
  const esc = (s) => String(s == null ? "" : s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
  const fmt = (s) => esc(s).replace(/\*\*(.+?)\*\*/g, "<strong>$1</strong>").replace(/`([^`]+)`/g, "<code>$1</code>");
  const TOKEN_KEY = "bridgeLab.operatorToken";
  const time = (iso) => (iso ? new Date(iso).toLocaleString() : "");
  const ago = (iso) => { if (!iso) return ""; const s = Math.round((Date.now() - Date.parse(iso)) / 1000); return s < 60 ? s + " s ago" : s < 3600 ? Math.round(s / 60) + " min ago" : Math.round(s / 3600) + " h ago"; };
  let state = null;
  let lastRender = "";
  const picked = new Set(); // aliases checked in the audience picker
  const variantDraft = {}; // alias -> { options, title }

  function token() { try { return localStorage.getItem(TOKEN_KEY) || ""; } catch { return ""; } }
  async function api(method, path, body) {
    const headers = { "Content-Type": "application/json" };
    if (token()) headers["X-Operator-Token"] = token();
    let res, data;
    try {
      res = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
      const text = await res.text();
      try { data = text ? JSON.parse(text) : null; } catch { data = { message: text.slice(0, 200) }; }
    } catch (e) {
      return { status: 0, data: { message: "network: " + e.message } };
    }
    if (res.status === 401 && data && data.error === "operator_only") showAuth(data.message);
    return { status: res.status, data };
  }
  function toast(msg, bad) {
    const t = $("#toast");
    t.textContent = msg;
    t.hidden = false;
    t.style.background = bad ? "var(--bad)" : "";
    clearTimeout(toast.timer);
    toast.timer = setTimeout(() => (t.hidden = true), 3500);
  }
  function showAuth(msg) {
    $("#auth").hidden = false;
    $("#auth-msg").textContent = msg;
  }

  // ---------------------------------------------------------------------------------------------- the form -> a card
  const val = (id) => ($("#" + id).value || "").trim();
  const num = (id) => { const v = $("#" + id).value; return v === "" ? undefined : Number(v); };
  const text = (en, am) => (en && am ? { en, am } : en ? { en } : am ? { am } : undefined);
  function parseOptions(src) {
    return String(src || "").split("\n").map((l) => l.trim()).filter(Boolean).map((l) => {
      const [value, en, am] = l.split("|").map((x) => (x || "").trim());
      return { value, label: text(en || value, am) };
    });
  }
  function parseSteps(src) {
    return String(src || "").split("\n").map((l) => l.trim()).filter(Boolean).map((l) => { const [en, am] = l.split("|").map((x) => (x || "").trim()); return { label: text(en, am) }; });
  }
  const optionsText = (opts) => (opts || []).map((o) => [o.value, AC.pick(o.label, "en"), typeof o.label === "object" && o.label.am ? o.label.am : ""].filter((x, i) => i < 2 || x).join(" | ")).join("\n");

  function audienceKind() { return ($("input[name=aud]:checked") || {}).value || "all"; }

  function buildForm() {
    const type = $("#f-type").value;
    const card = { type };
    if (val("f-id")) card.id = val("f-id");
    card.title = text(val("f-title-en"), val("f-title-am"));
    const body = text(val("f-body-en"), val("f-body-am"));
    if (body) card.body = body;
    if (val("f-image")) card.image = val("f-image");
    if (AC.OPTION_RANGE[type]) card.options = parseOptions($("#f-options").value);
    if (type === "dropdown") {
      if (val("f-placeholder")) card.placeholder = { en: val("f-placeholder") };
      if (val("f-submit")) card.submitLabel = { en: val("f-submit") };
    }
    if (type === "multi_choice") { card.min = num("f-min"); card.max = num("f-max"); }
    if (type === "rating") {
      card.stars = num("f-stars");
      if ($("#f-comment").checked) { card.comment = { enabled: true, maxLength: num("f-comment-max") }; if (val("f-comment-ph")) card.comment.placeholder = { en: val("f-comment-ph") }; }
    }
    if (type === "text") { card.maxLength = num("f-maxlen"); if (val("f-text-ph")) card.placeholder = { en: val("f-text-ph") }; }
    if (type === "status") { card.steps = parseSteps($("#f-steps").value); card.current = num("f-current"); }
    if ((type === "info" || type === "status") && val("f-btn-label")) card.button = { label: { en: val("f-btn-label") }, path: val("f-btn-path") };
    const kind = audienceKind();
    const out = { card, expiresInHours: Number($("#f-hours").value), audience: { kind, aliases: [...picked] } };
    if (kind === "variants") {
      out.audience.othersGetBase = $("#others-base").checked;
      out.variants = {};
      for (const alias of picked) {
        const d = variantDraft[alias] || {};
        const v = {};
        if (d.title) v.title = { en: d.title };
        if (AC.OPTION_RANGE[type] && d.options && d.options.trim()) v.options = parseOptions(d.options);
        out.variants[alias] = v;
      }
    }
    return out;
  }

  function showTypeFields() {
    const type = $("#f-type").value;
    $("#t-options").classList.toggle("hide", !AC.OPTION_RANGE[type]);
    $("#t-dropdown").classList.toggle("hide", type !== "dropdown");
    $("#t-multi").classList.toggle("hide", type !== "multi_choice");
    $("#t-rating").classList.toggle("hide", type !== "rating");
    $("#t-text").classList.toggle("hide", type !== "text");
    $("#t-status").classList.toggle("hide", type !== "status");
    $("#t-button").classList.toggle("hide", !(type === "info" || type === "status"));
  }

  function fillFrom(card) {
    const setv = (id, v) => { $("#" + id).value = v == null ? "" : v; };
    setv("f-title-en", AC.pick(card.title, "en"));
    setv("f-title-am", card.title && card.title.am);
    setv("f-body-en", card.body ? AC.pick(card.body, "en") : "");
    setv("f-body-am", card.body && card.body.am);
    setv("f-image", card.image);
    setv("f-options", optionsText(card.options));
    setv("f-placeholder", card.placeholder ? AC.pick(card.placeholder, "en") : "");
    setv("f-submit", card.submitLabel ? AC.pick(card.submitLabel, "en") : "");
    if (card.min !== undefined) setv("f-min", card.min);
    if (card.max !== undefined) setv("f-max", card.max);
    if (card.stars !== undefined) setv("f-stars", card.stars);
    $("#f-comment").checked = !!(card.comment && card.comment.enabled);
    setv("f-comment-ph", card.comment && card.comment.placeholder ? AC.pick(card.comment.placeholder, "en") : "");
    if (card.comment && card.comment.maxLength) setv("f-comment-max", card.comment.maxLength);
    if (card.type === "text") { setv("f-text-ph", card.placeholder ? AC.pick(card.placeholder, "en") : ""); setv("f-maxlen", card.maxLength); }
    setv("f-steps", (card.steps || []).map((s) => [AC.pick(s.label, "en"), s.label && s.label.am].filter(Boolean).join(" | ")).join("\n"));
    if (card.current !== undefined) setv("f-current", card.current);
    setv("f-btn-label", card.button ? AC.pick(card.button.label, "en") : "");
    if (card.button) setv("f-btn-path", card.button.path);
    if (card.expiresAt) setv("f-hours", Math.round((Date.parse(card.expiresAt) - Date.now()) / 36000) / 100);
  }

  function check() {
    const f = buildForm();
    const lim = (state && state.lim) || AC.DEFAULT_LIM;
    const card = Object.assign({ id: f.card.id || "lab-new-card", version: 1 }, f.card, { expiresAt: new Date(Date.now() + f.expiresInHours * 3600000).toISOString(), answer: null });
    const all = [];
    AC.validateCard(card, lim).forEach((p) => all.push("base: " + p.message + " (" + p.reason + ")"));
    if (f.variants) for (const [alias, v] of Object.entries(f.variants)) AC.validateCard(Object.assign({}, card, v), lim).forEach((p) => all.push(alias + ": " + p.message + " (" + p.reason + ")"));
    if (f.audience.kind !== "all" && !picked.size) all.push("pick at least one user");
    $("#f-check").innerHTML = all.length
      ? `<div class="problems"><b>The super app would refuse this</b> (checked against ${esc(state ? "the limits " + state.limFrom : "the default limits")}):<ul>${all.map((x) => "<li>" + esc(x) + "</li>").join("")}</ul></div>`
      : `<div class="fine">Fine: the super app should show it. ${AC.bytes(card)} bytes of JSON (limit ${lim.maxCardBytes}).</div>`;
    $("#f-json").textContent = JSON.stringify(f.variants ? { base: card, variants: f.variants } : card, null, 2);
    return f;
  }

  // ---------------------------------------------------------------------------------------------- audience
  function renderAliases() {
    const known = state ? state.aliases : [];
    const all = [...new Set([...known.map((a) => a.alias), ...picked])];
    $("#aliases").innerHTML = all.length
      ? all.map((a) => { const k = known.find((x) => x.alias === a); return `<label class="inline"><input type="checkbox" data-alias="${esc(a)}" ${picked.has(a) ? "checked" : ""}> <code>${esc(a)}</code> <span class="soft">${k ? esc(k.via) + ", " + ago(k.lastAt) : "added by hand"}</span></label>`; }).join("<br>")
      : '<p class="soft">No user seen yet: open Bridge Lab from the super app (launch token) or let the super app fetch the feed.</p>';
    $$("#aliases input").forEach((el) => el.addEventListener("change", () => { if (el.checked) picked.add(el.dataset.alias); else picked.delete(el.dataset.alias); renderVariants(); check(); }));
  }
  function renderVariants() {
    const kind = audienceKind();
    $("#aud-pick").classList.toggle("hide", kind === "all");
    $("#variants-box").classList.toggle("hide", kind !== "variants");
    if (kind !== "variants") return;
    const hasOptions = !!AC.OPTION_RANGE[$("#f-type").value];
    $("#variants").innerHTML = [...picked].map((a) => `<div class="variant"><b><code>${esc(a)}</code></b>
      <label>Title for this user (English)</label><input type="text" data-v="${esc(a)}" data-f="title" value="${esc((variantDraft[a] || {}).title || "")}">
      ${hasOptions ? `<label>Options for this user (<code>value | English | Amharic</code>)</label><textarea data-v="${esc(a)}" data-f="options">${esc((variantDraft[a] || {}).options || "")}</textarea>` : ""}</div>`).join("") || '<p class="soft">Check the users above.</p>';
    $$("#variants [data-v]").forEach((el) => el.addEventListener("input", () => { variantDraft[el.dataset.v] = Object.assign(variantDraft[el.dataset.v] || {}, { [el.dataset.f]: el.value }); check(); }));
  }

  // ---------------------------------------------------------------------------------------------- lists
  function audienceText(a) {
    const au = a.audience || { kind: "all" };
    if (au.kind === "all") return "all users";
    if (au.kind === "list") return "only " + au.aliases.join(", ");
    return "per-user variants for " + Object.keys(a.variants || {}).join(", ") + (au.othersGetBase ? "; others get the base card" : "; nobody else");
  }
  function answerText(ans) {
    const x = ans.answer || {};
    if (x.value !== undefined) return x.value;
    if (x.values) return x.values.join(", ");
    if (x.stars !== undefined) return "★" + x.stars + (x.comment ? " “" + x.comment + "”" : "");
    if (x.text !== undefined) return "“" + x.text + "”";
    return JSON.stringify(x);
  }
  function renderActs() {
    const showClosed = $("#show-closed").checked;
    const list = state.activities.filter((a) => showClosed || a.status === "active");
    $("#count").textContent = "(" + state.activities.filter((a) => a.status === "active").length + " active, " + state.activities.length + " in all)";
    $("#acts").innerHTML = list.map((a) => {
      const pill = a.status === "active" ? "ok" : a.status === "closed" ? "" : "warn";
      const problems = a.problems.length
        ? `<div class="problems"><b>The super app must NOT show this card</b> and must report <code>${esc(a.problems[0].reason)}</code>: ${a.problems.map((p) => esc(p.message)).join("; ")}</div>`
        : `<div class="fine">Valid for the current limits: the super app should show it${a.status !== "active" ? " (but it is " + a.status + ")" : ""}.</div>`;
      const vp = Object.entries(a.variantProblems || {}).map(([al, ps]) => `<div class="problems">${esc(al)}: ${ps.map((p) => esc(p.message)).join("; ")}</div>`).join("");
      const exp = a.breaker ? `<div class="expect"><b>Rule breaker: ${esc(a.breaker.label)}</b><br>${fmt(a.breaker.expect)}</div>` : "";
      const step = a.card.type === "status" ? ` &middot; step ${a.card.current + 1} of ${(a.card.steps || []).length}` : "";
      const answers = a.answers.length
        ? `<table><tr><th>User</th><th>Answer</th><th>Shown as</th><th>answerId</th><th>Received</th></tr>${a.answers.map((x) => `<tr><td><code>${esc(x.alias)}</code></td><td>${esc(answerText(x))}</td><td>${esc(AC.pick(x.answeredText, "en"))}</td><td><code>${esc(x.answerId)}</code>${x.repeats ? ` <span class="pill warn">repeated ${x.repeats}x</span>` : ""}</td><td>${esc(time(x.receivedAt))}</td></tr>`).join("")}</table>`
        : '<p class="soft">No answers yet.</p>';
      return `<div class="act ${esc(a.status)}"><h3><code>${esc(a.id)}</code> <span class="pill">${esc(a.card.type)}</span> <span class="pill ${pill}">${esc(a.status)}</span> <span class="soft">v${esc(a.version)}${step}</span></h3>
        <div>${esc(AC.pick(a.card.title, "en"))}</div>
        <div class="soft">${esc(audienceText(a))} &middot; expires ${esc(time(a.card.expiresAt))} &middot; created ${esc(ago(a.createdAt))}${a.deliveredTo.length ? " &middot; fetched by " + a.deliveredTo.map((x) => "<code>" + esc(x) + "</code>").join(", ") : ""}</div>
        ${exp}${problems}${vp}
        <div class="row">
          ${a.card.type === "status" ? `<button data-act="next-step" data-id="${esc(a.id)}">Next step</button>` : ""}
          ${a.closedAt ? `<button data-act="reopen" data-id="${esc(a.id)}">Reopen</button>` : `<button data-act="close" data-id="${esc(a.id)}">Close</button>`}
          ${a.answers.length ? `<button data-act="clear-answers" data-id="${esc(a.id)}">Clear answers</button>` : ""}
          <button data-act="delete" data-id="${esc(a.id)}" class="ghost">Delete</button>
        </div>
        <details><summary>Answers (${a.answers.length})</summary>${answers}</details>
        <details><summary>Stored JSON</summary><pre>${esc(JSON.stringify({ card: a.card, audience: a.audience, variants: a.variants, version: a.version }, null, 2))}</pre></details></div>`;
    }).join("") || '<p class="soft">No activities. Use a sample, the form or a rule breaker.</p>';
    $$("#acts button[data-act]").forEach((b) => b.addEventListener("click", () => act(b.dataset.act, b.dataset.id)));
  }
  function renderCalls() {
    $("#calls").innerHTML = state.calls.map((c) => {
      const bad = c.status >= 400;
      const what = c.kind === "feed"
        ? (c.status === 304 ? "304 not modified" : c.status === 200 ? (c.cards || []).length + " cards" + (c.expectDropped && c.expectDropped.length ? ", the phone should drop " + c.expectDropped.map((d) => d.id + " (" + d.reason + ")").join(", ") : "") : (c.ticket && !c.ticket.valid ? c.ticket.reason : ""))
        : (c.body && c.body.cardId ? c.body.cardId + " " : "") + (c.note || "");
      return `<div class="call"><span class="soft">${esc(new Date(c.at).toLocaleTimeString())}</span> <span class="pill">${esc(c.kind)}</span> <span class="pill ${bad ? "bad" : "ok"}">${esc(c.status)}</span> <code>${esc(c.alias || "-")}</code> ${c.ms != null ? `<span class="soft">${c.ms} ms</span>` : ""} ${esc(what)}</div>`;
    }).join("") || '<p class="soft">No calls yet. The super app calls the feed when its Activity tab refreshes.</p>';
  }
  function renderStatic() {
    const st = state.store;
    $("#status").innerHTML = `app <code>${esc(state.appId || "not seeded")}</code> &middot; ${st.persisted ? "saved to " + esc(st.file) : '<span class="bad">NOT saved (memory only): ' + esc(st.lastError) + "</span>"}`;
    $("#endpoints").innerHTML = `Feed <code>GET ${esc(state.feedUrl)}</code> &middot; answers <code>POST ${esc(state.answerUrl)}</code><br>
      Checks use the limits from ${esc(state.limFrom)}: types ${esc(state.lim.types.join(", "))}; maxCards ${esc(state.lim.maxCards)}; maxHours ${esc(state.lim.maxHours)}; maxCardBytes ${esc(state.lim.maxCardBytes)}.`;
  }
  function renderBehaviour() {
    const b = state.behaviour || {};
    $("#b-delay").value = b.feedDelayMs || 0;
    $("#b-feedmode").value = b.feedMode || "normal";
    $("#b-maxage").value = b.maxAge == null ? "" : b.maxAge;
    $("#b-maxage").placeholder = "default " + state.defaults.feedMaxAge;
    $("#b-answermode").value = b.answerMode || "normal";
    $("#b-answerdelay").value = b.answerDelayMs || 0;
  }
  function renderPresets() {
    $("#samples").innerHTML = state.samples.map((p) => `<div class="breaker"><button data-preset="${esc(p.key)}">${esc(p.key.replace(/^sample_/, ""))}</button><div><b>${esc(p.label)}</b><br><span class="soft">${fmt(p.expect)}</span></div></div>`).join("");
    $("#breaker-list").innerHTML = state.breakers.length ? state.breakers.map((p) => `<div class="breaker"><button data-preset="${esc(p.key)}">${esc(p.key.replace(/^break_/, "").replace(/_/g, " "))}</button><div><b>${esc(p.label)}</b><div class="expect">${fmt(p.expect)}</div></div></div>`).join("") : '<p class="soft">No rule-breaker presets in this build.</p>';
    $$("[data-preset]").forEach((b) => b.addEventListener("click", async () => {
      const r = await api("POST", "/api/activities/preset", { preset: b.dataset.preset, count: Number($("#br-count").value) || undefined });
      if (r.status === 201) toast("created " + r.data.activities.map((a) => a.id).join(", "));
      else toast((r.data && r.data.message) || "failed: " + r.status, true);
      load(true);
    }));
  }

  async function act(action, id) {
    if (action === "delete" && !confirm("Delete " + id + " and its answers?")) return;
    const r = action === "delete" ? await api("DELETE", "/api/activities/" + encodeURIComponent(id)) : await api("POST", "/api/activities/" + encodeURIComponent(id) + "/" + action);
    if (r.status >= 300) toast((r.data && r.data.message) || "failed: " + r.status, true);
    else toast(action + ": " + id);
    load(true);
  }

  let firstLoad = true;
  async function load(force) {
    const r = await api("GET", "/api/activities");
    if (r.status !== 200) return;
    $("#auth").hidden = true;
    state = r.data;
    const sig = JSON.stringify([state.rev, state.calls.map((c) => c.seq), state.aliases.map((a) => a.alias + a.lastAt), state.store.persisted, Math.floor(Date.now() / 60000)]);
    if (firstLoad) { renderBehaviour(); renderPresets(); firstLoad = false; }
    if (!force && sig === lastRender) return;
    lastRender = sig;
    renderStatic();
    renderAliases();
    renderActs();
    renderCalls();
    if (!$("#variants-box").contains(document.activeElement)) renderVariants();
    check();
  }

  // ---------------------------------------------------------------------------------------------- wiring
  function init() {
    $("#f-type").innerHTML = AC.TYPES.map((t) => `<option>${t}</option>`).join("");
    $("#f-type").value = "yes_no";
    const example = () => { const s = AP.SAMPLES["sample_" + $("#f-type").value]; if (s) fillFrom(s.build(Date.now(), { aliases: [] }).card); check(); };
    $("#f-type").addEventListener("change", () => { showTypeFields(); renderVariants(); example(); });
    $("#f-example").addEventListener("click", example);
    $$("input[name=aud]").forEach((el) => el.addEventListener("change", () => { renderVariants(); check(); }));
    $("#new").addEventListener("input", (e) => { if (!e.target.closest("#variants")) check(); });
    $("#alias-add-btn").addEventListener("click", () => { const a = val("alias-add"); if (!a) return; picked.add(a); $("#alias-add").value = ""; renderAliases(); renderVariants(); check(); });
    $("#f-create").addEventListener("click", async () => {
      const f = check();
      f.allowInvalid = $("#f-allow").checked;
      const r = await api("POST", "/api/activities", f);
      $("#f-result").innerHTML = r.status === 201 ? `<div class="fine">Created <code>${esc(r.data.activity.id)}</code>${r.data.activity.breaker ? " (a rule breaker)" : ""}.</div>` : `<div class="problems">${esc((r.data && r.data.message) || r.status)}</div>`;
      if (r.status === 201) { $("#f-id").value = ""; load(true); }
    });
    $("#show-closed").addEventListener("change", () => renderActs());
    $("#preview-btn").addEventListener("click", async () => {
      const alias = val("preview-alias");
      const r = await api("GET", "/api/activities/preview?alias=" + encodeURIComponent(alias));
      if (r.status !== 200) return;
      const d = r.data;
      $("#preview").innerHTML = `<div class="box"><b>Feed for <code>${esc(alias || "(no alias)")}</code></b>: ${d.cards.length} cards, ETag <code>${esc(d.etag)}</code>.
        The super app should show: ${d.superAppShould.shown.map((c) => "<code>" + esc(c.id) + "</code>").join(", ") || "nothing"}; drop: ${d.superAppShould.dropped.map((x) => "<code>" + esc(x.id) + "</code> (" + esc(x.reason) + ")").join(", ") || "nothing"}.
        <details><summary>JSON</summary><pre>${esc(JSON.stringify({ cards: d.cards }, null, 2))}</pre></details></div>`;
    });
    const saveB = async (b) => { const r = await api("PUT", "/api/activities/behaviour", b); if (r.status === 200) { state.behaviour = r.data.behaviour; renderBehaviour(); toast("behaviour saved"); } };
    $("#b-save").addEventListener("click", () => saveB({ feedDelayMs: num("b-delay") || 0, feedMode: $("#b-feedmode").value, maxAge: $("#b-maxage").value === "" ? null : num("b-maxage"), answerMode: $("#b-answermode").value, answerDelayMs: num("b-answerdelay") || 0 }));
    $("#b-reset").addEventListener("click", () => saveB({ feedDelayMs: 0, feedMode: "normal", maxAge: null, answerMode: "normal", answerDelayMs: 0 }));
    $("#token-save").addEventListener("click", () => { try { localStorage.setItem(TOKEN_KEY, $("#token").value.trim()); } catch { /* blocked */ } $("#token").value = ""; firstLoad = true; load(true); });
    showTypeFields();
    example();
    renderVariants();
    load(true);
    setInterval(() => { if (document.visibilityState === "visible") load(false); }, 2000);
  }
  init();
})();
