// Unit tests of Bridge Lab's logic, no browser and no stack: node --test bridge-lab/tests/unit.test.mjs (or tests/run_unit.sh).
// The fake bridge (stub-bridge.js) lives only in tests/.
import test from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import fs from "node:fs";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const BM = require("../public/js/bridge.js");
const Lab = require("../public/js/lab.js");
const LabTests = require("../public/js/tests.js");
const BNR = require("../public/js/banners.js");
const { installStub } = require("./stub-bridge.js");
const { verifyLaunchToken, tamperedVariants } = require("../server/launch.js");
const { mask } = require("../server/partner.js");
const { Logbook } = require("../server/logbook.js");

function fakeWin() {
  return { location: { origin: "http://localhost:8095", pathname: "/", search: "", hash: "" }, navigator: { userAgent: "node" } };
}
function memStorage(broken) {
  const m = new Map();
  return { getItem: (k) => { if (broken) throw new Error("blocked"); return m.has(k) ? m.get(k) : null; }, setItem: (k, v) => { if (broken) throw new Error("blocked"); m.set(k, String(v)); }, removeItem: (k) => m.delete(k) };
}
function makeLab(win, extra) {
  const monitor = BM.createMonitor(win);
  const lab = Lab.createLab(Object.assign({ win, storage: memStorage(), fetch: async () => ({ status: 200, text: async () => "{}" }), monitor, tests: LabTests.tests,
    config: { capabilities: [{ key: "user.basic" }], entryUrl: "http://localhost:8095/?entry=1" }, BridgeMonitor: BM }, extra || {}));
  lab.openedAt = { href: "http://localhost:8095/", origin: "http://localhost:8095", pathname: "/", search: "", hash: "", query: {}, launchToken: null, ms: Date.now() };
  return lab;
}

// ------------------------------------------------------------------------------------------ message validation
test("a request in the spec's format is valid", () => {
  const r = BM.validateRequest(JSON.stringify({ adera: 1, id: "m_17", method: "requestPermission", params: { capability: "location.fine" } }));
  assert.deepEqual(r.violations, []);
});
test("bad requests are named", () => {
  assert.match(BM.validateRequest(JSON.stringify({ id: "x", method: "getPermission" })).violations.join(), /adera/);
  assert.match(BM.validateRequest(JSON.stringify({ adera: 1, id: "x".repeat(65), method: "getPermission" })).violations.join(), /64/);
  assert.match(BM.validateRequest(JSON.stringify({ adera: 1, id: "a", method: "nope" })).violations.join(), /unknown method/);
  assert.match(BM.validateRequest("{").violations.join(), /not JSON/);
  assert.match(BM.validateRequest({ adera: 1, id: "a", method: "getPermission" }).violations.join(), /JSON string/);
});
test("answers: id matching, ok/result, error codes, states", () => {
  const pending = new Map([["m_1", { method: "requestPermission" }]]);
  assert.deepEqual(BM.validateAnswer({ adera: 1, id: "m_1", ok: true, result: { state: "granted" } }, pending).violations, []);
  assert.match(BM.validateAnswer({ adera: 1, id: "m_1", ok: true, result: { state: "maybe" } }, pending).violations.join(), /state/);
  assert.match(BM.validateAnswer({ id: "m_1", ok: true, result: { state: "granted" } }, pending).violations.join(), /adera/);
  assert.match(BM.validateAnswer({ adera: 1, id: "m_1", ok: false, error: { code: "oops", message: "x" } }, pending).violations.join(), /table/);
  assert.equal(BM.validateAnswer({ adera: 1, id: "zzz", ok: true, result: {} }, pending).request, undefined);
});
test("location results: fine needs a valid location, coarse never coordinates", () => {
  assert.deepEqual(BM.validateResult("getLocation", { state: "granted", location: { latitude: 9, longitude: 38, accuracyMeters: 5, at: "2026-11-04T09:12:44Z" } }, "api"), []);
  assert.match(BM.validateResult("getLocation", { state: "granted", place: { countryCode: "ET", region: "A", city: "A", latitude: 9 } }, "api").join(), /coordinates/);
  assert.match(BM.validateResult("getLocation", { state: "granted" }, "api").join(), /without location/);
  assert.match(BM.validateResult("getLocation", { state: "denied", location: {} }, "api").join(), /reading/);
});

