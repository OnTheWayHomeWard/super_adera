// The mini-app side of Activities (docs/src/17-activities.html, sections 8 and 9): the two endpoints the super app calls
// DIRECTLY with an activity ticket.
//   GET  /adera/activities        the feed: the active cards for the ticket's alias, ETag + Cache-Control max-age, 304 on match
//   POST /adera/activity-answers  an answer: checked against what THIS alias was offered, idempotent by answerId
// Bridge Lab is a test tool: the feed serves its cards AS STORED (rule-breaking cards too, and more than maxCards), so the
// super app's own checks can be tested. A real partner would cut at lim.maxCards and only store valid cards.
"use strict";
const crypto = require("node:crypto");
const AC = require("../public/js/activity-cards.js");
const { verifyActivityTicket, bearer } = require("./ticket");

const ANSWER_ID_RE = /^[A-Za-z0-9_.:-]{1,100}$/;
const MAX_CALLS = 300;

function createActivities({ store, jwks, cfg, log, SHARED, readBody }) {
  const calls = []; // recent feed and answer calls (memory only), newest last: the composer and the test steps read them
  let callSeq = 0;

  function record(rec) {
    rec.seq = ++callSeq;
    rec.at = new Date().toISOString();
    calls.push(rec);
    if (calls.length > MAX_CALLS) calls.splice(0, calls.length - MAX_CALLS);
    return rec;
  }

  function corsHeaders() {
    // the native app needs none; a web build of the super app would (the ETag must be readable)
    return { "Access-Control-Allow-Origin": "*", "Access-Control-Expose-Headers": "ETag, Cache-Control" };
  }

  function sendJson(res, status, body, headers = {}) {
    res.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store", ...corsHeaders(), ...headers });
    res.end(body === undefined ? undefined : JSON.stringify(body));
  }

  async function checkTicket(req) {
    const t = await verifyActivityTicket(bearer(req), { jwks, appId: cfg.appId, issuer: cfg.issuer, skew: 60 });
    const c = t.claims || {};
    t.summary = { sub: c.sub, aud: c.aud, iss: c.iss, scope: c.scope, lang: c.lang, lim: c.lim, iat: c.iat, exp: c.exp, jti: c.jti, kid: t.header && t.header.kid };
    return t;
  }

  const ticketLog = (t) => ({ valid: t.valid, reason: t.reason, claims: t.summary, checks: t.checks.map((x) => (x.ok ? "ok " : x.mandatory ? "FAIL " : "warn ") + x.check + ": " + x.detail) });

  // the cards one alias gets now, in the store's order (newest first), each with that alias's answer if any
  function cardsFor(alias, now = Date.now()) {
    const out = [];
    for (const a of store.list()) {
      const card = AC.resolveCard(a, alias);
      if (!card) continue;
      // a normal card disappears from the feed once expired; a rule breaker is served as stored (the phone must hide it)
      if (!a.breaker && Date.parse(card.expiresAt) <= now) continue;
      const ans = store.answerOf(a.id, alias);
      card.answer = ans ? ans.answer : null;
      if (ans) card.answeredText = ans.answeredText;
      out.push(card);
    }
    // the tester's own cards first, the always-ready ones last (so maxCards never hides a test's cards)
    const standing = new Set(store.list().filter((a) => a.standing).map((a) => a.id));
    return out.filter((c) => !standing.has(c.id)).concat(out.filter((c) => standing.has(c.id)));
  }

  const etagOf = (cards) => '"' + crypto.createHash("sha256").update(JSON.stringify(cards)).digest("base64url").slice(0, 22) + '"';
  const etagMatches = (header, etag) => typeof header === "string" && header.split(",").map((x) => x.trim().replace(/^W\//, "")).some((x) => x === etag || x === "*");
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  // ------------------------------------------------------------------------------------------------ GET feed
  async function feed(req, res, url) {
    const started = Date.now();
    const b = store.behaviour();
    const qDelay = Number(url.searchParams.get("delay") || 0);
    const delay = Math.min(Math.max(Number.isFinite(qDelay) && qDelay > 0 ? qDelay : Number(b.feedDelayMs || 0), 0), 20000);
    const t = await checkTicket(req);
    const key = t.valid ? t.alias : SHARED;
    const meta = { ifNoneMatch: req.headers["if-none-match"] || null, acceptLanguage: req.headers["accept-language"] || null, userAgent: req.headers["user-agent"] || null };
    if (req.headers["x-lab-selftest"]) meta.selftest = true; // Bridge Lab calling itself with broken tickets (test AC02)
    if (!t.valid) {
      const rec = record({ kind: "feed", alias: null, status: 401, ms: Date.now() - started, ticket: ticketLog(t), ...meta });
      log.add(key, "activity", `feed GET -> 401 bad ticket: ${t.reason}`, { request: { method: "GET", path: url.pathname + url.search, ...meta }, status: 401, ticket: rec.ticket });
      return sendJson(res, 401, { error: "invalid_ticket", message: t.reason });
    }
    store.seeAlias(t.alias, "activity ticket");
    if (delay) await sleep(delay);
    const mode = b.feedMode || "normal";
    if (mode === "error500" || mode === "error503") {
      const status = mode === "error500" ? 500 : 503;
      const rec = record({ kind: "feed", alias: t.alias, status, ms: Date.now() - started, delay, mode, ticket: ticketLog(t), ...meta });
      log.add(key, "activity", `feed GET -> ${status} (composer: feed mode ${mode})`, { status, ms: rec.ms, delayMs: delay, ticket: rec.ticket });
      return sendJson(res, status, { error: "test_failure", message: "Bridge Lab was told to fail the feed (composer)" });
    }
    const cards = cardsFor(t.alias);
    const etag = etagOf(cards);
    const maxAge = Number.isInteger(b.maxAge) ? b.maxAge : cfg.feedMaxAge;
    const headers = { ETag: etag, "Cache-Control": "private, max-age=" + maxAge };
    const notModified = etagMatches(meta.ifNoneMatch, etag);
    const status = notModified ? 304 : 200;
    const check = AC.checkFeed(cards, t.lim || undefined);
    const rec = record({ kind: "feed", alias: t.alias, status, ms: Date.now() - started, delay, etag, cards: cards.map((c) => c.id), ticket: ticketLog(t),
      expectShown: check.shown.map((c) => c.id), expectDropped: check.dropped.map((d) => ({ id: d.id, reason: d.reason })), ...meta });
    log.add(key, "activity", `feed GET -> ${status}${notModified ? " (ETag matches)" : " " + cards.length + " cards"}${delay ? " after " + delay + " ms delay" : ""}`, {
      request: { method: "GET", path: url.pathname + url.search, ...meta }, status, ms: rec.ms, delayMs: delay,
      response: { headers, cards: notModified ? undefined : cards }, ticket: rec.ticket,
      superAppShould: { show: rec.expectShown, drop: rec.expectDropped, limitsFromTicket: t.lim },
    });
    if (notModified) return sendJson(res, 304, undefined, headers);
    return sendJson(res, 200, { cards }, headers);
  }

  // ------------------------------------------------------------------------------------------------ POST answer
  async function answer(req, res, url) {
    const started = Date.now();
    const b = store.behaviour();
    const t = await checkTicket(req);
    const key = t.valid ? t.alias : SHARED;
    let body = null;
    let raw = "";
    try {
      raw = (await readBody(req, 16 * 1024)).toString("utf8");
      body = raw ? JSON.parse(raw) : null;
    } catch {
      body = undefined;
    }
    const reply = (status, out, note, extra = {}) => {
      const rec = record({ kind: "answer", alias: t.valid ? t.alias : null, status, ms: Date.now() - started, ticket: ticketLog(t), body: body === undefined ? { _raw: raw.slice(0, 300) } : body, result: out, note, ...extra });
      log.add(key, "activity", `answer POST ${body && body.cardId ? body.cardId + " " : ""}-> ${status}${note ? " " + note : ""}`, {
        request: { method: "POST", path: url.pathname, body: rec.body }, status, ms: rec.ms, response: out, ticket: rec.ticket, ...extra,
      });
      return sendJson(res, status, out);
    };
    if (!t.valid) return reply(401, { error: "invalid_ticket", message: t.reason }, "bad ticket: " + t.reason);
    store.seeAlias(t.alias, "activity ticket");
    if (body === undefined || body === null || typeof body !== "object" || Array.isArray(body)) return reply(400, { error: "bad_request", message: "the body must be a JSON object" }, "not JSON");
    const { cardId, answerId } = body;
    if (typeof cardId !== "string" || !AC.ID_RE.test(cardId)) return reply(422, { error: "invalid_answer", message: "cardId must be 1 to 64 of A-Z a-z 0-9 _ . : -" }, "bad cardId");
    if (typeof answerId !== "string" || !ANSWER_ID_RE.test(answerId)) return reply(422, { error: "invalid_answer", message: "answerId must be 1 to 100 of A-Z a-z 0-9 _ . : -" }, "bad answerId");

    // test modes set in the composer (offline retry, partner refusals)
    const mode = b.answerMode || "normal";
    if (b.answerDelayMs) await sleep(Math.min(Number(b.answerDelayMs) || 0, 20000));
    if (mode === "error503" || mode === "error500") {
      const status = mode === "error500" ? 500 : 503;
      return reply(status, { error: "test_failure", message: "Bridge Lab was told to fail answers (composer): the super app must keep the answer and retry with the same answerId" }, "(composer: answer mode " + mode + ")", { answerId });
    }

    // a repeated answerId is the same answer: answer again with what was stored, whatever this body says
    const prior = store.answerById(answerId);
    if (prior) {
      const a = store.get(prior.activityId);
      const card = a ? AC.resolveCard(a, prior.alias) : null;
      if (prior.alias !== t.alias || !card) return reply(409, { error: "already_answered", message: "this answerId belongs to another answer" }, "answerId reused for something else", { answerId });
      prior.repeats = (prior.repeats || 0) + 1;
      prior.lastRepeatAt = new Date().toISOString();
      store.changed();
      card.answer = prior.answer;
      card.answeredText = prior.answeredText;
      return reply(200, { card }, "repeated answerId " + answerId + " (retry #" + prior.repeats + "): same answer, not stored again", { answerId, repeat: prior.repeats });
    }

    const a = store.get(cardId);
    const card = a ? AC.resolveCard(a, t.alias) : null;
    if (mode === "refuse409" || mode === "refuse410" || mode === "refuse422") {
      const status = Number(mode.slice(-3));
      const err = { 409: "already_answered", 410: "expired", 422: "invalid_answer" }[status];
      return reply(status, { error: err, message: "Bridge Lab was told to refuse answers with " + status + " (composer): the super app must refresh this source and show its current card" }, "(composer: answer mode " + mode + ")", { answerId });
    }
    if (!card) return reply(410, { error: "expired", message: a ? "this card is closed or not for this user any more" : "no such card (deleted?)" }, a ? "card closed / not offered to this alias" : "unknown card", { answerId });
    if (Date.parse(card.expiresAt) <= Date.now()) return reply(410, { error: "expired", message: "the card expired at " + card.expiresAt }, "card expired", { answerId });
    const existing = store.answerOf(a.id, t.alias);
    if (existing) {
      card.answer = existing.answer;
      card.answeredText = existing.answeredText;
      return reply(409, { error: "already_answered", message: "this user answered already (answerId " + existing.answerId + ")", card }, "already answered by this alias", { answerId });
    }
    const ans = AC.answerFromBody(body);
    const problem = AC.validateAnswer(card, ans);
    if (problem) return reply(422, { error: "invalid_answer", message: problem }, problem, { answerId });
    const versionNote = body.version !== undefined && body.version !== card.version ? " (answered version " + body.version + ", current " + card.version + ")" : "";
    const rec = store.addAnswer({
      activityId: a.id, alias: t.alias, answerId, answer: ans, answeredText: AC.answeredText(card, ans),
      answeredAt: typeof body.answeredAt === "string" ? body.answeredAt.slice(0, 40) : null, receivedAt: new Date().toISOString(),
      version: body.version === undefined ? null : body.version, cardVersion: card.version, lang: t.lang,
    });
    card.answer = rec.answer;
    card.answeredText = rec.answeredText;
    return reply(200, { card }, "stored" + versionNote, { answerId });
  }

  function preflight(req, res) {
    res.writeHead(204, { ...corsHeaders(), "Access-Control-Allow-Methods": "GET, POST, OPTIONS", "Access-Control-Allow-Headers": "Authorization, Content-Type, If-None-Match, Accept-Language", "Access-Control-Max-Age": "600" });
    res.end();
  }

  // routes of the two endpoints; true when handled
  async function route(req, res, url) {
    if (url.pathname === cfg.feedPath) {
      if (req.method === "OPTIONS") return preflight(req, res), true;
      if (req.method === "GET" || req.method === "HEAD") return await feed(req, res, url), true;
    }
    if (url.pathname === cfg.answerPath) {
      if (req.method === "OPTIONS") return preflight(req, res), true;
      if (req.method === "POST") return await answer(req, res, url), true;
    }
    return false;
  }

  const recentCalls = (filter, since = 0) => calls.filter((c) => c.seq > since && (!filter || filter(c)));

  return { route, cardsFor, recentCalls, etagOf };
}

module.exports = { createActivities };
