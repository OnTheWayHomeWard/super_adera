// Payments test section (tests PY01-PY06): Bridge Lab's backend asks the signed-in user to pay, exactly as a mini app backend does:
// POST /v1/payments (ADERA-SIG-1, the partner key from seed.py), then the super app opens the paymentId and runs the card sheet.
// The answers (and the payment.succeeded / payment.failed callbacks, which arrive at the normal callback receiver) are what the
// tests check. Nothing here touches card data: that stays between the super app and Stripe.
"use strict";
const crypto = require("node:crypto");

// what each test asks for. The README's setup gives the app USD only, at most 500.00 USD: ETB and 500.01 are refused.
const PRESETS = {
  normal: { amount: 1500, currency: "USD", en: "Bridge Lab test payment" },
  "wrong-currency": { amount: 1500, currency: "ETB", en: "Bridge Lab: a currency the app may not take" },
  "over-max": { amount: 50001, currency: "USD", en: "Bridge Lab: more than the app's maximum" },
};

function createPayments({ partnerCall, aliasFor, send, readJson }) {
  const recent = new Map(); // session key -> [{ paymentId, orderRef, amount, currency, at }]

  async function route(req, res, url, s) {
    const p = url.pathname;
    if (p === "/api/payments" && req.method === "POST") {
      const b = await readJson(req);
      const preset = PRESETS[b.mode || "normal"];
      if (!preset) return send(res, 400, { error: "mode must be one of " + Object.keys(PRESETS).join(", ") });
      const alias = aliasFor(s, b.alias);
      const orderRef = "lab-" + Date.now().toString(36) + "-" + crypto.randomBytes(2).toString("hex");
      const body = {
        amount: Number.isInteger(b.amount) ? b.amount : preset.amount,
        currency: typeof b.currency === "string" ? b.currency : preset.currency,
        userAlias: alias, orderRef,
        description: { en: preset.en, am: "የብሪጅ ላብ ሙከራ ክፍያ" },
        idempotencyKey: orderRef,
        metadata: { lab: true, mode: b.mode || "normal" },
      };
      const r = await partnerCall(s, "create payment", "POST", "/v1/payments", body);
      if (r.status === 201 && r.body && r.body.paymentId) {
        const key = s ? s.key : "shared";
        const list = recent.get(key) || [];
        list.unshift({ paymentId: r.body.paymentId, orderRef, amount: body.amount, currency: body.currency, at: new Date().toISOString() });
        recent.set(key, list.slice(0, 20));
      }
      return send(res, 200, { ...r, orderRef });
    }
    const m = p.match(/^\/api\/payments\/([0-9a-f-]{36})$/);
    if (m && req.method === "GET") return send(res, 200, await partnerCall(s, "payment status", "GET", "/v1/payments/" + m[1]));
    if (p === "/api/payments" && req.method === "GET") return send(res, 200, { payments: recent.get(s ? s.key : "shared") || [] });
    return false;
  }

  return { route };
}

module.exports = { createPayments, PRESETS };