// ------------------------------------------------------------------------------------------ the monitor with no bridge and with a stub
test("no window.adera -> no-bridge; the verdict is 'not developed' with what to build", async () => {
  const lab = makeLab(fakeWin());
  const o = await lab.call("getPermission", ["user.basic"]);
  assert.equal(o.kind, "no-bridge");
  const v = lab.expectState(o, ["granted"], lab.monitor);
  assert.equal(v.verdict, "notdev");
  assert.match(v.mustDo, /Inject window.adera/);
});
test("a stub that follows the spec: calls resolve, the wire is captured both ways and valid", async () => {
  const win = fakeWin();
  installStub(win);
  const lab = makeLab(win);
  const o = await lab.call("getPermission", ["user.basic"]);
  assert.equal(o.kind, "resolved");
  assert.equal(o.value, "granted");
  const out = lab.monitor.entries.find((e) => e.dir === "out");
  const inn = lab.monitor.entries.find((e) => e.dir === "in");
  assert.ok(out && inn, "both directions captured");
  assert.deepEqual(out.violations, []);
  assert.deepEqual(inn.violations, []);
  assert.equal(lab.expectState(o, ["granted"], lab.monitor).verdict, "pass");
  assert.equal(lab.expectReject(await lab.call("requestPermission", ["NOT A KEY"]), "invalid_params", lab.monitor).verdict, "pass");
});
test("raw malformed messages get invalid_message / unknown_method answers, matched even without an id", async () => {
  const win = fakeWin();
  installStub(win);
  const lab = makeLab(win);
  for (const msg of ["not json", "[1]", { adera: 1, method: "getPermission", params: { capability: "user.basic" } }]) {
    const r = await lab.raw(msg, 1000);
    assert.equal(lab.expectRawError(r, "invalid_message", lab.monitor).verdict, "pass", JSON.stringify(msg));
  }
  const r = await lab.raw({ adera: 1, id: "lab_raw_x1", method: "explode", params: {} }, 1000, "lab_raw_x1");
  assert.equal(lab.expectRawError(r, "unknown_method", lab.monitor).verdict, "pass");
  assert.equal(lab.monitor.entries.filter((e) => e.unsolicited).length, 0);
});
test("an answer with the wrong id -> fail (id mismatch), and it is logged as unsolicited", async () => {
  const win = fakeWin();
  installStub(win, { broken: "wrong-id" });
  const lab = makeLab(win);
  const o = await lab.call("getPermission", ["user.basic"], 300);
  assert.equal(o.kind, "timeout");
  const v = lab.expectState(o, ["granted"], lab.monitor);
  assert.equal(v.verdict, "fail");
  assert.match(v.note, /id mismatch/);
  assert.ok(lab.monitor.entries.some((e) => e.unsolicited));
});
test("no answer at all -> not developed ('did not answer')", async () => {
  const win = fakeWin();
  installStub(win, { broken: "silent" });
  const lab = makeLab(win);
  const v = lab.expectState(await lab.call("getPermission", ["user.basic"], 200), ["granted"], lab.monitor);
  assert.equal(v.verdict, "notdev");
  assert.match(v.note, /did not answer/);
});
test("a missing method -> not developed naming it", async () => {
  const win = fakeWin();
  installStub(win, { broken: "no-getLocation" });
  const lab = makeLab(win);
  const v = lab.expectState(await lab.call("getLocation", []), ["granted"], lab.monitor);
  assert.equal(v.verdict, "notdev");
  assert.match(v.note, /getLocation/);
  assert.match(v.mustDo, /getLocation/);
});
test("a method that throws or returns no Promise is a fail", async () => {
  const win = fakeWin();
  win.adera = { getPermission() { throw new Error("boom"); }, requestPermission() { return "granted"; } };
  const lab = makeLab(win);
  assert.equal(lab.expectState(await lab.call("getPermission", ["x.y"]), ["granted"], lab.monitor).verdict, "fail");
  assert.equal(lab.expectState(await lab.call("requestPermission", ["x.y"]), ["granted"], lab.monitor).verdict, "fail");
});
test("a late injection is noticed by wrap()", () => {
  const win = fakeWin();
  const m = BM.createMonitor(win);
  assert.equal(m.wrap().injected, false);
  installStub(win);
  assert.equal(m.wrap().injected, true);
  assert.equal(m.state.wiredOut, true);
  assert.equal(m.state.wiredIn, true);
});

