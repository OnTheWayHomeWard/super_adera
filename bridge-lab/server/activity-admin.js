// The composer's API (public/activities.html): create, change, close and delete activities, see answers and calls.
// Operator only: with BRIDGE_LAB_OPERATOR_TOKEN set, every call needs it (header X-Operator-Token or Authorization: Bearer);
// without it, only requests to localhost / 127.0.0.1 that did not come through a proxy are allowed (a dev laptop).
"use strict";
const crypto = require("node:crypto");
const AC = require("../public/js/activity-cards.js");
const AP = require("../public/js/activity-presets.js");

const LOCAL_HOSTS = new Set(["localhost", "127.0.0.1", "[::1]"]);
const ALIAS_RE = /^[A-Za-z0-9_.:-]{1,80}$/;
// generous limits for "is this a sensible card?" when a tester creates one (the real limits come with each ticket)
const CREATE_LIM = { types: AC.TYPES, maxCards: 10, maxHours: 720, maxCardBytes: 8192 };

function operatorCheck(req, token) {
  if (token) {
    const auth = /^Bearer\s+(\S+)$/i.exec(req.headers.authorization || "");
    const got = req.headers["x-operator-token"] || (auth && auth[1]) || "";
    const h = (v) => crypto.createHash("sha256").update(String(v)).digest();
    return got && crypto.timingSafeEqual(h(got), h(token)) ? { ok: true, mode: "token" } : { ok: false, mode: "token", message: "operator token required (BRIDGE_LAB_OPERATOR_TOKEN is set on this server): enter it on the composer page" };
  }
  const host = String(req.headers.host || "").replace(/:\d+$/, "").toLowerCase();
  const proxied = req.headers["x-forwarded-for"] || req.headers["x-forwarded-host"] || req.headers.forwarded;
  if (LOCAL_HOSTS.has(host) && !proxied) return { ok: true, mode: "localhost" };
  return { ok: false, mode: "localhost", message: "BRIDGE_LAB_OPERATOR_TOKEN is not set on this server, so the composer works only on http://localhost (not through a proxy)" };
}

