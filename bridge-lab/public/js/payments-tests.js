// The Payments tests (PY01-PY06), for the super app team. Loaded after tests.js; adds its tests and the "Payments" group to
// LabTests. Bridge Lab's backend asks the user to pay through POST /v1/payments (signed like a real mini app backend) and shows
// the paymentId; the super app opens that payment (GET /api/v1/payments/{id}, POST .../checkout -> Stripe payment sheet,
// POST .../confirm when the sheet closes). Stripe TEST cards only: nothing is charged.
(function (root, factory) {
  const add = factory();
  if (typeof module === "object" && module.exports) module.exports = add;
  else if (root.LabTests) add(root.LabTests);
})(typeof self !== "undefined" ? self : this, function () {
  "use strict";

  return function addPaymentTests(LabTests) {
    const H = (text) => ({ kind: "human", text });
    const Q = (text, o) => ({ kind: "question", text, yes: (o && o.yes) || "pass", no: (o && o.no) || "fail", expect: "yes" });
    const A = (label, expect, run, o) => Object.assign({ kind: "auto", label, expect, run }, o || {});
    const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
    const GROUP = "Payments";
    const SHEET = 300000; // a human pays: five minutes
    const SPEC = { create: "partner-payments/request.html#create", callbacks: "partner-payments/callbacks.html#events", open: "super-app-payments/bridge.html#request-payment",
      sheet: "super-app-payments/card.html#flow" };
    const MUST_OPEN = "Add adera.requestPayment(paymentId) to the bridge: GET /api/v1/payments/{id} (show app, description, amount), POST .../checkout {method: \"card\"} " +
      "-> your payment screen with Stripe's CardField (flutter_stripe) and confirmPayment(clientSecret), then POST .../confirm; resolve with {status, paymentId}.";

    // the backend creates a payment; ctx.payment keeps it for the next steps
    const create = (mode, expect, check) => A("Bridge Lab's backend: POST /v1/payments" + (mode === "normal" ? "" : " (" + mode + ")"), expect, async (lab, ctx) => {
      const r = await lab.api("POST", "/api/payments", { mode });
      const d = r.data || {};
      if (r.status === 409 && d.error === "no_launch") return lab.V.notdev("Bridge Lab was not opened with a verified launch token, so its backend does not know who pays.", lab.MUST.launch, undefined, d);
      const act = { status: d.status, body: d.body, responseSignature: d.responseSignature && d.responseSignature.detail };
      if (check) return check(lab, ctx, d, act);
      if (d.status !== 201 || !d.body || !d.body.paymentId) return lab.V.fail(act, expect, "Adera did not create the payment (see the Backend log; is pay.request granted and USD allowed for Bridge Lab?).");
      ctx.payment = d.body;
      ctx.mark = await lab.callbackSeq();
      return lab.V.pass({ paymentId: d.body.paymentId, amount: d.body.amount, currency: d.body.currency, expiresAt: d.body.expiresAt, signature: act.responseSignature }, expect);
    });
    // the page asks the super app to open the payment; the Promise resolves when the payment screen closes
    const open = (wanted, card) => A('adera.requestPayment(paymentId): pay with card ' + card, wanted.map((w) => '{status: "' + w + '"}').join(" or "), async (lab, ctx) => {
      if (!ctx.payment) return lab.V.fail("no payment", wanted.join(" or "), "Run the first step first.");
      const o = await lab.call("requestPayment", [ctx.payment.paymentId], SHEET);
      const g = lab.gate(o, lab.monitor);
      if (g) return g;
      if (o.kind !== "resolved") return lab.V.fail(lab.show(o), wanted.join(" or "));
      const v = o.value || {};
      const problems = [];
      if (!["succeeded", "failed", "cancelled", "pending"].includes(v.status)) problems.push("status must be succeeded, failed, cancelled or pending");
      if (v.paymentId !== ctx.payment.paymentId) problems.push("paymentId must be the opened payment's id");
      if (problems.length) return lab.V.fail(v, wanted.join(" or "), problems.join("; "));
      return wanted.includes(v.status) ? lab.V.pass(v, wanted.join(" or ")) : lab.V.fail(v, wanted.join(" or "));
    }, { timeout: SHEET, mark: true, hint: "The super app opens its payment screen now. Pay with card " + card + " (any future expiry, any CVC and postcode)." });
    const status = (want, timeout) => A("Bridge Lab's backend: GET /v1/payments/{id} until it is " + want, want, async (lab, ctx) => {
      if (!ctx.payment) return lab.V.fail("no payment", want, "Run the first step first.");
      const end = Date.now() + (timeout || SHEET);
      let last = null;
      while (Date.now() < end) {
        const r = await lab.api("GET", "/api/payments/" + ctx.payment.paymentId);
        last = (r.data && r.data.body) || {};
        if (last.status === want) break;
        if (["SUCCEEDED", "FAILED", "EXPIRED"].includes(last.status)) break;
        await sleep(3000);
      }
      const act = { status: last && last.status, failureCode: last && last.failureCode, card: last && last.cardBrand ? last.cardBrand + " " + last.cardLast4 : null, fee: last && last.fee, net: last && last.net };
      if (act.status === want) return lab.V.pass(act, want);
      if (act.status === "CREATED") return lab.V.notdev("The payment was never paid or confirmed (still CREATED).", MUST_OPEN, SPEC.create, act);
      return lab.V.fail(act, want);
    }, { timeout: SHEET, hint: "Waiting for the super app (pay in the sheet, then let it close)." });
    const callback = (event, wantStatus) => A("Bridge Lab's receiver: a signed " + event + " for this payment", "verified, status " + wantStatus, async (lab, ctx) => {
      if (!ctx.payment) return lab.V.fail("no payment", event, "Run the first step first.");
      const hit = await lab.waitCallback({ event, paymentId: ctx.payment.paymentId }, 60000, ctx.mark);
      if (!hit) return lab.V.fail("none within 60 s", event, "Adera sends it within seconds of the change; the Backend log shows every callback received.");
      const b = hit.body || {};
      const missing = ["event", "paymentId", "orderRef", "amount", "currency", "status", "at"].filter((k) => b[k] === undefined);
      const act = { verified: hit.verified, idempotencyKey: hit.idempotencyKey, body: b };
      if (!hit.verified) return lab.V.fail(act, "verified", "The signature did not verify: " + hit.detail);
      if (missing.length) return lab.V.fail(act, "all fields", "Missing: " + missing.join(", "));
      return b.status === wantStatus ? lab.V.pass(act, "verified, status " + wantStatus) : lab.V.fail(act, "status " + wantStatus);
    }, { timeout: 60000 });
    const refused = (mode, wantCode) => create(mode, "400 " + wantCode, (lab, ctx, d, act) =>
      d.status === 400 && d.body && d.body.error === wantCode ? lab.V.pass(act, "400 " + wantCode)
        : lab.V.fail(act, "400 " + wantCode, d.status === 201 ? "Accepted: check Bridge Lab's payment settings in the backoffice (USD only, at most 500.00)." : undefined));

    const tests = [
      ["PY01", "Card payment succeeds (4242 4242 4242 4242)", {
        goal: "The super app shows the payment (app, description, amount), runs the Stripe payment sheet and the card is charged; Adera reads the result from Stripe and the app's backend sees SUCCEEDED.",
        pre: ["Opened from the super app (verified launch token).", "Stripe TEST mode on the server: no real money moves."], spec: SPEC.open, mustDo: MUST_OPEN,
        steps: [create("normal", "201 CREATED with a paymentId"), open(["succeeded"], "4242 4242 4242 4242"),
          Q("Did the payment screen show **Bridge Lab**, **Bridge Lab test payment** and **15.00 USD** above the card boxes?"), status("SUCCEEDED"),
          Q("Did the super app say the payment succeeded and close the sheet?")],
      }],
      ["PY02", "A declined card (4000 0000 0000 0002)", {
        goal: "The sheet shows Stripe's decline; when it closes the super app calls confirm and the payment ends FAILED (the app gets payment.failed).",
        pre: ["Opened from the super app."], spec: SPEC.create, mustDo: MUST_OPEN + " Call confirm also when the sheet closes after a failure or a cancel.",
        steps: [create("normal", "201 CREATED"), open(["failed", "cancelled"], "4000 0000 0000 0002 (then close the screen)"),
          Q("Did the super app show that the card was declined (in plain words, no code)?"), status("FAILED"), callback("payment.failed", "FAILED")],
      }],
      ["PY03", "3-D Secure (4000 0025 0000 3155)", {
        goal: "A card that needs authentication: the sheet shows the bank's 3-D Secure screen; after **Complete** the payment succeeds.",
        pre: ["Opened from the super app."], spec: SPEC.create, mustDo: MUST_OPEN + " Let the Stripe SDK handle 3-D Secure (confirmPayment does it) before calling confirm.",
        steps: [create("normal", "201 CREATED"), open(["succeeded"], "4000 0025 0000 3155 (tap Complete on the 3-D Secure screen)"),
          Q("Did a 3-D Secure (test bank) screen appear inside the app before the payment finished?"), status("SUCCEEDED")],
      }],
      ["PY04", "A currency the app may not take is refused", {
        goal: "Bridge Lab may take USD only (its payment settings): asking for ETB is refused by Adera before any user sees it.",
        pre: ["Opened from the super app (the backend needs the user's id)."], spec: SPEC.create, mustDo: null,
        steps: [refused("wrong-currency", "currency_not_allowed")],
      }],
      ["PY05", "More than the app's maximum is refused", {
        goal: "Bridge Lab's maximum is 500.00 USD: 500.01 is refused by Adera (amount_above_maximum).",
        pre: ["Opened from the super app."], spec: SPEC.create, mustDo: null,
        steps: [refused("over-max", "amount_above_maximum")],
      }],
      ["PY06", "The app's backend receives payment.succeeded", {
        goal: "After a successful payment Adera calls the app's callback address with a signed payment.succeeded (event, paymentId, orderRef, amount, currency, status, at, fee, net); Idempotency-Key is set.",
        pre: ["Run right after PY01 (same page), or pay again here."], spec: SPEC.callbacks, mustDo: null,
        steps: [A("Use PY01's payment, or create a new one", "a paymentId", async (lab, ctx) => {
          const r = await lab.api("GET", "/api/payments");
          const last = ((r.data && r.data.payments) || [])[0];
          if (!last) return lab.V.info("no payment yet", "Run PY01 first.", "a paymentId");
          ctx.payment = last;
          ctx.mark = 0;
          return lab.V.pass(last, "a paymentId");
        }), callback("payment.succeeded", "SUCCEEDED")],
      }],
    ];
    for (const [id, title, o] of tests) LabTests.tests.push(Object.assign({ id, group: GROUP, title }, o));
    if (!LabTests.groups.includes(GROUP)) LabTests.groups.push(GROUP);
  };
});