// ------------------------------------------------------------------------------------------ results, storage, report
test("storage that throws (blocked localStorage) does not break the lab", () => {
  const lab = makeLab(fakeWin(), { storage: memStorage(true) });
  lab.saveResult("B01", { status: "pass" });
  assert.equal(lab.result("B01").status, "pass");
});
test("suggestion and report: a notdev step puts the test in 'what the super app still needs to build'", async () => {
  const lab = makeLab(fakeWin());
  const t = LabTests.tests.find((x) => x.id === "B01");
  const v = await lab.runStep(t, 0);
  assert.equal(v.verdict, "notdev");
  assert.equal(lab.suggest(t), "notdev");
  lab.saveResult("B01", { status: "notdev", note: "nothing injected" });
  const r = lab.report();
  assert.equal(r.counts.notdev, 1);
  assert.equal(r.counts.total, 146);
  assert.ok(r.superAppTodo.find((x) => x.id === "B01" && x.mustDo[0].includes("Inject window.adera")));
  const md = lab.reportMarkdown();
  assert.match(md, /## What the super app still needs to build/);
  assert.match(md, /\| B01 \|/);
  lab.reset();
  assert.equal(lab.report().counts.notdev, 0);
});

// ------------------------------------------------------------------------------------------ the test list itself
test("146 tests, unique ids, every auto step runnable, every test has a spec link", () => {
  const ids = LabTests.tests.map((t) => t.id);
  assert.equal(ids.length, 146);
  assert.equal(new Set(ids).size, 146);
  for (const t of LabTests.tests) {
    assert.ok(t.spec, t.id + " spec");
    assert.ok(t.steps.length, t.id + " steps");
    for (const s of t.steps) if (s.kind === "auto") assert.equal(typeof s.run, "function", t.id);
  }
});
test("the README lists exactly the same tests", () => {
  const readme = fs.readFileSync(new URL("../README.md", import.meta.url), "utf8");
  const listed = [...readme.matchAll(/^\| ((?:L|B|P|S|LO|PR|N|C|D|SA|E|O|BN|AC)\d\d) \|/gm)].map((m) => m[1]);
  assert.deepEqual(listed.sort(), LabTests.tests.map((t) => t.id).sort());
});
test("every spec link points at an existing page and anchor in docs/guides", () => {
  const root = new URL("../../docs/guides/", import.meta.url);
  for (const t of LabTests.tests) {
    const [page, anchor] = t.spec.split("#");
    const html = fs.readFileSync(new URL(page, root), "utf8");
    if (anchor) assert.ok(html.includes('id="' + anchor + '"'), t.id + ": " + t.spec);
  }
});

// ------------------------------------------------------------------------------------------ backend: launch token verification
function makeIssuer() {
  const { privateKey, publicKey } = crypto.generateKeyPairSync("rsa", { modulusLength: 2048 });
  const kid = "test-kid";
  const jwks = { key: async (k) => { if (k !== kid) throw new Error("unknown key id " + k); return publicKey; }, kids: () => [kid] };
  const enc = (o) => Buffer.from(JSON.stringify(o)).toString("base64url");
  const issue = (claims) => {
    const h = enc({ alg: "RS256", typ: "JWT", kid });
    const c = enc(claims);
    return h + "." + c + "." + crypto.sign("sha256", Buffer.from(h + "." + c), privateKey).toString("base64url");
  };
  return { jwks, issue };
}
const now = Math.floor(Date.now() / 1000);
const claims = { iss: "adera", aud: "app-1", sub: "u_p_abc", env: "dev", scopes: ["user.basic"], iat: now, exp: now + 300, jti: "j1" };

test("a good token verifies; replay is flagged, not refused", async () => {
  const { jwks, issue } = makeIssuer();
  const seen = new Map();
  const r = await verifyLaunchToken(issue(claims), { jwks, appId: "app-1", env: "dev", seenJti: seen });
  assert.equal(r.valid, true, r.reason);
  const again = await verifyLaunchToken(issue(claims), { jwks, appId: "app-1", env: "dev", seenJti: seen });
  assert.equal(again.valid, true);
  assert.equal(again.replay, true);
});
test("expired, wrong app, wrong env, wrong issuer are rejected with the reason", async () => {
  const { jwks, issue } = makeIssuer();
  const tok = issue(claims);
  assert.match((await verifyLaunchToken(tok, { jwks, appId: "app-1", env: "dev", now: now + 301 })).reason, /^exp/);
  assert.match((await verifyLaunchToken(tok, { jwks, appId: "other", env: "dev" })).reason, /another app/);
  assert.match((await verifyLaunchToken(tok, { jwks, appId: "app-1", env: "prod" })).reason, /^env/);
  assert.match((await verifyLaunchToken(issue({ ...claims, iss: "evil" }), { jwks, appId: "app-1", env: "dev" })).reason, /^iss/);
});
test("all seven tampered variants are rejected by the expected check", async () => {
  const { jwks, issue } = makeIssuer();
  for (const v of tamperedVariants(issue(claims))) {
    const r = await verifyLaunchToken(v.token, { jwks, appId: v.expectAud || "app-1", env: "dev" });
    const failed = r.checks.find((c) => !c.ok && c.mandatory);
    assert.equal(r.valid, false, v.name);
    assert.equal(failed.check, v.expect, v.name + ": " + r.reason);
  }
});

// ------------------------------------------------------------------------------------------ backend: masking and the log book
test("personal data is masked in the backend log", () => {
  const m = mask({ alias: "u_p_1", phone: "+251900000001", email: "demo.abebe@example.com", fullName: "Demo Abebe Kebede", address: { city: "Addis Ababa" } });
  assert.equal(m.phone, "+2519******01");
  assert.equal(m.email, "d***@example.com");
  assert.equal(m.fullName, "D*** A*** K***");
  assert.equal(m.alias, "u_p_1");
});
test("log book: per key, capped, merge from anonymous to alias", () => {
  const log = new Logbook(3);
  const orig = console.log;
  console.log = () => {};
  try {
    for (let i = 0; i < 5; i++) log.add("anon-1", "note", "n" + i);
    log.add("unmatched", "callback", "shared");
    assert.equal(log.history("anon-1").filter((e) => e.key === "anon-1").length, 3);
    assert.ok(log.history("anon-1").some((e) => e.title === "shared"));
    log.merge("anon-1", "u_p_x");
    assert.equal(log.history("u_p_x").filter((e) => e.kind === "note").length, 3);
  } finally {
    console.log = orig;
  }
});

// ------------------------------------------------------------------------------------------ banners
test("banner route joins the launch url as documented (one slash, queries kept, same host)", () => {
  assert.equal(BNR.joinRoute("https://www.zayride.com?launch=eyJ", "/promo/first-ride"), "https://www.zayride.com/promo/first-ride?launch=eyJ");
  assert.equal(BNR.joinRoute("http://localhost:8095/?entry=1&launch=T", "/deeplink/banner?promo=1"), "http://localhost:8095/deeplink/banner?promo=1&entry=1&launch=T");
  assert.equal(BNR.joinRoute("https://a.example/app/?launch=T", "/x"), "https://a.example/app/x?launch=T");
  assert.equal(BNR.joinRoute("https://a.example/?launch=T", null), "https://a.example/?launch=T");
});
test("banner language fallback, size choice, image proxy URL", () => {
  assert.deepEqual(BNR.pickText({ en: "Hi", am: "ሰላም" }, "am"), { text: "ሰላም", lang: "am", fallback: false });
  assert.deepEqual(BNR.pickText({ en: "Hi" }, "om"), { text: "Hi", lang: "en", fallback: true });
  const imgs = { small: { width: 480 }, medium: { width: 960 }, large: { width: 1600 } };
  assert.equal(BNR.pickSize(imgs, 360, 1), "small");
  assert.equal(BNR.pickSize(imgs, 390, 2), "medium");
  assert.equal(BNR.pickSize(imgs, 800, 3), "large");
  assert.equal(BNR.imgUrl("http://127.0.0.1:9000/adera-media/a.jpg?X=1&Y=2"), "/lab/img?u=http%3A%2F%2F127.0.0.1%3A9000%2Fadera-media%2Fa.jpg%3FX%3D1%26Y%3D2");
});
test("banner field checks and tap advice per action type", () => {
  const images = { small: { url: "u", width: 480, height: 192 }, medium: { url: "u", width: 960, height: 384 }, large: { url: "u", width: 1600, height: 640 } };
  const base = { id: "1", title: { en: "T" }, placement: "HOME_HERO", category: "PROMOTION", images, startsAt: "2026-01-01T00:00:00Z", endsAt: null };
  assert.deepEqual(BNR.validate({ ...base, actionType: "MINI_APP", target: "/x", app: { slug: "bridge-lab" } }), []);
  assert.match(BNR.validate({ ...base, actionType: "EXTERNAL", target: "http://x" }).join(), /https/);
  assert.match(BNR.validate({ ...base, actionType: "INTERNAL", target: "https://x" }).join(), /adera:/);
  assert.match(BNR.validate({ ...base, actionType: "NONE", target: "/x" }).join(), /NONE/);
  assert.match(BNR.validate({ ...base, actionType: "MINI_APP", target: "//evil", app: { slug: "a" } }).join(), /route/);
  assert.match(BNR.validate({ ...base, actionType: "NONE", target: null, endsAt: "2020-01-01T00:00:00Z" }).join(), /ended/);
  const a = BNR.advice({ ...base, actionType: "MINI_APP", target: "/deeplink/banner", app: { slug: "bridge-lab" } }, { slug: "bridge-lab", entryUrl: "https://bridge-lab.example/?entry=1" });
  assert.ok(a.steps.some((x) => x.includes("POST /api/v1/me/apps/bridge-lab/launch")));
  assert.ok(a.steps.some((x) => x.includes("https://bridge-lab.example/deeplink/banner?entry=1&launch=<token>")), a.steps.join(" | "));
  assert.match(BNR.advice({ ...base, actionType: "EXTERNAL", target: "https://x" }).steps.join(), /browser/);
  assert.match(BNR.advice({ ...base, actionType: "NONE", target: null }).steps.join(), /not tappable/);
});

// ------------------------------------------------------------------------------------------ activities
const ACards = require("../public/js/activity-cards.js");
const APresets = require("../public/js/activity-presets.js");
const { verifyActivityTicket } = require("../server/ticket.js");
const { ActivityStore } = require("../server/activity-store.js");
const { createActivities } = require("../server/activities.js");
const { operatorCheck } = require("../server/activity-admin.js");
const LIM = { types: ACards.TYPES, maxCards: 5, maxHours: 24, maxCardBytes: 4096 };
const inH = (h) => new Date(Date.now() + h * 3600000).toISOString();
const yesNo = (more) => Object.assign({ id: "q1", type: "yes_no", version: 1, title: { en: "Coming?", am: "ይመጣሉ?" }, options: [{ value: "yes", label: "Yes" }, { value: "no", label: "No" }], expiresAt: inH(2), answer: null }, more || {});
const reasons = (card, lim) => ACards.validateCard(card, lim || LIM).map((p) => p.reason);

test("activities: every sample is a valid card (variants too); every rule breaker is refused for its reason", () => {
  const now = Date.now();
  const lim = { ...LIM, types: ACards.TYPES.filter((t) => t !== "rating") };
  for (const [key, p] of Object.entries(APresets.SAMPLES)) {
    const b = p.build(now, { aliases: ["u_p_a", "u_p_b", "u_p_c"] });
    assert.deepEqual(reasons({ id: "x", ...b.card }), [], key);
    for (const [alias, v] of Object.entries(b.variants || {})) assert.deepEqual(reasons({ id: "x", ...b.card, ...v }), [], key + " " + alias);
  }
  for (const [key, p] of Object.entries(APresets.BREAKERS)) {
    const list = [].concat(p.build(now, { lim, count: 7 }));
    const cards = list.map((x, i) => ({ id: "c" + i, version: 1, ...x.card }));
    const out = ACards.checkFeed(cards, key === "break_unticked_type" ? lim : LIM, now);
    if (p.reason === "html") { assert.equal(out.shown.length, 1, key); continue; }
    assert.ok(out.dropped.length >= 1 && out.dropped.every((d) => d.reason === p.reason), key + ": " + JSON.stringify(out.dropped.map((d) => d.reason)));
  }
});
test("activities: the card checker names type, expiry, size and field problems", () => {
  assert.deepEqual(reasons(yesNo()), []);
  assert.deepEqual(reasons(yesNo({ type: "pay" })).slice(0, 1), ["type_not_allowed"]);
  assert.deepEqual(reasons(yesNo(), { ...LIM, types: ["info"] }), ["type_not_allowed"]);
  assert.deepEqual(reasons(yesNo({ expiresAt: inH(25) })), ["expiry_too_long"]);
  assert.deepEqual(reasons(yesNo({ expiresAt: inH(23.9) })), []);
  assert.deepEqual(reasons(yesNo({ expiresAt: inH(-0.1) })), ["expired"]);
  assert.deepEqual(reasons(yesNo({ padding: "x".repeat(5000) })), ["too_large"]);
  assert.deepEqual(reasons(yesNo({ title: "x".repeat(81) })), ["invalid_card"]);
  assert.deepEqual(reasons(yesNo({ title: "ሀ".repeat(80) })), [], "Amharic letters count as one character each");
  assert.deepEqual(reasons(yesNo({ options: [{ value: "a", label: "A" }] })), ["invalid_card"]);
  assert.deepEqual(reasons(yesNo({ options: [{ value: "a", label: "A" }, { value: "a", label: "B" }] })), ["invalid_card"]);
  assert.deepEqual(reasons(yesNo({ id: "bad id" })), ["invalid_card"]);
  assert.deepEqual(reasons(yesNo({ image: "http://x.example/a.jpg" })), ["invalid_card"]);
  assert.deepEqual(reasons({ id: "i", type: "info", title: "T", expiresAt: inH(1), button: { label: "Go", path: "https://evil.example" } }), ["invalid_card"]);
  assert.deepEqual(reasons({ id: "i", type: "info", title: "T", expiresAt: inH(1), button: { label: "Go", path: "/x?y=1" } }), []);
  assert.ok(reasons({ id: "m", type: "multi_choice", title: "T", expiresAt: inH(1), min: 3, max: 2, options: [{ value: "a", label: "A" }, { value: "b", label: "B" }, { value: "c", label: "C" }] }).includes("invalid_card"));
  assert.deepEqual(reasons({ id: "s", type: "status", title: "T", expiresAt: inH(1), steps: [{ label: "a" }, { label: "b" }], current: 2 }), ["invalid_card"]);
  assert.deepEqual(reasons({ id: "r", type: "rating", title: "T", expiresAt: inH(1), stars: 6 }), ["invalid_card"]);
  assert.deepEqual(reasons({ id: "t", type: "text", title: "T", expiresAt: inH(1), maxLength: 501 }), ["invalid_card"]);
  const feed = ACards.checkFeed([1, 2, 3, 4, 5, 6, 7].map((i) => yesNo({ id: "c" + i })).concat([yesNo({ id: "c1" })]), LIM);
  assert.deepEqual(feed.shown.map((c) => c.id), ["c1", "c2", "c3", "c4", "c5"]);
  assert.deepEqual(feed.dropped.map((d) => d.reason), ["over_max_cards", "over_max_cards", "invalid_card"]);
});
test("activities: audience and per-user variants", () => {
  const a = { id: "pick", version: 3, card: { type: "dropdown", title: "Pick", options: [{ value: "a", label: "A" }, { value: "b", label: "B" }], expiresAt: inH(1) },
    audience: { kind: "variants", aliases: ["u_p_1", "u_p_2"], othersGetBase: false }, variants: { u_p_1: { options: [{ value: "x", label: "X" }, { value: "y", label: "Y" }] }, u_p_2: { title: "Yours" } } };
  assert.deepEqual(ACards.resolveCard(a, "u_p_1").options.map((o) => o.value), ["x", "y"]);
  assert.equal(ACards.resolveCard(a, "u_p_1").id, "pick");
  assert.equal(ACards.resolveCard(a, "u_p_1").version, 3);
  assert.equal(ACards.resolveCard(a, "u_p_2").title, "Yours");
  assert.deepEqual(ACards.resolveCard(a, "u_p_2").options.map((o) => o.value), ["a", "b"]);
  assert.equal(ACards.resolveCard(a, "u_p_3"), null);
  assert.equal(ACards.resolveCard({ ...a, audience: { ...a.audience, othersGetBase: true } }, "u_p_3").title, "Pick");
  assert.equal(ACards.resolveCard({ ...a, audience: { kind: "list", aliases: ["u_p_9"] } }, "u_p_1"), null);
  assert.ok(ACards.resolveCard({ ...a, audience: { kind: "all" } }, "anyone"));
  assert.equal(ACards.resolveCard({ ...a, closedAt: "2026-01-01T00:00:00Z" }, "u_p_1"), null);
});
test("activities: answers are checked against what THIS user was offered", () => {
  const dd = { type: "dropdown", options: [{ value: "x", label: { en: "X", am: "ኤክስ" } }, { value: "y", label: "Y" }] };
  assert.equal(ACards.validateAnswer(dd, { value: "x" }), null);
  assert.match(ACards.validateAnswer(dd, { value: "a" }), /not offered/);
  assert.match(ACards.validateAnswer(dd, { value: "x", extra: 1 }), /unexpected/);
  const mc = { type: "multi_choice", min: 1, max: 2, options: ["a", "b", "c"].map((v) => ({ value: v, label: v })) };
  assert.equal(ACards.validateAnswer(mc, { values: ["a", "b"] }), null);
  assert.match(ACards.validateAnswer(mc, { values: ["a", "b", "c"] }), /choose 1 to 2/);
  assert.match(ACards.validateAnswer(mc, { values: ["a", "a"] }), /twice/);
  assert.match(ACards.validateAnswer(mc, { values: [] }), /choose/);
  const rt = { type: "rating", stars: 4, comment: { enabled: true, maxLength: 5 } };
  assert.equal(ACards.validateAnswer(rt, { stars: 4, comment: "ok" }), null);
  assert.match(ACards.validateAnswer(rt, { stars: 5 }), /1 to 4/);
  assert.match(ACards.validateAnswer(rt, { stars: 3, comment: "too long" }), /longer/);
  assert.match(ACards.validateAnswer({ type: "rating" }, { stars: 3, comment: "hi" }), /no comment/);
  assert.equal(ACards.validateAnswer({ type: "text", maxLength: 3 }, { text: "abc" }), null);
  assert.match(ACards.validateAnswer({ type: "text", maxLength: 3 }, { text: "abcd" }), /longer/);
  assert.match(ACards.validateAnswer({ type: "text", maxLength: 3 }, { text: "  " }), /non-empty/);
  assert.match(ACards.validateAnswer({ type: "info" }, { value: "x" }), /no answer/);
  assert.match(ACards.validateAnswer({ type: "status" }, {}), /no answer/);
  assert.deepEqual(ACards.answerFromBody({ cardId: "q", answer: { value: "x" } }), { value: "x" });
  assert.deepEqual(ACards.answerFromBody({ cardId: "q", value: "x" }), { value: "x" }, "the design page's top-level value is accepted too");
  assert.deepEqual(ACards.answeredText(dd, { value: "x" }), { en: "You answered: X ✓", am: "መልስዎ፦ ኤክስ ✓" });
});

function activityIssuer() {
  const { privateKey, publicKey } = crypto.generateKeyPairSync("rsa", { modulusLength: 2048 });
  const jwks = { key: async (k) => { if (k !== "kid-1") throw new Error("unknown key id " + k); return publicKey; }, kids: () => ["kid-1"] };
  const enc = (o) => Buffer.from(JSON.stringify(o)).toString("base64url");
  const t = Math.floor(Date.now() / 1000);
  const base = { iss: "adera", aud: "app-1", sub: "u_p_alice", scope: "activity", lang: "am", lim: LIM, iat: t, exp: t + 600, jti: "tk1" };
  const issue = (over, header, key) => { const h = enc({ alg: "RS256", typ: "JWT", kid: "kid-1", ...(header || {}) }); const c = enc({ ...base, ...(over || {}) }); return h + "." + c + "." + crypto.sign("sha256", Buffer.from(h + "." + c), key || privateKey).toString("base64url"); };
  return { jwks, issue, t };
}
test("activities: ticket checks (RS256 via kid, iss, aud, scope, exp with 60 s skew)", async () => {
  const { jwks, issue, t } = activityIssuer();
  const v = (tok, o) => verifyActivityTicket(tok, { jwks, appId: "app-1", ...(o || {}) });
  const good = await v(issue());
  assert.equal(good.valid, true, good.reason);
  assert.equal(good.alias, "u_p_alice");
  assert.equal(good.lang, "am");
  assert.deepEqual(good.lim, LIM);
  assert.match((await v(issue({ scope: undefined, scopes: ["user.basic"] }))).reason, /^scope/, "a launch token is not a ticket");
  assert.match((await v(issue({ aud: "other" }))).reason, /^aud/);
  assert.match((await v(issue({ iss: "evil" }))).reason, /^iss/);
  assert.equal((await v(issue({ exp: t - 30 }))).valid, true, "30 s late is within the skew");
  assert.match((await v(issue({ exp: t - 61 }))).reason, /^exp/);
  assert.match((await v(issue({ sub: "123" }))).reason, /^sub/);
  assert.match((await v(issue({}, { kid: "nope" }))).reason, /^kid/);
  assert.match((await v(issue({}, { alg: "HS256" }))).reason, /^alg/);
  assert.match((await v(issue({}, {}, crypto.generateKeyPairSync("rsa", { modulusLength: 2048 }).privateKey))).reason, /^signature/);
  assert.match((await v(null)).reason, /^present/);
  assert.match((await v("garbage")).reason, /^format/);
  assert.match((await v(issue(), { issuer: "https://api.adera.et" })).reason, /^iss/, "the issuer is configurable");
});
test("activities: the store survives a restart (atomic file) and keeps working in memory when it cannot write", () => {
  const dir = fs.mkdtempSync(require("node:os").tmpdir() + "/bl-store-");
  const file = dir + "/sub/activities.json";
  const s1 = new ActivityStore(file, { delayMs: 0 });
  s1.add({ id: "a1", version: 1, card: { type: "info" } });
  s1.addAnswer({ activityId: "a1", alias: "u_p_1", answerId: "x1", answer: {} });
  s1.seeAlias("u_p_1", "launch token");
  assert.equal(s1.saveNow(), true);
  assert.deepEqual(fs.readdirSync(dir + "/sub"), ["activities.json"], "no temporary file left");
  const s2 = new ActivityStore(file);
  assert.equal(s2.get("a1").id, "a1");
  assert.equal(s2.answerById("x1").alias, "u_p_1");
  assert.equal(s2.aliases()[0].alias, "u_p_1");
  assert.throws(() => s2.add({ id: "a1" }), /exists/);
  s2.remove("a1");
  assert.equal(s2.answerById("x1"), null, "deleting an activity deletes its answers");
  fs.writeFileSync(dir + "/blocker", "");
  const s3 = new ActivityStore(dir + "/blocker/activities.json", { delayMs: 0 });
  const warn = console.warn; console.warn = () => {};
  try { s3.add({ id: "m" }); assert.equal(s3.saveNow(), false); } finally { console.warn = warn; }
  assert.equal(s3.status().persisted, false);
  assert.equal(s3.get("m").id, "m");
  fs.rmSync(dir, { recursive: true, force: true });
});
test("activities: operator check (token, or localhost without a proxy)", () => {
  const req = (h) => ({ headers: h });
  assert.equal(operatorCheck(req({ host: "localhost:8095" }), "").ok, true);
  assert.equal(operatorCheck(req({ host: "127.0.0.1:8095" }), "").ok, true);
  assert.equal(operatorCheck(req({ host: "localhost:8095", "x-forwarded-for": "1.2.3.4" }), "").ok, false);
  assert.equal(operatorCheck(req({ host: "bridge-lab.example" }), "").ok, false);
  assert.equal(operatorCheck(req({ host: "localhost", "x-operator-token": "s3cret" }), "s3cret").ok, true);
  assert.equal(operatorCheck(req({ host: "x", authorization: "Bearer s3cret" }), "s3cret").ok, true);
  assert.equal(operatorCheck(req({ host: "localhost" }), "s3cret").ok, false, "with a token set, localhost needs it too");
  assert.equal(operatorCheck(req({ host: "x", "x-operator-token": "wrong" }), "s3cret").ok, false);
});
test("activities: feed and answer endpoints over HTTP (ETag/304, 401, 422, idempotent answerId, 409, 410)", async () => {
  const http = require("node:http");
  const { jwks, issue } = activityIssuer();
  const dir = fs.mkdtempSync(require("node:os").tmpdir() + "/bl-http-");
  const store = new ActivityStore(dir + "/a.json", { delayMs: 0 });
  const logged = [];
  const log = { add: (key, kind, title) => logged.push(key + " " + title) };
  const readBody = (req) => new Promise((r) => { const c = []; req.on("data", (d) => c.push(d)); req.on("end", () => r(Buffer.concat(c))); });
  const acts = createActivities({ store, jwks, cfg: { appId: "app-1", issuer: "adera", feedPath: "/adera/activities", answerPath: "/adera/activity-answers", feedMaxAge: 60 }, log, SHARED: "unmatched", readBody });
  store.add({ id: "pick", version: 1, card: { type: "dropdown", title: "Pick", options: [{ value: "a", label: "A" }, { value: "b", label: "B" }], expiresAt: inH(2) },
    audience: { kind: "variants", aliases: ["u_p_alice"], othersGetBase: false }, variants: { u_p_alice: { options: [{ value: "x", label: "X" }, { value: "y", label: "Y" }] } } });
  store.add({ id: "old", version: 1, card: { type: "info", title: "Old", expiresAt: inH(-1) }, audience: { kind: "all" } });
  store.add({ id: "brk", version: 1, card: { type: "info", title: "Old breaker", expiresAt: inH(-1) }, audience: { kind: "all" }, breaker: { key: "break_expired" } });
  const srv = http.createServer(async (req, res) => { if (!(await acts.route(req, res, new URL(req.url, "http://x")))) { res.writeHead(404); res.end(); } });
  await new Promise((r) => srv.listen(0, "127.0.0.1", r));
  const B = "http://127.0.0.1:" + srv.address().port;
  const orig = console.log; console.log = () => {};
  try {
    const T = issue();
    const H = { authorization: "Bearer " + T, "content-type": "application/json" };
    let r = await fetch(B + "/adera/activities", { headers: H });
    assert.equal(r.status, 200);
    assert.equal(r.headers.get("cache-control"), "private, max-age=60");
    const etag = r.headers.get("etag");
    const body = await r.json();
    assert.deepEqual(body.cards.map((c) => c.id), ["brk", "pick"], "expired normal cards leave the feed; rule breakers stay");
    assert.deepEqual(body.cards[1].options.map((o) => o.value), ["x", "y"], "alice gets her own options");
    assert.equal((await fetch(B + "/adera/activities", { headers: { ...H, "if-none-match": etag } })).status, 304);
    assert.equal((await fetch(B + "/adera/activities", { headers: { authorization: "Bearer " + issue({ sub: "u_p_bob" }) } }).then((x) => x.json())).cards.length, 1, "bob is not in the audience");
    assert.equal((await fetch(B + "/adera/activities", { headers: { authorization: "Bearer " + issue({ scope: "launch" }) } })).status, 401);
    assert.equal((await fetch(B + "/adera/activities?delay=300", { headers: H }).then(async (x) => { await x.text(); return x; })).status, 200);
    const post = (b, tok) => fetch(B + "/adera/activity-answers", { method: "POST", headers: { authorization: "Bearer " + (tok || T), "content-type": "application/json" }, body: JSON.stringify(b) }).then(async (x) => [x.status, await x.json()]);
    let [st, out] = await post({ cardId: "pick", answer: { value: "a" }, answerId: "A1" });
    assert.equal(st, 422, "a is someone else's option");
    assert.equal(out.error, "invalid_answer");
    [st, out] = await post({ cardId: "pick", version: 1, answer: { value: "y" }, answerId: "A2", answeredAt: new Date().toISOString() });
    assert.equal(st, 200);
    assert.deepEqual(out.card.answer, { value: "y" });
    assert.equal(out.card.answeredText.en, "You answered: Y ✓");
    [st, out] = await post({ cardId: "pick", answer: { value: "x" }, answerId: "A2" });
    assert.equal(st, 200, "a repeated answerId is the same answer");
    assert.deepEqual(out.card.answer, { value: "y" });
    assert.equal(store.answersFor("pick").length, 1);
    [st, out] = await post({ cardId: "pick", answer: { value: "x" }, answerId: "A3" });
    assert.equal(st, 409);
    assert.equal(out.error, "already_answered");
    assert.equal((await post({ cardId: "pick", answer: { value: "a" }, answerId: "B1" }, issue({ sub: "u_p_bob" })))[0], 410, "not offered to bob");
    assert.equal((await post({ cardId: "old", answer: {}, answerId: "A4" }))[0], 410, "expired");
    assert.equal((await post({ cardId: "brk", answer: {}, answerId: "A5" }))[0], 410);
    assert.equal((await post({ cardId: "pick", answer: { value: "y" }, answerId: "A6" }, issue({ aud: "other" })))[0], 401);
    store.setBehaviour({ answerMode: "error503" });
    assert.equal((await post({ cardId: "pick", answer: { value: "y" }, answerId: "A7" }))[0], 503);
    store.setBehaviour({ answerMode: "normal", feedMode: "error500" });
    assert.equal((await fetch(B + "/adera/activities", { headers: H })).status, 500);
    r = await fetch(B + "/adera/activities", { method: "OPTIONS" });
    assert.equal(r.status, 204);
    assert.match(r.headers.get("access-control-allow-headers"), /If-None-Match/);
    assert.ok(logged.some((l) => l.startsWith("u_p_alice answer POST pick -> 200")), "answers are in the user's backend log");
    assert.ok(acts.recentCalls((c) => c.kind === "feed").length >= 5);
  } finally {
    console.log = orig;
    srv.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("activities: one always-ready card of every type, renewed before it expires, listed after the tester's own cards", () => {
  const dir = fs.mkdtempSync(require("node:os").tmpdir() + "/bl-standing-");
  const store = new ActivityStore(dir + "/a.json", { delayMs: 0 });
  const log = new Logbook();
  const cfg = { appId: "app-1", issuer: "adera", feedPath: "/adera/activities", answerPath: "/adera/activity-answers", feedMaxAge: 60, defaultLim: { maxHours: 24, maxCards: 10 } };
  const { createActivityAdmin } = require("../server/activity-admin.js");
  const acts = createActivities({ store, jwks: null, cfg, log, SHARED: "unmatched", readBody: async () => "" });
  const admin = createActivityAdmin({ store, activities: acts, cfg, log, readJson: async () => ({}), send: () => {} });
  const now = Date.now();
  const made = admin.ensureStanding(now);
  assert.equal(made.length, 8, "one per type");
  const types = acts.cardsFor("u_p_anyone", now).map((c) => c.type).sort();
  assert.deepEqual(types, ["choice", "dropdown", "info", "multi_choice", "rating", "status", "text", "yes_no"]);
  for (const c of acts.cardsFor("u_p_anyone", now)) assert.ok(Date.parse(c.expiresAt) - now <= 24 * 3600e3, "inside maxHours");
  assert.equal(admin.ensureStanding(now).length, 0, "nothing renewed while fresh");
  // 22 h later every card has < 2 h left: renewed, the old ones closed
  const later = now + 22 * 3600e3;
  assert.equal(admin.ensureStanding(later).length, 8);
  assert.equal(store.list().filter((a) => a.standing && !a.closedAt).length, 8, "only the new set is open");
  // a tester's own card comes first in the feed
  const own = admin.fromPreset("sample_yes_no", { aliases: ["u_p_me1"], audience: { kind: "list", aliases: ["u_p_me1"] } })[0];
  const feed = acts.cardsFor("u_p_me1");
  assert.equal(feed[0].id, own.id, "own card first");
  assert.equal(feed.length, 9, "own card + the 8 always-ready ones");
  assert.equal(acts.cardsFor("u_p_other").some((c) => c.id === own.id), false, "other users never see it");
});