function createActivityAdmin({ store, activities, cfg, log, readJson, send }) {
  const newId = (type) => "lab-" + String(type || "card").replace(/[^A-Za-z0-9_]/g, "").slice(0, 14) + "-" + Date.now().toString(36) + crypto.randomBytes(2).toString("hex");

  // the limits the checks use: the last real ticket's lim (the staff settings), else Bridge Lab's defaults (seed values)
  function currentLim() {
    const last = activities.recentCalls((c) => c.ticket && c.ticket.valid && c.ticket.claims && c.ticket.claims.lim).pop();
    if (last) return { lim: Object.assign({}, AC.DEFAULT_LIM, last.ticket.claims.lim), from: "the ticket of " + last.alias + " at " + last.at };
    return { lim: Object.assign({}, AC.DEFAULT_LIM, cfg.defaultLim || {}), from: "Bridge Lab's defaults (no ticket seen yet; seed.py sets the same values)" };
  }

  function statusOf(a, now) {
    if (a.closedAt) return "closed";
    return Date.parse(a.card.expiresAt) <= now ? "expired" : "active";
  }

  function view(a, lim, now) {
    const problems = AC.validateCard(AC.resolveCard({ ...a, closedAt: null, audience: { kind: "all" } }, "base"), lim, now);
    const variantProblems = {};
    for (const alias of Object.keys(a.variants || {})) {
      const p = AC.validateCard(AC.resolveCard({ ...a, closedAt: null }, alias), lim, now);
      if (p.length) variantProblems[alias] = p;
    }
    const deliveredTo = [...new Set(activities.recentCalls((c) => c.kind === "feed" && c.status === 200 && (c.cards || []).includes(a.id)).map((c) => c.alias))];
    return { ...a, status: statusOf(a, now), problems, variantProblems, answers: store.answersFor(a.id), deliveredTo };
  }

  function state() {
    const now = Date.now();
    const { lim, from } = currentLim();
    return {
      rev: store.rev, store: store.status(), lim, limFrom: from, behaviour: store.behaviour(), defaults: { feedMaxAge: cfg.feedMaxAge },
      feedUrl: cfg.publicUrl + cfg.feedPath, answerUrl: cfg.publicUrl + cfg.answerPath, appId: cfg.appId,
      aliases: store.aliases(), activities: store.list().map((a) => view(a, lim, now)),
      samples: Object.entries(AP.SAMPLES).map(([key, p]) => ({ key, label: p.label, expect: p.expect })),
      breakers: Object.entries(AP.BREAKERS || {}).map(([key, p]) => ({ key, label: p.label, expect: p.expect, reason: p.reason })),
      calls: activities.recentCalls().slice(-40).reverse(),
    };
  }

  function cleanAudience(aud, variants) {
    aud = aud && typeof aud === "object" ? aud : { kind: "all" };
    const kind = ["all", "list", "variants"].includes(aud.kind) ? aud.kind : null;
    if (!kind) throw Object.assign(new Error("audience.kind must be all, list or variants"), { status: 400 });
    const aliases = [...new Set((Array.isArray(aud.aliases) ? aud.aliases : []).map(String).filter((x) => ALIAS_RE.test(x)))].slice(0, 200);
    if (kind === "list" && !aliases.length) throw Object.assign(new Error("a list audience needs at least one alias"), { status: 400 });
    const v = {};
    if (kind === "variants") {
      for (const [alias, o] of Object.entries(variants || {})) {
        if (!ALIAS_RE.test(alias) || !o || typeof o !== "object" || Array.isArray(o)) continue;
        const clean = {};
        for (const k of Object.keys(o)) if (!["id", "type", "version", "answer", "answeredText"].includes(k)) clean[k] = o[k];
        v[alias] = clean;
      }
      if (!Object.keys(v).length && !aud.othersGetBase) throw Object.assign(new Error("per-user variants need at least one alias with its own content"), { status: 400 });
    }
    return { audience: { kind, aliases: kind === "variants" ? Object.keys(v) : kind === "list" ? aliases : [], othersGetBase: kind === "variants" ? !!aud.othersGetBase : undefined }, variants: kind === "variants" ? v : undefined };
  }

  // body: { card, audience?, variants?, expiresInHours?, allowInvalid?, breaker? }
  function create(b, breaker) {
    if (!b || typeof b.card !== "object" || !b.card || Array.isArray(b.card)) throw Object.assign(new Error("card (an object) is required"), { status: 400 });
    const card = { ...b.card };
    const type = card.type;
    const id = card.id === undefined || card.id === "" ? newId(type) : card.id;
    delete card.id;
    delete card.answer;
    delete card.answeredText;
    const version = Number.isInteger(card.version) ? card.version : 1;
    delete card.version;
    if (card.expiresAt === undefined && b.expiresInHours !== undefined) {
      const h = Number(b.expiresInHours);
      if (!Number.isFinite(h)) throw Object.assign(new Error("expiresInHours must be a number"), { status: 400 });
      card.expiresAt = new Date(Date.now() + h * 3600000).toISOString();
    }
    const { audience, variants } = cleanAudience(b.audience, b.variants);
    const now = new Date().toISOString();
    const a = { id, version, card, audience, variants, breaker: breaker || null, createdAt: now, updatedAt: now, closedAt: null };
    if (!breaker) {
      // a tester's own card: refuse problems unless they ask to keep it as a rule breaker
      const problems = AC.validateCard(AC.resolveCard({ ...a, audience: { kind: "all" } }, "base"), CREATE_LIM);
      for (const alias of Object.keys(variants || {})) for (const p of AC.validateCard(AC.resolveCard(a, alias), CREATE_LIM)) problems.push({ ...p, message: alias + ": " + p.message });
      if (typeof id !== "string" || !AC.ID_RE.test(id)) problems.push({ reason: "invalid_card", field: "id", message: "id must be 1 to 64 of A-Z a-z 0-9 _ . : -" });
      if (problems.length && !b.allowInvalid) throw Object.assign(new Error("the super app would refuse this card: " + problems.map((p) => p.message).join("; ")), { status: 422, code: "card_refused", problems });
      if (problems.length) a.breaker = { key: "custom", label: "Your own card with problems", reason: problems[0].reason, expect: "The super app must NOT show it and must report " + problems[0].reason + ": " + problems.map((p) => p.message).join("; ") };
    }
    if (typeof id !== "string" || id.length > 200 || !id) throw Object.assign(new Error("bad id"), { status: 400 });
    return store.add(a);
  }

  function fromPreset(key, b) {
    const ctx = { aliases: Array.isArray(b.aliases) && b.aliases.length ? b.aliases : store.aliases().slice(0, 10).map((x) => x.alias), count: b.count, lim: currentLim().lim };
    const sample = AP.SAMPLES[key];
    const breaker = (AP.BREAKERS || {})[key];
    const p = sample || breaker;
    if (!p) throw Object.assign(new Error("unknown preset " + key), { status: 404 });
    const built = p.build(Date.now(), ctx);
    const list = Array.isArray(built) ? built : [built];
    const marker = breaker ? { key, label: breaker.label, reason: breaker.reason, expect: breaker.expect } : null;
    return list.map((x) => create({ ...x, audience: x.audience || b.audience }, marker || x.breaker || null));
  }

  async function route(req, res, url, s) {
    const p = url.pathname;
    if (!p.startsWith("/api/activities")) return false;
    if (p === "/api/activities/mine") return false; // the session's own view (no operator needed), served by server.js
    if (p === "/api/activities/selftest") return false;
    const auth = operatorCheck(req, cfg.operatorToken);
    if (p === "/api/activities/auth") return send(res, auth.ok ? 200 : 401, auth), true;
    if (!auth.ok) return send(res, 401, { error: "operator_only", message: auth.message, mode: auth.mode }), true;
    const who = s && s.alias ? s.alias : "operator";
    const note = (title, data) => log.add(s ? s.key : "operator", "activity", title, data || {});

    if (p === "/api/activities" && req.method === "GET") return send(res, 200, state()), true;
    if (p === "/api/activities" && req.method === "POST") {
      const b = await readJson(req);
      const a = create(b);
      note(`composer: created ${a.card.type} ${a.id} (${a.audience.kind})${a.breaker ? " RULE BREAKER" : ""}`, { activity: a, by: who });
      return send(res, 201, { activity: a }), true;
    }
    if (p === "/api/activities/preset" && req.method === "POST") {
      const b = await readJson(req);
      const made = fromPreset(String(b.preset || ""), b);
      note(`composer: preset ${b.preset} -> ${made.map((a) => a.id).join(", ")}`, { activities: made, by: who });
      return send(res, 201, { activities: made }), true;
    }
    if (p === "/api/activities/behaviour" && req.method === "PUT") {
      const b = await readJson(req);
      const patch = {};
      const int = (v, lo, hi) => { const n = Number(v); return Number.isInteger(n) && n >= lo && n <= hi ? n : null; };
      if ("feedDelayMs" in b) patch.feedDelayMs = int(b.feedDelayMs, 0, 20000) ?? 0;
      if ("answerDelayMs" in b) patch.answerDelayMs = int(b.answerDelayMs, 0, 20000) ?? 0;
      if ("maxAge" in b) patch.maxAge = b.maxAge === null || b.maxAge === "" ? null : int(b.maxAge, 0, 86400);
      if ("feedMode" in b) patch.feedMode = ["normal", "error500", "error503"].includes(b.feedMode) ? b.feedMode : "normal";
      if ("answerMode" in b) patch.answerMode = ["normal", "error500", "error503", "refuse409", "refuse410", "refuse422"].includes(b.answerMode) ? b.answerMode : "normal";
      const out = store.setBehaviour(patch);
      note("composer: test behaviour " + JSON.stringify(out), { behaviour: out });
      return send(res, 200, { behaviour: out }), true;
    }
    if (p === "/api/activities/preview" && req.method === "GET") {
      const alias = url.searchParams.get("alias") || "";
      const cards = activities.cardsFor(alias);
      const { lim, from } = currentLim();
      return send(res, 200, { alias, cards, etag: activities.etagOf(cards), superAppShould: AC.checkFeed(cards, lim), lim, limFrom: from }), true;
    }
    if (p === "/api/activities/calls" && req.method === "GET") {
      return send(res, 200, { calls: activities.recentCalls(null, Number(url.searchParams.get("since") || 0)) }), true;
    }
    const m = p.match(/^\/api\/activities\/([^/]{1,600})(?:\/(next-step|close|reopen|clear-answers))?$/);
    if (m) {
      let id;
      try { id = decodeURIComponent(m[1]); } catch { return send(res, 400, { error: "bad_id" }), true; }
      const action = m[2];
      const a = store.get(id);
      if (!a) return send(res, 404, { error: "not_found", message: "no activity " + id }), true;
      if (!action && req.method === "GET") return send(res, 200, view(a, currentLim().lim, Date.now())), true;
      if (!action && req.method === "DELETE") {
        store.remove(id);
        note(`composer: deleted ${id} (and its answers)`, { by: who });
        return send(res, 200, { deleted: id }), true;
      }
      if (req.method === "POST" && action === "next-step") {
        if (a.card.type !== "status" || !Array.isArray(a.card.steps)) return send(res, 409, { error: "not_status", message: "only status cards have steps" }), true;
        if (a.card.current >= a.card.steps.length - 1) return send(res, 409, { error: "last_step", message: "already at the last step" }), true;
        store.update(id, (x) => { x.card.current += 1; x.version += 1; });
        note(`composer: ${id} moved to step ${a.card.current + 1} of ${a.card.steps.length} (version ${a.version})`, { by: who });
        return send(res, 200, { activity: a }), true;
      }
      if (req.method === "POST" && action === "close") {
        store.update(id, (x) => { x.closedAt = new Date().toISOString(); });
        note(`composer: closed ${id} (no longer in any feed)`, { by: who });
        return send(res, 200, { activity: a }), true;
      }
      if (req.method === "POST" && action === "reopen") {
        store.update(id, (x) => { x.closedAt = null; x.version += 1; });
        note(`composer: reopened ${id}`, { by: who });
        return send(res, 200, { activity: a }), true;
      }
      if (req.method === "POST" && action === "clear-answers") {
        const n = store.clearAnswers(id);
        store.update(id, (x) => { x.version += 1; });
        note(`composer: cleared ${n} answers of ${id} (users may answer again)`, { by: who });
        return send(res, 200, { cleared: n }), true;
      }
    }
    return send(res, 404, { error: "not_found" }), true;
  }

  return { route, state, create, fromPreset, currentLim };
}

module.exports = { createActivityAdmin, operatorCheck, CREATE_LIM };
