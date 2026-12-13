// Activity-ticket verification, as a mini app must do it (docs/src/17-activities.html#ticket):
// RS256 with the key named by kid from the Adera JWKS, iss = the launch tokens' issuer ("adera"), aud = our own app id,
// scope = "activity", exp not passed (60 s clock skew allowed). Then sub is the user's alias for this app.
// Every check is reported (the backend log shows them); the first failing mandatory one is the reason.
"use strict";
const crypto = require("node:crypto");
const { decodePart } = require("./launch");

const b64url = (s) => Buffer.from(s, "base64url");
const ALIAS_RE = /^u_p_[A-Za-z0-9_]{1,60}$/;

/**
 * @param token string (the Bearer value)
 * @param opts { jwks, appId, issuer?: "adera", now?: seconds, skew?: 60, maxLifeSeconds?: 600 }
 * @returns { valid, reason, header, claims, checks: [{check, ok, detail, mandatory}], alias, lang, lim }
 */
async function verifyActivityTicket(token, opts) {
  const now = opts.now ?? Math.floor(Date.now() / 1000);
  const skew = opts.skew ?? 60;
  const issuer = opts.issuer || "adera";
  const checks = [];
  let reason = null;
  const check = (name, ok, detail, mandatory = true) => {
    checks.push({ check: name, ok: !!ok, detail, mandatory });
    if (!ok && mandatory && !reason) reason = name + ": " + detail;
    return ok;
  };
  const done = (header = null, claims = null) => {
    const valid = !reason;
    return { valid, reason, header, claims, checks, alias: valid ? claims.sub : null, lang: valid ? claims.lang || null : null, lim: valid ? claims.lim || null : null };
  };

  if (!check("present", typeof token === "string" && token.length > 0, "Authorization: Bearer <ticket>")) return done();
  if (!check("format", token.length < 8192 && /^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*$/.test(token), "three base64url parts separated by dots")) return done();
  const [h, c, s] = token.split(".");
  const header = decodePart(h);
  const claims = decodePart(c);
  if (!check("format", header && claims, header && claims ? "header and claims are JSON objects" : "header or claims are not JSON objects")) return done(header, claims);
  if (!check("alg", header.alg === "RS256", "alg is " + JSON.stringify(header.alg) + " (only RS256 is accepted)")) return done(header, claims);
  let key;
  try {
    key = await opts.jwks.key(header.kid);
    check("kid", true, "key " + header.kid + " found in the Adera JWKS");
  } catch (e) {
    check("kid", false, e.message);
    return done(header, claims);
  }
  const sigOk = s.length > 0 && crypto.verify("sha256", Buffer.from(h + "." + c, "ascii"), key, b64url(s));
  if (!check("signature", sigOk, sigOk ? "RS256 signature verifies with " + header.kid : "bad signature")) return done(header, claims);
  check("iss", claims.iss === issuer, "iss is " + JSON.stringify(claims.iss) + " (want " + JSON.stringify(issuer) + ")");
  check("aud", claims.aud === opts.appId, claims.aud === opts.appId ? "aud is this app's id" : "a ticket for another app (aud " + JSON.stringify(claims.aud) + ", this app " + opts.appId + ")");
  check("scope", claims.scope === "activity", "scope is " + JSON.stringify(claims.scope) + " (want \"activity\": a launch token is not a ticket)");
  check("exp", typeof claims.exp === "number" && claims.exp + skew > now, typeof claims.exp !== "number" ? "no exp" : claims.exp > now ? `expires in ${claims.exp - now} s` : claims.exp + skew > now ? `expired ${now - claims.exp} s ago, within the ${skew} s clock skew` : `expired ${now - claims.exp} s ago`);
  check("sub", typeof claims.sub === "string" && ALIAS_RE.test(claims.sub), "sub " + JSON.stringify(claims.sub) + " (the user's alias u_p_...)");
  // informative only: the contract fixes these, a partner need not refuse on them
  check("iat", typeof claims.iat === "number" && claims.iat <= now + skew, typeof claims.iat === "number" ? `issued ${now - claims.iat} s ago` : "no iat", false);
  const life = claims.exp - claims.iat;
  check("lifetime", typeof claims.iat === "number" && life > 0 && life <= (opts.maxLifeSeconds ?? 600), `exp - iat = ${life} s (contract: 600)`, false);
  check("lim", claims.lim && typeof claims.lim === "object" && Array.isArray(claims.lim.types), claims.lim ? "lim: " + JSON.stringify(claims.lim) : "no lim (the approved types and limits)", false);
  check("lang", typeof claims.lang === "string", "lang " + JSON.stringify(claims.lang), false);
  check("jti", typeof claims.jti === "string" && claims.jti.length > 0, claims.jti ? "jti " + claims.jti : "no jti", false);
  return done(header, claims);
}

function bearer(req) {
  const h = req.headers.authorization || "";
  const m = /^Bearer\s+(\S+)$/i.exec(h);
  return m ? m[1] : null;
}

module.exports = { verifyActivityTicket, bearer };
